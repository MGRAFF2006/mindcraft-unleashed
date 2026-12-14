package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Card
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.AfterUpdate
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.Coverage
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DEEP
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DeepRun
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DeepState
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.UpdateResult
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.deepSubject
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.scripting.readAuto
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.slf4j.LoggerFactory
import java.time.LocalDate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

@Serializable
data class ResearchProgress(
    val done: List<String> = emptyList(),
    val itemsDone: List<String> = emptyList(),
    val dangerous: List<String> = emptyList(),
    val current: String? = null,
    val errors: Map<String, String> = emptyMap(),
    val announced: Boolean = false,
)

@Serializable
data class ResearchWanted(val mods: List<String> = emptyList())

const val DESIGN = "design"

fun designSubject(mod: String, version: String) = "design pass for $mod $version"

// places and uses mod blocks and items in the research world, saves what it sees to cards
class ResearchRunner(private val agent: Agent, private val bot: ResearchBot) {
    private val logger = LoggerFactory.getLogger("MindcraftResearch")
    private val itemTrial = ItemTrial(agent, bot)

    data class Progress(val mod: String?, val current: String?, val done: Int, val total: Int)
    @Volatile private var last = Progress(null, null, 0, 0)
    private var crashChecked = HashSet<String>()

    fun progress() = last

    private fun store(mod: String, version: String) =
        LockedJson("skills/${Library.safe(mod)}/${Library.safe(version)}/research.json", ResearchProgress.serializer()) { ResearchProgress() }

    private val wanted = LockedJson("research-wanted.json", ResearchWanted.serializer()) { ResearchWanted() }

