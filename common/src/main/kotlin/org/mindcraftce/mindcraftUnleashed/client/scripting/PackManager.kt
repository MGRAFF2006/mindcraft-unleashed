package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.coroutines.launch
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.PackDevLane
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionContext
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionStrategy
import org.mindcraftce.mindcraftUnleashed.client.skills.KeyedProvider
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineRecipeProvider
import org.mindcraftce.mindcraftUnleashed.client.skills.Machines
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParser
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParsers
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackManifest
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.voice.Intercepted
import org.mindcraftce.mindcraftUnleashed.core.voice.Transcript
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import org.mindcraftce.mindcraftUnleashed.client.persistence.SavedActionStore

// loads, reloads and polls per-mod packs (machines, knowledge, saved actions, graaljs scripts)
class PackManager(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftPacks")
    val root: Path get() = agent.dataDir.resolve("mods")

    private class Loaded(val pack: ModPack, val status: PackStatus, val toolNames: List<String>)

    @Volatile private var loaded: List<Loaded> = emptyList()
    @Volatile private var disabled: List<String> = emptyList()
    @Volatile private var knowledgeText: String = ""
    @Volatile private var knowledgeOverviewText: String = ""
    @Volatile private var fingerprint: List<String> = emptyList()
    @Volatile private var loadedOnce = false
    private val reloading = AtomicBoolean(false)
    private val lock = Any()

    private var pollTicks = 0
    private var eventTicks = 0
    private var lastHealth = -1f
    private var lastInventory: Map<Identifier, Int>? = null

    fun knowledge(): String = knowledgeText

    fun status(): List<PackStatus> = loaded.map { it.status }

    // (modId, sourceName, markdown) per knowledge file
    fun knowledgeSources(): List<Triple<String, String, String>> = loaded.flatMap { l ->
        l.pack.knowledgeFiles().map { f -> Triple(l.pack.id, "${l.pack.owner}/${l.pack.scriptName(f)}", runCatching { f.readText() }.getOrDefault("")) }
    }

    fun knowledgeOverview(): String = knowledgeOverviewText

    private fun buildKnowledgeOverview(entries: List<Loaded>): String = entries.mapNotNull { l ->
        val texts = l.pack.knowledgeFiles().map { runCatching { it.readText() }.getOrDefault("") }
        val lines = texts.flatMap { it.lines() }
        val first = lines.dropWhile { it.isBlank() || it.startsWith("#") }.takeWhile { it.isNotBlank() }.joinToString(" ").take(300)
        val headings = lines.filter { it.startsWith("#") }.map { it.trimStart('#').trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        val tools = l.toolNames.mapNotNull { ToolRegistry.get(it) }.joinToString("\n") { "- ${it.name}: ${it.description}" }
        val parts = listOfNotNull(
            first.takeIf { it.isNotBlank() },
            headings.takeIf { it.isNotEmpty() }?.let { "Topics: " + it.joinToString("; ") },
            tools.takeIf { it.isNotEmpty() }?.let { "Pack tools (discover via findTools / call via useTool):\n$it" },
        )
        val title = if (l.pack.auto) "${l.pack.id} (written by the pack developer)" else l.pack.id
        parts.takeIf { it.isNotEmpty() }?.joinToString("\n")?.let { "## $title\n$it" }
    }.joinToString("\n\n")

    fun disabledPacks(): List<String> = disabled

    fun load() = synchronized(lock) {
        val found = PackDiscovery.discover(root) { Platform.INSTANCE.isModLoaded(it) }
        val auto = PackDiscovery.discover(PackLayers.root(), auto = true) { Platform.INSTANCE.isModLoaded(it) }
        disabled = (found.disabled + auto.disabled.map { it + ModPack.AUTO_SUFFIX }).distinct()
        // human packs first so bot layers can't shadow them
        loaded = found.enabled.map { loadPack(it) } + auto.enabled.map { loadPack(it) }
        knowledgeText = loaded.mapNotNull { l ->
            val text = l.pack.knowledgeFiles().joinToString("\n\n") { runCatching { it.readText().trim() }.getOrDefault("") }.trim()
            // default tools too so the brain knows the task always has them
            val tools = l.toolNames.takeIf { l.status.defaultTools }?.mapNotNull { ToolRegistry.get(it) }
                ?.joinToString("\n") { "- ${it.name}: ${it.description}" }.orEmpty()
            val toolText = if (tools.isEmpty()) "" else "Tools this pack gives the Task (always granted):\n$tools"
            val title = if (l.pack.auto) "${l.pack.id} (written by the pack developer)" else l.pack.id
            listOf(text, toolText).filter { it.isNotEmpty() }.joinToString("\n\n").takeIf { it.isNotEmpty() }?.let { "## $title\n$it" }
        }.joinToString("\n\n")
        knowledgeOverviewText = buildKnowledgeOverview(loaded)
        fingerprint = currentFingerprint()
        loadedOnce = true
        RecipeIndex.invalidate()
        if (loaded.isNotEmpty() || disabled.isNotEmpty()) logger.info("Packs: {}", summary())
        loaded.forEach { l -> l.status.errors.forEach { logger.warn("Pack {}: {}", l.pack.owner, it) } }
        loaded.filter { it.pack.auto }.forEach { l ->
            l.status.errors.filter { SHADOWED in it || "already exists; skipped" in it }.forEach { err ->
                runCatching { agent.gaps.shadowed(l.pack.id, err) }
                    .onFailure { logger.debug("Pack {}: failed to record shadowed entry: {}", l.pack.id, it.toString()) }
            }
        }
    }

    fun unload() = synchronized(lock) {
        agent.scriptEngine.unloadPacks()
        for (l in loaded) {
            val id = l.pack.owner
            Machines.unregisterOwner(id)
            AcquisitionRegistry.unregisterOwner(id)
            RecipeTypeParsers.unregisterOwner(id)
            l.toolNames.forEach { ToolRegistry.unregister(it) }
        }
        loaded = emptyList()
        knowledgeText = ""
        knowledgeOverviewText = ""
        RecipeIndex.invalidate()
    }

    fun reload(): String = synchronized(lock) {
        unload()
        load()
        summary()
    }

    fun summary(): String = buildString {
        if (loaded.isEmpty()) append("no packs loaded")
        append(loaded.joinToString("; ") { l ->
            val s = l.status
            "${s.id}${if (s.auto) ModPack.AUTO_SUFFIX else ""}: " + listOfNotNull(
                "${s.machines.size} machine(s)".takeIf { s.machines.isNotEmpty() },
                "tools ${s.tools.joinToString(",")}".takeIf { s.tools.isNotEmpty() },
                "actions ${s.actions.joinToString(",")}".takeIf { s.actions.isNotEmpty() },
                "${s.providers.size} provider(s)".takeIf { s.providers.isNotEmpty() },
                "${s.recipeTypes.size} recipe type(s)".takeIf { s.recipeTypes.isNotEmpty() },
                "${s.eventHandlers} event handler(s)".takeIf { s.eventHandlers > 0 },
                "knowledge".takeIf { s.knowledge },
                "java ${s.javaAccessGranted.joinToString(",")}".takeIf { s.javaAccessGranted.isNotEmpty() },
                "voice ${s.voiceGranted.joinToString(",")}".takeIf { s.voiceGranted.isNotEmpty() },
                "${s.errors.size} error(s)".takeIf { s.errors.isNotEmpty() },
            ).ifEmpty { listOf("empty") }.joinToString(", ")
        })
        if (disabled.isNotEmpty()) append(" (not loaded, mod absent: ${disabled.joinToString(", ")})")
    }

    private fun loadPack(pack: ModPack): Loaded {
        val errors = mutableListOf<String>()
        val manifest = PackManifest.read(pack.dir).getOrElse {
            errors += "${PackManifest.FILE}: ${it.message}"
            PackManifest()
        }
        val access: PackTrust.Decision
        val voice: PackTrust.Decision
        if (pack.auto) {
            val approval = PackTrust.readAuto()[pack.id]
            access = PackTrust.decideByPrefix(manifest.javaAccess, approval)
            voice = PackTrust.decideVoiceByPrefix(manifest.voice, approval)
            requestApproval(pack.id, manifest.javaAccess.filter { PackTrust.invalidReason(it) == null } - access.granted.toSet())
        } else {
            val approval = PackTrust.read(agent.dataDir)[pack.id]
            val hash = packHash(pack)
            access = PackTrust.decide(manifest.javaAccess, approval, hash)
            voice = PackTrust.decideVoice(manifest.voice, approval, hash)
        }
        access.note?.let { logger.info("Pack {}: {}", pack.owner, it) }
        voice.note?.let { logger.info("Pack {}: {}", pack.owner, it) }
        val machines = mutableListOf<MachineDef>()
        for (file in pack.machineFiles()) {
            val id = "${pack.id}:${file.nameWithoutExtension}"
            if (pack.auto && Machines.get(id) != null) {
                errors += "machines/${file.fileName}: $SHADOWED machine $id"
                continue
            }
            MachineDef.parse(runCatching { file.readText() }.getOrDefault(""), id)
                .onSuccess {
                    machines += it
                    Machines.register(pack.owner, it)
                }
                .onFailure { errors += "machines/${file.fileName}: ${it.message}" }
        }
        machines.filter { it.recipes.isNotEmpty() }.map { it.id }.toSet().takeIf { it.isNotEmpty() }?.let {
            AcquisitionRegistry.register(MachineRecipeProvider(pack.owner, pack.namespace, it))
        }

        val toolNames = mutableListOf<String>()
        val actions = runCatching { PackActions.read(pack.actionsFile) }.getOrElse {
            errors += "${ModPack.ACTIONS_FILE}: ${it.message}"
            emptyList()
        }
        for (a in actions) {
            if (!registerTool(a.name, errors)) continue
            ToolRegistry.register(SavedActionTool(a))
            toolNames += a.name
        }

        val scripts = pack.scripts()
        var result = PackScriptResult()
        if (scripts.isNotEmpty()) {
            val sources = scripts.associate { pack.scriptName(it) to runCatching { it.readText() }.getOrDefault("") }
            if (agent.scriptEngine.available) {
                result = agent.scriptEngine.loadPack(pack, sources, access.granted, voice.granted.toSet())
                errors += result.errors
                registerScripted(pack, result, toolNames, errors)
            } else {
                errors += "${scripts.size} script(s) not loaded: ${ScriptEngine.NOT_INSTALLED}"
                val keys = sources.values.flatMap(PackSourceScan::providerKeys).toSet()
                keys.forEach { AcquisitionRegistry.noteUnavailable(pack.owner, it, "pack ${pack.id} has a scripted provider for it, but scripting is not installed") }
            }
        }

        val status = PackStatus(
            id = pack.id,
            scripts = scripts.size,
            machines = machines.map { it.id },
            tools = toolNames.filter { n -> actions.none { it.name == n } },
            providers = result.providers.map { it.key },
            recipeTypes = result.recipeTypes,
            actions = actions.map { it.name }.filter { it in toolNames },
            eventHandlers = result.eventHandlers,
            knowledge = pack.knowledgeFiles().isNotEmpty(),
            errors = errors,
            javaAccessRequested = manifest.javaAccess,
            javaAccessGranted = access.granted,
            voiceRequested = manifest.voice,
            voiceGranted = voice.granted,
            defaultTools = manifest.defaultTools,
            auto = pack.auto,
        )
        return Loaded(pack, status, toolNames)
    }

    private fun registerScripted(pack: ModPack, result: PackScriptResult, toolNames: MutableList<String>, errors: MutableList<String>) {
        for (spec in result.tools) {
            if (!registerTool(spec.name, errors)) continue
            ToolRegistry.register(PackTool(pack.owner, spec))
            toolNames += spec.name
        }
        if (result.providers.isNotEmpty()) {
            val strategy = { p: PackProviderSpec ->
                { _: AcquisitionContext -> AcquisitionStrategy.Scripted(pack.owner, p.key, p.description) }
            }
            val items = result.providers.filterNot { it.key.startsWith("#") }
                .mapNotNull { p -> Identifier.tryParse(p.key)?.let { it to strategy(p) } }.toMap()
            val tags = result.providers.filter { it.key.startsWith("#") }
                .mapNotNull { p -> Identifier.tryParse(p.key.removePrefix("#"))?.let { it to strategy(p) } }.toMap()
            AcquisitionRegistry.register(KeyedProvider(pack.owner, pack.namespace, items, tags))
        }
        for (type in result.recipeTypes) {
            if (pack.auto && RecipeTypeParsers.forType(type).isNotEmpty()) {
                errors += "recipe type $type: $SHADOWED parser"
                continue
            }
            RecipeTypeParsers.register(type, pack.owner, RecipeTypeParser { obj, tags ->
                val json = agent.scriptEngine.parsePackRecipe(pack.owner, type, obj.toString()) ?: return@RecipeTypeParser emptyList()
                PackRecipes.fromScriptJson(json, null, "script ${pack.owner} ($type)", tags)
            })
        }
    }

    private fun registerTool(name: String, errors: MutableList<String>): Boolean {
        if (!name.matches(TOOL_NAME)) {
            errors += "tool '$name': use letters, digits and underscores, starting with a letter"
            return false
        }
        if (ToolRegistry.get(name) != null) {
            errors += "tool '$name' already exists; skipped"
            return false
        }
        return true
    }

    fun getAction(name: String): SavedActionData? = synchronized(lock) {
        val pack = loaded.firstOrNull { !it.pack.auto && name in it.status.actions }?.pack ?: return null
        runCatching { PackActions.read(pack.actionsFile) }.getOrNull()?.firstOrNull { it.name == name }
    }

    fun removeAction(name: String): Boolean = synchronized(lock) {
        var removed = false
        for (l in loaded) {
            if (l.pack.auto || name !in l.status.actions) continue
            val existing = runCatching { PackActions.read(l.pack.actionsFile) }.getOrDefault(emptyList())
            val remaining = existing.filterNot { it.name == name }
            if (remaining.size != existing.size) {
                PackActions.write(l.pack.actionsFile, remaining)
                removed = true
            }
        }
        if (removed) {
            loaded = loaded.map { l ->
                if (l.pack.auto || name !in l.status.actions) l
                else Loaded(l.pack, l.status.copy(actions = l.status.actions - name), l.toolNames - name)
            }
            fingerprint = currentFingerprint()
        }
        removed
    }

    fun recordActionOutcome(
        name: String,
        succeeded: Boolean,
        error: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SavedActionData? {
        val updated = synchronized(lock) {
            val l = loaded.firstOrNull { !it.pack.auto && name in it.status.actions } ?: return null
            val existing = runCatching { PackActions.read(l.pack.actionsFile) }.getOrDefault(emptyList())
            val current = existing.firstOrNull { it.name == name } ?: return null
            val next = SavedActionStore.applyOutcome(
                current, succeeded, error, nowMs
            )
            PackActions.write(l.pack.actionsFile, existing.map { if (it.name == name) next else it })
            fingerprint = currentFingerprint()
            next
        }
        ToolRegistry.register(SavedActionTool(updated))
        return updated
    }

    fun saveAction(packId: String, data: SavedActionData): String = synchronized(lock) {
        val dir = root.resolve(packId)
        val pack = ModPack(packId, dir)
        val actions = runCatching { PackActions.read(pack.actionsFile) }.getOrDefault(emptyList()).filter { it.name != data.name } + data
        PackActions.write(pack.actionsFile, actions)
        fingerprint = currentFingerprint()
        val enabled = packId == GLOBAL_PACK || Platform.INSTANCE.isModLoaded(packId)
        if (enabled) ToolRegistry.register(SavedActionTool(data))
        loaded = loaded.map { l ->
            if (l.pack.id != packId || l.pack.auto || data.name in l.toolNames) l
            else Loaded(l.pack, l.status.copy(actions = l.status.actions + data.name), l.toolNames + data.name)
        }
        if (enabled && loaded.none { it.pack.id == packId && !it.pack.auto }) reload()
        if (enabled) "filed under pack '$packId' (${pack.actionsFile.fileName})"
        else "filed under pack '$packId', which loads only when the mod '$packId' is installed"
    }

    private fun packHash(pack: ModPack) = PackTrust.hash(pack.dir.resolve(PackManifest.FILE), pack.scripts())

    fun defaultTools(): Set<String> = loaded.filter { it.status.defaultTools }.flatMap { it.toolNames }.toSet()

    // approves javaAccess and voice for the current pack hash
    fun approve(packId: String): String = synchronized(lock) {
        val pack = PackDiscovery.discover(root) { Platform.INSTANCE.isModLoaded(it) }.enabled.firstOrNull { it.id == packId }
            ?: return "no enabled pack '$packId'"
        val manifest = PackManifest.read(pack.dir).getOrElse { return "${PackManifest.FILE}: ${it.message}" }
        val valid = manifest.javaAccess.filter { PackTrust.invalidReason(it) == null }
        val voice = manifest.voice.filter { it in PackTrust.VOICE_GRANTS }.distinct()
        if (valid.isEmpty() && voice.isEmpty()) return "pack '$packId' requests no grantable javaAccess or voice"
        val approvals = PackTrust.read(agent.dataDir) + (packId to PackApproval(packHash(pack), valid, voice))
        PackTrust.write(agent.dataDir, approvals)
        logger.info("Pack {}: javaAccess {} and voice {} approved by the user", packId, valid, voice)
        reload()
        "approved " + listOfNotNull("javaAccess $valid".takeIf { valid.isNotEmpty() }, "voice $voice".takeIf { voice.isNotEmpty() }).joinToString(" and ") + " for '$packId'"
    }

    // approves javaAccess and voice for a mod's bot layer across future edits
    fun approveAuto(modId: String, prefixes: List<String>? = null): String = synchronized(lock) {
        val dir = PackLayers.live(modId)
        val manifest = PackManifest.read(dir).getOrElse { return "${PackManifest.FILE}: ${it.message}" }
        val wanted = (prefixes ?: manifest.javaAccess).filter { PackTrust.invalidReason(it) == null }
        val voice = manifest.voice.filter { it in PackTrust.VOICE_GRANTS }.distinct()
        if (wanted.isEmpty() && voice.isEmpty()) return "the bot layer of '$modId' requests no grantable javaAccess or voice"
        val approvals = PackTrust.readAuto()
        val before = approvals[modId]
        val merged = PackApproval("", ((before?.javaAccess ?: emptyList()) + wanted).distinct(), ((before?.voice ?: emptyList()) + voice).distinct())
        PackTrust.writeAuto(approvals + (modId to merged.copy(allow = before?.allow.orEmpty(), deny = before?.deny.orEmpty())))
        runCatching {
            val now = System.currentTimeMillis()
            Gaps.all()
                .filter {
                    it.mod == modId &&
                        it.status == Gap.PARKED &&
                        PackDevLane.isAwaitingNote(it.notes.lastOrNull())
                }
                .forEach { g ->
                    Gaps.update(g.id) {
                        it.copy(status = Gap.FIXED, fixedAt = now, notes = it.notes + "Java access approved")
                    }
                }
            Inbox.open().filter { it.kind == "prefix" && it.mod == modId }
                .filter { item -> item.data["prefixes"].orEmpty().split(',').filter { it.isNotBlank() }.all { it in merged.javaAccess } }
                .forEach { Inbox.close(it.id) }
        }.onFailure { logger.warn("Pack {}: failed to update gaps/inbox after approval: {}", modId, it.toString()) }
        logger.info("Pack {}{}: javaAccess {} and voice {} approved by the user", modId, ModPack.AUTO_SUFFIX, merged.javaAccess, merged.voice)
        reload()
        "approved javaAccess ${merged.javaAccess}" + (if (merged.voice.isNotEmpty()) " and voice ${merged.voice}" else "") + " for the bot layer of '$modId'"
    }

    private fun requestApproval(modId: String, missing: List<String>) {
        if (missing.isEmpty()) return
        runCatching {
            Inbox.post("prefix", modId, missing.sorted().joinToString(","),
                title = "Approve Java access for $modId's bot layer: ${missing.joinToString()}",
                detail = "The pack developer's scripts for $modId want to reach these packages through host. Approving keeps " +
                    "them approved across its later edits; files that need them stay off until then. Every call still passes " +
                    "the member check, and on servers host calls only read.",
                blocking = true, data = mapOf("prefixes" to missing.joinToString(",")))
        }.onFailure { logger.warn("Pack {}: failed to post approval request: {}", modId, it.toString()) }
    }

    private fun currentFingerprint(): List<String> =
        PackDiscovery.fingerprint(root) + PackDiscovery.fingerprint(PackLayers.root()).map { "auto/$it" }

    fun hasPackAction(name: String): Boolean = loaded.any { name in it.toolNames }

    // mod or mod+auto
    fun packOwnerOf(toolName: String): String? = loaded.firstOrNull { toolName in it.toolNames }?.pack?.owner

    fun tick() {
        if (++pollTicks >= 40) {
            pollTicks = 0
            if (loadedOnce && reloading.compareAndSet(false, true)) agent.scope.launch {
                try {
                    val now = currentFingerprint()
                    if (now != fingerprint) {
                        logger.info("Pack files changed; reloading")
                        reload()
                    }
                } catch (e: Exception) {
                    logger.warn("Pack reload failed: {}", e.toString())
                } finally {
                    reloading.set(false)
                }
            }
        }
        if (!agent.scriptEngine.available || loaded.isEmpty()) return
        val player = agent.client.player ?: return
        if (lastHealth >= 0 && player.health < lastHealth) {
            fire("damage", mapOf("amount" to (lastHealth - player.health).toDouble(), "health" to player.health.toDouble()))
        }
        lastHealth = player.health
        if (++eventTicks >= 20) {
            eventTicks = 0
            fire("tick", mapOf("health" to player.health.toDouble(), "food" to player.foodData.foodLevel))
            val inv = player.inventory.nonEmptyStacks().groupingBy { it.value.itemId }.fold(0) { n, s -> n + s.value.count }
            val previous = lastInventory
            if (previous != null && previous != inv) {
                val changes = (previous.keys + inv.keys).associate { idString(it) to ((inv[it] ?: 0) - (previous[it] ?: 0)) }.filterValues { it != 0 }
                fire("inventory", mapOf("changes" to changes))
            }
            lastInventory = inv
        }
    }

    // null leaves the transcript alone
    fun interceptVoice(t: Transcript): Intercepted? {
        if (!agent.scriptEngine.available || loaded.none { "listen" in it.status.voiceGranted }) return null
        return agent.scriptEngine.interceptVoice(mapOf("speaker" to t.speaker.name, "uuid" to t.speaker.playerId?.toString(),
            "text" to t.text, "line" to t.utterance.line, "transport" to t.speaker.transport, "overlapsWith" to t.utterance.overlapsWith)
            .filterValues { it != null })
    }

    fun fire(name: String, data: Map<String, Any?>) {
        if (agent.scriptEngine.available && loaded.isNotEmpty()) agent.scriptEngine.firePackEvent(name, data)
    }

    companion object {
        private val TOOL_NAME = Regex("[a-zA-Z][a-zA-Z0-9_]*")
        const val SHADOWED = "skipped, the human pack already has this"
    }
}

class PackTool(val packId: String, val spec: PackToolSpec) : TypedTool {
    override val name = spec.name
    override val description = spec.description
    override val parameters = spec.parameters
    override val isAction = spec.isAction
    override val timeoutMs = spec.timeoutMs

    override suspend fun perform(agent: Agent, args: Map<String, Any?>) = agent.scriptEngine.callPackTool(packId, spec, args)
}