    private fun mods(): List<String> {
        val all = QuickResearch.contentMods()
        val first = runCatching { wanted.read().mods }.getOrDefault(emptyList())
        val selected = agent.config.research.mods.takeIf { it.isNotEmpty() }?.filter { it in all } ?: all
        return selected.sorted().sortedBy { m -> first.indexOf(m).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    }

    suspend fun step(): Boolean {
        for (mod in mods()) {
            val version = QuickResearch.version(mod) ?: continue
            if (SkillStore.bundle(mod, version) == null) QuickResearch.run(mod)
            val st = store(mod, version)
            if (crashChecked.add("$mod@$version")) {
                st.modify { p ->
                    val updated = if (p.current != null) {
                        logger.warn("Research: {} was being tried when the client stopped; it is skipped from now on", p.current)
                        p.copy(dangerous = (p.dangerous + p.current).distinct(), current = null)
                    } else p
                    updated to Unit
                }
            }
            if (ModMap.stored(mod, version) == null) codeMap(mod)
            val blocks = BuiltInRegistries.BLOCK.keySet().filter { it.namespace == mod }.sortedBy { it.path }
            blocks.filter { isDebug(it) && it.toString() !in st.read().dangerous }.takeIf { it.isNotEmpty() }?.let { debug ->
                st.modify { p ->
                    p.copy(
                        dangerous = (p.dangerous + debug.map { it.toString() }).distinct(),
                        errors = p.errors + debug.associate { it.toString() to "a debug block; not tried" },
                    ) to Unit
                }
            }
            val items = items(mod)
            items.filter { isDebug(it) && it.toString() !in st.read().dangerous }.takeIf { it.isNotEmpty() }?.let { debug ->
                st.modify { p ->
                    p.copy(
                        dangerous = (p.dangerous + debug.map { it.toString() }).distinct(),
                        errors = p.errors + debug.associate { it.toString() to "a debug item; not tried" },
                    ) to Unit
                }
            }
            val q = st.read()
            val total = blocks.size + items.size
            val doneCount = q.done.size + q.itemsDone.size
            val nextBlock = blocks.firstOrNull { it.toString() !in q.done && it.toString() !in q.dangerous }
            val nextItem = if (nextBlock == null) items.firstOrNull { it.toString() !in q.itemsDone && it.toString() !in q.dangerous } else null
            val next = nextBlock ?: nextItem
            if (next == null) {
                if (!q.announced && total > 0) {
                    // rebuild code map with the seen menu classes before the design pass
                    codeMap(mod, refresh = true)
                    val updated = runCatching { afterUpdate(mod, version) }
                        .onFailure { logger.warn("Research: the update check of {} failed: {}", mod, it.message) }
                        .getOrNull()
                    runCatching { Coverage.refresh(mod, agent.config.research.deep.crossMod) }
                        .onFailure { logger.warn("Research: the coverage list of {} failed: {}", mod, it.message) }
                        .getOrNull()
                        ?.let { logger.info("Research: coverage of {}: {} entries, {} pending", mod, it.entries.size, it.count("pending")) }
                    updated?.let { u ->
                        val reopened = AfterUpdate.reopen(mod, version, u)
                        if (u.off.isNotEmpty()) {
                            Inbox.post(
                                "update",
                                mod,
                                "update-$version",
                                "$mod ${u.from} -> ${u.to}: ${u.off.size} bot-layer file(s) switched off",
                                "${u.passed} of ${u.tests} tests passed in the new version. Off: ${u.off.joinToString()}. $reopened coverage entries are pending again; a deep research covers them anew.",
                            )
                        }
                    }
                    announce(mod, version, blocks.size, items.size)
                }
                if (queueDesign(mod, version, blocks.size)) return true
                continue
            }
            last = Progress(mod, next.toString(), doneCount, total)
            bot.note = "trying $next (${doneCount + 1}/$total of $mod)"
            st.modify { it.copy(current = next.toString()) to Unit }
            bot.beat(force = true)
            val error = runCatching { if (nextBlock != null) tryBlock(mod, version, next) else tryItem(mod, version, next) }.exceptionOrNull()
            st.modify { r ->
                val errors = if (error != null) r.errors + (next.toString() to (error.message ?: error.toString()).take(300)) else r.errors
                val updated = if (nextBlock != null) {
                    r.copy(done = (r.done + next.toString()).distinct(), current = null, errors = errors)
                } else {
                    r.copy(itemsDone = (r.itemsDone + next.toString()).distinct(), current = null, errors = errors)
                }
                updated to Unit
            }
            return true
        }
        last = Progress(null, null, 0, 0)
        bot.note = "every mod researched"
        return false
    }

    private fun queueDesign(mod: String, version: String, blocks: Int): Boolean {
        if (!agent.config.research.design || !agent.packDev.canWork()) return false
        val subject = designSubject(mod, version)
        if (Gaps.get(Gaps.idFor(mod, DESIGN, subject)) != null) return false
        val menus = SkillStore.cards(mod, version).count { it.facts["observed.screen"]?.startsWith("Menu") == true }
        Gaps.record(mod, DESIGN, subject, agent.profile.name, "researched: $blocks block(s), $menus open a menu")
        bot.note = "designing $mod"
        logger.info("Research: {} researched; its design pass is queued", mod)
        agent.packDev.nudge()
        return true
    }

    private fun isDebug(id: Identifier) = id.path.split('_', '/').any { it == "debug" }

    fun queueDeep() {
        DeepRun.pickUp({ m -> QuickResearch.version(m) }, agent.config.research.deep.budgetUsd)
        for (mod in QuickResearch.contentMods()) {
            val version = QuickResearch.version(mod) ?: continue
            if (DeepRun.read(mod, version).phase != DeepState.QUEUED) continue
            if (!store(mod, version).read().announced) {
                wanted.modify { w ->
                    val updated = if (w.mods.firstOrNull() == mod) w else w.copy(mods = listOf(mod) + (w.mods - mod))
                    updated to Unit
                }
                continue
            }
            // wait for the design pass so deep research can build on its overview and machine files
            if (agent.config.research.design && agent.packDev.canWork() && Gaps.get(Gaps.idFor(mod, DESIGN, designSubject(mod, version))) == null) {
                continue
            }
            val subject = deepSubject(mod, version)
            val id = Gaps.idFor(mod, DEEP, subject)
            val gap = Gaps.get(id)
            when {
                gap == null -> Gaps.record(mod, DEEP, subject, agent.profile.name, "asked for by the owner")
                gap.status !in setOf(Gap.OPEN, Gap.WORKING) ->
                    Gaps.update(id) { it.copy(status = Gap.OPEN, claimedBy = null, notes = it.notes + "asked for again") }
                else -> continue
            }
            DeepRun.log(mod, version, "queued for the pack developer")
            logger.info("Research: deep research of {} {} is queued", mod, version)
            agent.packDev.nudge()
        }
    }

    // hold the research world lock
    private suspend fun afterUpdate(mod: String, version: String): UpdateResult? {
        val from = AfterUpdate.due(mod, version) ?: return null
        bot.note = "testing $mod's bot layer in $version"
        logger.info("Research: {} changed {} -> {}; testing its bot layer", mod, from, version)
        val approved = PackTrust.readAuto()[mod]?.javaAccess.orEmpty()
        val r = AfterUpdate.run(mod, version) { pack, sources ->
            agent.scriptEngine.runPackTests(pack, sources, approved) { t, i -> bot.prepareTestArea(i, t.setup) }
        }
        if (r != null) {
            logger.info("Research: {} after the update: {} of {} tests passed, switched off {}", mod, r.passed, r.tests, r.off.ifEmpty { listOf("nothing") })
            agent.packs.reload()
        }
        return r
    }

    private suspend fun codeMap(mod: String, refresh: Boolean = false) {
        bot.note = "reading $mod's code"
        val ok = runCatching { ModCode.index(mod) }.getOrNull() != null
        if (ok) {
            runCatching { onMainThread { ModMap.of(mod, refresh) } }
                .onFailure { logger.warn("Research: the code map of {} failed: {}", mod, it.message) }
        }
    }

    private fun items(mod: String): List<Identifier> = BuiltInRegistries.ITEM.keySet()
        .filter { it.namespace == mod }
        .sortedBy { it.path }
        .filter { BuiltInRegistries.ITEM.getValue(it) !is BlockItem }

    private fun announce(mod: String, version: String, blocks: Int, items: Int) {
        val cards = SkillStore.cards(mod, version)
        val screens = cards.count { it.facts["observed.screen"]?.startsWith("none") == false }
        val acting = cards.count { c -> listOf("observed.use", "observed.useOn").any { k -> c.facts[k]?.let { "nothing visible" !in it } == true } }
        ResearchQuestions.broadcast(
            mod,
            "The research bot finished $mod: $blocks block(s) tried in its world, $screens with a screen, " +
                "and $items item(s) used, $acting of which do something. Their cards (states, slots, what using an item does) answer knowledge(query) now.",
        )
        store(mod, version).modify { it.copy(announced = true) to Unit }
        logger.info("Research: {} done ({} blocks, {} items), the playing bots are told", mod, blocks, items)
    }

    private suspend fun tryItem(mod: String, version: String, id: Identifier) {
        val facts = itemTrial.run(id)
        val old = SkillStore.cards(mod, version).firstOrNull { it.id == id.toString() }
        val card = (old ?: Card(id.toString(), mod, id.path.replace('_', ' '))).copy(
            facts = old?.facts.orEmpty().filterKeys { !it.startsWith("observed.") } + facts,
            sources = (old?.sources.orEmpty().filter { !it.startsWith("research:") } + "research:${LocalDate.now()}"),
            confidence = "observed",
        )
        SkillStore.upsert(mod, version, card, "research")
        logger.info("Research: {} -> {}", id, facts.entries.joinToString { "${it.key}=${it.value.take(80)}" })
    }

    suspend fun researchNow(id: Identifier) {
        val mod = id.namespace
        val version = QuickResearch.version(mod) ?: error("$mod is not loaded here")
        if (SkillStore.bundle(mod, version) == null) QuickResearch.run(mod)
        val st = store(mod, version)
        if (id.toString() in st.read().dangerous) error("$id crashed the research client before; it is not tried again")
        st.modify { it.copy(current = id.toString()) to Unit }
        val isItem = BuiltInRegistries.BLOCK.getOptional(id).isEmpty && BuiltInRegistries.ITEM.getOptional(id).isPresent
        val error = runCatching { if (isItem) tryItem(mod, version, id) else tryBlock(mod, version, id) }.exceptionOrNull()
        st.modify { q ->
            val updated = if (isItem) {
                q.copy(itemsDone = (q.itemsDone + id.toString()).distinct(), current = null)
            } else {
                q.copy(done = (q.done + id.toString()).distinct(), current = null)
            }
            updated to Unit
        }
        error?.let { throw it }
    }

    private suspend fun serverAccepts(containerId: Int): Map<Int, String>? {
        val server = agent.client.singleplayerServer ?: return null
        val uuid = agent.client.player?.uuid ?: return null
        val future = CompletableFuture.supplyAsync(Supplier {
            val menu = server.playerList.getPlayer(uuid)?.containerMenu?.takeIf { it.containerId == containerId } ?: return@Supplier null
            val stacks = BuiltInRegistries.ITEM.keySet()
                .sortedBy { it.toString() }
                .filter { it.path != "air" }
                .map { it.toString() to ItemStack(BuiltInRegistries.ITEM.getValue(it)) }
            menu.slots.filter { it.container !is Inventory }.associate { s ->
                val takes = stacks.filter { (_, st) -> runCatching { s.mayPlace(st) }.getOrDefault(false) }.map { it.first }
                s.index to when {
                    takes.isEmpty() -> "accepts nothing"
                    takes.size >= stacks.size * 9 / 10 -> "accepts any item"
                    else -> "accepts ${takes.size}: " + takes.take(6).joinToString() + if (takes.size > 6) ", ..." else ""
                }
            }
        }, server)
        return withContext(Dispatchers.IO) {
            runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull()
        }
    }

    private suspend fun tryBlock(mod: String, version: String, id: Identifier) {
        val pos = bot.nextCell()
        bot.command("setblock ${pos.x} ${pos.y} ${pos.z} $id")
        val placed = bot.awaitClient(2_000) { c -> c.level?.let { BlockStates.read(it, pos).id == id } == true }
        delay(150)
        val facts = LinkedHashMap<String, String>()
        onMainThread {
            val level = agent.client.level ?: return@onMainThread
            val info = BlockStates.read(level, pos)
            facts["observed.placed"] = if (placed) "yes" else "no (the world shows ${info.id})"
            if (placed) {
                if (info.properties.isNotEmpty()) facts["observed.state"] = info.properties.entries.sortedBy { it.key }.joinToString { "${it.key}=${it.value}" }
                level.getBlockState(pos).lightEmission.takeIf { it > 0 }?.let { facts["observed.light"] = it.toString() }
                info.blockEntity?.let { facts["observed.blockEntity"] = it.toString() }
            }
        }
        if (placed) {
            val menu = agent.blockInteraction.interactAndAwait(pos, timeoutMs = 800, otherFaceTimeoutMs = 250, otherFaces = 2)
            // ask mayPlace on the integrated server's menu, client menus often have no real inventory
            val accepts = menu?.let { m -> serverAccepts(m.containerId) }
            if (menu != null) facts["observed.menuClass"] = menu.javaClass.name
            facts["observed.screen"] = if (menu == null) "none (right-click opens no menu)" else onMainThread {
                val type = runCatching { BuiltInRegistries.MENU.getKey(menu.type)?.toString() }.getOrNull() ?: menu.javaClass.simpleName
                val title = agent.client.currentScreen()?.title?.string?.takeIf { it.isNotBlank() }
                val slots = menu.slots.filter { it.container !is Inventory }.map { s ->
                    s.index to s.javaClass.simpleName.ifEmpty { "Slot" } + (accepts?.get(s.index)?.let { " ($it)" } ?: "")
                }
                ResearchDigest.describeMenu(type, title, slots)
            }
            if (menu != null) onMainThread { agent.client.player?.closeContainer() }
        }
        bot.clearCell(pos)
        val old = SkillStore.cards(mod, version).firstOrNull { it.id == id.toString() }
        val card = (old ?: Card(id.toString(), mod, id.path.replace('_', ' '), kind = "block")).copy(
            facts = old?.facts.orEmpty().filterKeys { !it.startsWith("observed.") } + facts,
            sources = (old?.sources.orEmpty().filter { !it.startsWith("research:") } + "research:${LocalDate.now()}"),
            confidence = "observed",
            usage = listOfNotNull(facts["observed.screen"]?.takeIf { !it.startsWith("none") }?.let { "It has a screen: open it with container(action=open) at the block." }),
        )
        SkillStore.upsert(mod, version, card, "research")
        logger.info("Research: {} -> {}", id, facts.entries.joinToString { "${it.key}=${it.value.take(60)}" })
    }
}
