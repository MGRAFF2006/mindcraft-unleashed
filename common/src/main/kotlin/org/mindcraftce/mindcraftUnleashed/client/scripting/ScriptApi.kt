package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.tags.TagKey
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.proxy.ProxyArray
import org.graalvm.polyglot.proxy.ProxyExecutable
import org.graalvm.polyglot.proxy.ProxyObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.MineTool
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.platform.OperatorScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.ScreenKeys
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ActivateBlockTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ContainerTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ObtainTool
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.core.voice.Pcm
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceOutput
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.EmptyCoroutineContext
import org.mindcraftce.mindcraftUnleashed.core.packs.PackGrants
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool

object ScriptApi {

    // EVENT disables action tools during pack load and event handlers so they can't move the bot mid-task
    enum class Mode { ACTION, EVENT }

    interface Registrar {
        fun tool(spec: PackToolSpec, fn: Value)
        fun provider(spec: PackProviderSpec, fn: Value)
        fun recipeType(type: String, fn: Value)
        fun ownTool(name: String): Value? = null
        // false if the pack already hit MAX_HANDLERS
        fun on(event: String, fn: Value): Boolean
        // voice.intercept hook, last one wins
        fun intercept(fn: Value)
        fun test(spec: PackTestSpec, fn: Value) {}
    }

    class PackScope(
        val id: String,
        val store: PackStore,
        val registrar: Registrar,
        val javaAccess: List<String> = emptyList(),
        val voice: Set<String> = emptySet(),
        val dir: Path? = null,
    )

    class Runtime(
        // lazy so pack contexts can run without a game client
        private val agentRef: () -> Agent,
        val logs: MutableList<String>,
        val mode: Mode = Mode.ACTION,
        val pack: PackScope? = null,
        val depth: Int = 0,
        val job: Job? = null,
    ) {
        constructor(agent: Agent, logs: MutableList<String>, mode: Mode = Mode.ACTION, pack: PackScope? = null, depth: Int = 0, job: Job? = null) :
            this({ agent }, logs, mode, pack, depth, job)

        val agent: Agent get() = agentRef()

        fun requireAction(what: String) {
            if (mode != Mode.ACTION) throw IllegalStateException("$what is not available at pack load or in event handlers (use brain.notify)")
        }
    }

    const val MAX_HANDLERS = 32
    val VOICE_EVENTS = setOf("voiceStart", "voiceEnd", "voice", "speechDone")
    val EVENTS = setOf("chat", "taskDone", "taskFailed", "death", "damage", "inventory", "tick") + VOICE_EVENTS

    fun bind(context: Context, rt: Runtime) {
        val bindings = context.getBindings("js")
        val packId = rt.pack?.id ?: "script"
        fun put(global: String, value: Any) {
            if (PackGrants.CLIENT.allows(packId, global)) {
                bindings.putMember(global, value)
            }
        }
        put("bot", BotBinding(rt))
        put("world", WorldBinding(rt))
        put("skills", SkillsBinding(rt))
        put("mods", ModsBinding())
        put("registry", RegistryBinding())
        put("tools", ToolsBinding(rt))
        put("menu", MenuBinding(rt))
        put("brain", BrainBinding(rt))
        put("screen", ScreenBinding(rt))
        // mod objects only for packs with approved javaAccess, never at load or in event handlers
        rt.pack?.takeIf { it.javaAccess.isNotEmpty() && rt.mode == Mode.ACTION }?.let { p ->
            val guard = p.id.takeIf { it.endsWith(ModPack.AUTO_SUFFIX) || it.endsWith(ModPack.STAGING_SUFFIX) }
                ?.removeSuffix(ModPack.AUTO_SUFFIX)?.removeSuffix(ModPack.STAGING_SUFFIX)
                ?.let { mod -> BotLayerGuard(mod, PackTrust.readAuto()[mod]) }
            if (!rt.agent.fairPlay) bindings.putMember("host", HostBinding(p.javaAccess, p.id, guard))
        }
        put("obtain", ProxyExecutable { a -> SkillsBinding(rt).obtain(a.getOrNull(0)?.asString() ?: "", a.getOrNull(1)?.takeIf { it.fitsInInt() }?.asInt() ?: 1) })
        rt.pack?.let { p ->
            put("pack", PackBinding(p))
            put("events", EventsBinding(p))
            put("store", StoreBinding(p.store))
            bindings.putMember("voice", VoiceBinding(p, rt))
        }

        val logFn = ProxyExecutable { args ->
            rt.logs.add(args.joinToString(" ") { stringify(it) })
            null
        }
        bindings.putMember("log", logFn)
        bindings.putMember("console", ProxyObject.fromMap(
            mapOf("log" to logFn, "info" to logFn, "warn" to logFn, "error" to logFn, "debug" to logFn)
        ))
    }

    class BotBinding(private val rt: Runtime) {
        private val agent get() = rt.agent

        @ScriptAccessible
        fun getHealth(): Float = agent.client.player?.health ?: 0f

        @ScriptAccessible
        fun getFood(): Int = agent.client.player?.foodData?.foodLevel ?: 0

        @ScriptAccessible
        fun getPosition(): Any {
            val pos = agent.client.player?.position() ?: return guest(emptyMap())
            return guest(mapOf("x" to pos.x, "y" to pos.y, "z" to pos.z))
        }

        @ScriptAccessible
        fun getDimension(): String = agent.client.level?.dimension()?.identifier()?.let { idString(it) } ?: ""

        @ScriptAccessible
        fun chat(msg: String) { agent.sendChat(msg) }

        @ScriptAccessible
        fun log(msg: String) { rt.logs.add(msg) }

        @ScriptAccessible
        fun getInventory(): Any {
            val stacks = agent.client.player?.inventory?.nonEmptyStacks().orEmpty()
            return guest(stacks.map { (slot, stack) -> mapOf("slot" to slot, "name" to idString(stack.itemId), "count" to stack.count,
                "label" to stack.hoverName.string) })
        }

        @ScriptAccessible
        fun count(item: String): Int = Identifier.tryParse(item)?.let { agent.inventoryOps.countItem(it) } ?: 0

        // runs directly without ActionManager since the script itself is the active action
        @ScriptAccessible
        fun execTool(name: String, args: Value?): String = runTool(rt, name, args).text

        @ScriptAccessible
        fun sleep(ms: Int) {
            rt.requireAction("bot.sleep")
            inCaller(rt) { delay(ms.coerceIn(0, 60_000).toLong()) }
        }
    }

    class ScreenBinding(private val rt: Runtime) {
        private val client get() = rt.agent.client

        private fun scriptScreen() = client.currentScreen()?.takeUnless { it is OperatorScreen }

        @ScriptAccessible fun isOpen(): Boolean = scriptScreen() != null

        @ScriptAccessible fun title(): String? = scriptScreen()?.title?.string

        @ScriptAccessible fun kind(): String? = scriptScreen()?.javaClass?.name

        @ScriptAccessible
        fun type(text: String): Boolean {
            rt.requireAction("screen.type")
            return inCaller(rt) {
                onMainThread {
                    val screen = scriptScreen() ?: return@onMainThread false
                    text.codePoints().forEach { screen.charTyped(CharacterEvent(it)) }
                    true
                }
            }
        }

        @ScriptAccessible fun key(spec: String): Boolean = hold(spec, 0)

        @ScriptAccessible
        fun hold(spec: String, ms: Int): Boolean {
            rt.requireAction("screen.key")
            val (key, mods) = ScreenKeys.parse(spec) ?: throw IllegalArgumentException("unknown key '$spec'")
            val chord = ScreenKeys.modifierKeys(mods) + key
            return inCaller(rt) {
                if (onMainThread { scriptScreen() } == null) return@inCaller false
                try {
                    onMainThread { scriptScreen()?.let { s -> chord.forEach { s.keyPressed(KeyEvent(it, 0, mods)) } } }
                    delay(ms.coerceIn(30, 5_000).toLong())
                } finally {
                    cleanup { onMainThread { scriptScreen()?.let { s -> chord.reversed().forEach { s.keyReleased(KeyEvent(it, 0, mods)) } } } }
                }
                true
            }
        }

        @ScriptAccessible
        fun close(): Boolean {
            rt.requireAction("screen.close")
            return inCaller(rt) {
                onMainThread {
                    if (client.currentScreen() is OperatorScreen) return@onMainThread false
                    val player = client.player
                    when {
                        player != null && player.containerMenu !== player.inventoryMenu -> {
                            player.closeContainer()
                            true
                        }
                        scriptScreen() != null -> {
                            client.showScreen(null)
                            true
                        }
                        else -> false
                    }
                }
            }
        }
    }

    class ToolsBinding(private val rt: Runtime) : ProxyObject {
        private val run = ProxyExecutable { a ->
            val name = a.getOrNull(0)?.takeIf { it.isString }?.asString() ?: ""
            own(name)?.let { fn -> return@ProxyExecutable callOwn(fn, a.getOrNull(1)) }
            resultObject(runTool(rt, name, a.getOrNull(1)))
        }

        // draft tools aren't in ToolRegistry while staged so pack tests call them directly
        private fun own(name: String): Value? = if (ToolRegistry.get(name) != null) null else rt.pack?.registrar?.ownTool(name)

        private fun callOwn(fn: Value, args: Value?): Any =
            resultObject(GraalPacks.toResult(if (args == null || args.isNull) fn.execute(guest(emptyMap<String, Any?>())) else fn.execute(args), emptyList()))
        private val list = ProxyExecutable { guest(ToolRegistry.all().map { it.name }.sorted()) }

        override fun getMember(key: String): Any? = when (key) {
            "run" -> run
            "list" -> list
            else -> ToolRegistry.get(key)?.let { ProxyExecutable { a -> resultObject(runTool(rt, key, a.getOrNull(0))) } }
                ?: own(key)?.let { fn -> ProxyExecutable { a -> callOwn(fn, a.getOrNull(0)) } }
        }

        override fun getMemberKeys(): Any = guest(listOf("run", "list") + ToolRegistry.all().map { it.name }.sorted())

        override fun hasMember(key: String): Boolean = key == "run" || key == "list" || ToolRegistry.get(key) != null || own(key) != null

        override fun putMember(key: String, value: Value?) = throw UnsupportedOperationException("tools is read-only")
    }

    class WorldBinding(private val rt: Runtime) {
        private val agent get() = rt.agent

        @ScriptAccessible
        fun getNearbyBlocks(radius: Int): Any {
            val player = agent.client.player ?: return guest(emptyList())
            return guest(agent.worldReader.getNearbyBlocks(player.blockPosition(), radius).take(50).map {
                mapOf("x" to it.pos.x, "y" to it.pos.y, "z" to it.pos.z, "name" to it.name)
            })
        }

        @ScriptAccessible
        fun getNearbyEntities(radius: Double): Any {
            return guest(agent.worldReader.getNearbyEntities(radius).map {
                mapOf("name" to it.name, "type" to it.type,
                    "x" to it.pos.x, "y" to it.pos.y, "z" to it.pos.z,
                    "health" to it.health, "distance" to it.distance)
            })
        }

        @ScriptAccessible
        fun getBlockAt(x: Int, y: Int, z: Int): Any? {
            val level = agent.client.level ?: return null
            val pos = BlockPos(x, y, z)
            val info = runBlocking { onMainThread {
                if (agent.client.level !== level || !agent.worldReader.canSee(pos) || level.getBlockState(pos).isAir) null
                else BlockStates.read(level, pos)
            } } ?: return null
            return guest(mapOf("name" to idString(info.id), "x" to x, "y" to y, "z" to z,
                "properties" to info.properties, "blockEntity" to info.blockEntity?.let { idString(it) }))
        }

        @ScriptAccessible
        fun findBlocks(block: String, radius: Int, max: Int): Any {
            val id = Identifier.tryParse(block) ?: return guest(emptyList())
            val found = inCaller(rt) { agent.worldReader.findBlocksFast(id, max.coerceIn(1, 256), radius.coerceIn(1, 256)) }
            return guest(found.map { mapOf("x" to it.x, "y" to it.y, "z" to it.z) })
        }
    }

    class ModsBinding {
        @ScriptAccessible
        fun getLoader(): String = Platform.INSTANCE.loaderName

        @ScriptAccessible
        fun isLoaded(modId: String): Boolean = Platform.INSTANCE.isModLoaded(modId)

        @ScriptAccessible
        fun list(): Any = guest(Platform.INSTANCE.loadedMods().map {
            mapOf("id" to it.id, "name" to it.name, "version" to it.version)
        })

        @ScriptAccessible
        fun findBlocks(query: String): Any {
            val q = ItemNames.key(query)
            val named = BuiltInRegistries.BLOCK.keySet().filter { id ->
                q.isNotEmpty() && ItemNames.key(
                    BuiltInRegistries.BLOCK.getOptional(id).orElse(null)?.name?.string.orEmpty()).contains(q)
            }
            return guest((BuiltInRegistries.BLOCK.keySet().filter { query.isBlank() || it.toString().contains(query.trim().lowercase()) } + named)
                .distinct().map { idString(it) }.sorted().take(100))
        }

        @ScriptAccessible
        fun findItems(query: String): Any =
            guest(ItemNames.search(query).map { idString(it) }.sorted().take(100))

        @ScriptAccessible
        fun displayName(item: String): String? = Identifier.tryParse(item)?.let { ItemNames.displayName(it) }

        @ScriptAccessible
        fun findEntityTypes(query: String): Any = search(BuiltInRegistries.ENTITY_TYPE.keySet(), query)
    }

    class RegistryBinding {
        @ScriptAccessible fun items(namespace: String): Any = byNamespace(BuiltInRegistries.ITEM, namespace)
        @ScriptAccessible fun blocks(namespace: String): Any = byNamespace(BuiltInRegistries.BLOCK, namespace)
        @ScriptAccessible fun entities(namespace: String): Any = byNamespace(BuiltInRegistries.ENTITY_TYPE, namespace)
        @ScriptAccessible fun menus(namespace: String): Any = byNamespace(BuiltInRegistries.MENU, namespace)

        @ScriptAccessible
        fun itemTags(item: String): Any {
            val id = Identifier.tryParse(item)?.takeIf { BuiltInRegistries.ITEM.containsKey(it) } ?: return guest(emptyList())
            return guest(BuiltInRegistries.ITEM.getValue(id).builtInRegistryHolder().tags().map { it.location().toString() }.toList().sorted())
        }

        @ScriptAccessible
        fun tagItems(tag: String): Any = tagMembers(BuiltInRegistries.ITEM, Registries.ITEM, tag)

        @ScriptAccessible
        fun tagBlocks(tag: String): Any = tagMembers(BuiltInRegistries.BLOCK, Registries.BLOCK, tag)

        private fun <T : Any> tagMembers(reg: Registry<T>, key: ResourceKey<out Registry<T>>, tag: String): Any {
            val id = Identifier.tryParse(tag.removePrefix("#")) ?: return guest(emptyList())
            return guest(reg.getTagOrEmpty(TagKey.create(key, id)).map { idString(reg.getKey(it.value())!!) }.sorted())
        }

        private fun <T : Any> byNamespace(reg: Registry<T>, namespace: String): Any =
            guest(reg.keySet().filter { namespace.isBlank() || it.namespace == namespace }.map { idString(it) }.sorted())
    }

    class SkillsBinding(private val rt: Runtime) {
        @ScriptAccessible
        fun goTo(x: Int, y: Int, z: Int): String = action("skills.goTo") {
            describePath(rt.agent.navigation.goTo(BlockPos(x, y, z)), "(${x}, ${y}, ${z})")
        }

        @ScriptAccessible
        fun mine(block: String, count: Int): String = action("skills.mine") {
            if (rt.agent.fairPlay) MineTool.perform(rt.agent, mapOf("block" to block, "count" to count)).text
            else describePath(rt.agent.navigation.mine(block, count), "$count $block")
        }

        @ScriptAccessible
        fun place(block: String, x: Int, y: Int, z: Int): String = action("skills.place") {
            if (!rt.agent.worldReader.canSee(BlockPos(x, y, z))) "Location out of sight"
            else if (!rt.agent.inventoryOps.equip(Identifier.parse(block))) "No $block to place"
            else if (rt.agent.blockInteraction.placeBlock(BlockPos(x, y, z))) "Placed $block at ($x, $y, $z)"
            else "Couldn't place $block at ($x, $y, $z)"
        }

        @ScriptAccessible
        fun attack(entityType: String): String = action("skills.attack") {
            val entity = rt.agent.worldReader.findNearestEntity(entityType) ?: return@action "No $entityType nearby"
            rt.agent.combat.attackUntilDead(entity)
        }

        @ScriptAccessible
        fun craft(item: String, count: Int): String = action("skills.craft") {
            rt.agent.crafting.craft(Identifier.parse(item), count).message
        }

        @ScriptAccessible
        fun useBlock(x: Int, y: Int, z: Int, opts: Value?): String = action("skills.useBlock") {
            val args = HashMap<String, Any?>(mapOf("x" to x, "y" to y, "z" to z))
            args.putAll(valueToArgs(opts))
            ActivateBlockTool.execute(rt.agent, args)
        }

        @ScriptAccessible
        fun obtain(item: String, count: Int): Any {
            rt.requireAction("obtain")
            val id = Identifier.tryParse(item) ?: return resultObject(ToolResult.failed("Invalid item id '$item'", ToolCodes.BAD_ARGS))
            return resultObject(runSkillResult(rt) { ObtainTool.obtainNested(rt.agent, id, count.coerceAtLeast(1), rt.depth) })
        }

        private inline fun action(what: String, crossinline block: suspend () -> String): String {
            rt.requireAction(what)
            return runSkill(rt) { block() }
        }
    }

    // wraps ContainerTool with keepOpen so the screen stays open between calls
    class MenuBinding(private val rt: Runtime) {
        private var pos: BlockPos? = null

        @ScriptAccessible
        fun open(x: Int, y: Int, z: Int): Any {
            pos = BlockPos(x, y, z)
            return container("open")
        }

        @ScriptAccessible
        fun slots(): Any {
            rt.requireAction("menu.slots")
            val menu = inCaller(rt) {
                ContainerTool.heldMenu(rt.agent) ?: onMainThread { rt.agent.client.player?.let { p -> p.containerMenu.takeIf { it !== p.inventoryMenu } } }
            } ?: return guest(emptyList())
            return guest(inCaller(rt) { rt.agent.menuOps.slots(menu) }.map {
                mapOf("index" to it.index, "item" to it.item?.let { i -> idString(i) }, "count" to it.count, "block" to it.block)
            })
        }

        @ScriptAccessible
        fun deposit(item: String, count: Int, slots: Value?): Any = container("deposit", "item" to item, "count" to count, "slot" to slotList(slots))

        @ScriptAccessible
        fun withdraw(item: String?, count: Int, slots: Value?): Any = container("withdraw", "item" to item, "count" to count, "slot" to slotList(slots))

        @ScriptAccessible
        fun move(from: Int, to: Int, count: Int): Any = container("move", "from" to from, "to" to to, "count" to count)

        @ScriptAccessible
        fun button(id: Int): Any = container("button", "button" to id)

        @ScriptAccessible
        fun select(item: String): Any = container("button", "item" to item)

        @ScriptAccessible
        fun wait(slot: Int, condition: String?, timeoutMs: Int): Any =
            container("wait", "slot" to slot.toString(), "condition" to condition, "timeout" to (timeoutMs / 1000).coerceAtLeast(1))

        @ScriptAccessible
        fun close(): Any {
            rt.requireAction("menu.close")
            pos = null
            return resultObject(runSkillResult(rt) { ContainerTool.perform(rt.agent, mapOf("action" to "close")) })
        }

        private fun container(action: String, vararg extra: Pair<String, Any?>): Any {
            rt.requireAction("menu.$action")
            val p = pos ?: return resultObject(ToolResult.failed("call menu.open(x, y, z) first", ToolCodes.BAD_ARGS))
            val args = mutableMapOf<String, Any?>("action" to action, "x" to p.x, "y" to p.y, "z" to p.z, "keepOpen" to true)
            extra.forEach { (k, v) -> if (v != null) args[k] = v }
            return resultObject(runSkillResult(rt) { ContainerTool.perform(rt.agent, args) })
        }

        private fun slotList(v: Value?): String? = when {
            v == null || v.isNull -> null
            v.hasArrayElements() -> (0 until v.arraySize).joinToString(",") { v.getArrayElement(it).toString() }
            else -> v.toString()
        }
    }

    class BrainBinding(private val rt: Runtime) {
        @ScriptAccessible
        fun notify(text: String): Boolean {
            val key = rt.pack?.id ?: "script"
            val now = System.currentTimeMillis()
            synchronized(lastNotify) {
                if (now - (lastNotify[key] ?: 0L) < NOTIFY_GAP_MS) return false
                lastNotify[key] = now
            }
            rt.agent.onSystemEvent("PACK ${key}", text.take(500))
            return true
        }
    }

    class PackBinding(private val p: PackScope) {
        @ScriptAccessible fun getId(): String = p.id.removeSuffix(ModPack.AUTO_SUFFIX).removeSuffix(ModPack.STAGING_SUFFIX)

        @ScriptAccessible
        fun registerTool(spec: Value, fn: Value) {
            val kept = requireFn(fn, "registerTool")
            val name = spec.member("name")?.asString() ?: throw IllegalArgumentException("registerTool needs spec.name")
            val params = spec.member("params")?.takeIf { it.hasArrayElements() }?.let { arr ->
                (0 until arr.arraySize).map { i ->
                    val e = arr.getArrayElement(i)
                    ToolParameter(
                        name = e.member("name")?.asString() ?: throw IllegalArgumentException("$name: every param needs a name"),
                        type = e.member("type")?.asString() ?: "string",
                        description = e.member("description")?.asString() ?: "",
                        required = e.member("required")?.takeIf { it.isBoolean }?.asBoolean() ?: true,
                        enum = e.member("enum")?.takeIf { it.hasArrayElements() }?.let { en -> (0 until en.arraySize).map { j -> en.getArrayElement(j).asString() } },
                    )
                }
            }.orEmpty()
            val timeout = spec.member("timeoutMs")?.takeIf { it.fitsInLong() }?.asLong() ?: 0L
            p.registrar.tool(PackToolSpec(
                name = name,
                description = spec.member("description")?.asString() ?: "Pack ${p.id}: $name",
                parameters = params,
                isAction = spec.member("action")?.takeIf { it.isBoolean }?.asBoolean() ?: true,
                timeoutMs = timeout.coerceIn(0, MAX_TOOL_TIMEOUT_MS),
            ), kept)
        }

        @ScriptAccessible
        fun registerTest(spec: Value, fn: Value) {
            val kept = requireFn(fn, "registerTest")
            val name = spec.member("name")?.asString() ?: throw IllegalArgumentException("registerTest needs spec.name")
            val setup = spec.member("setup")?.takeIf { it.hasArrayElements() }?.let { a -> (0 until a.arraySize).map { a.getArrayElement(it).asString() } }.orEmpty()
            val timeout = spec.member("timeoutMs")?.takeIf { it.fitsInLong() }?.asLong() ?: 0L
            p.registrar.test(PackTestSpec(name, setup, timeout.coerceIn(0, MAX_TOOL_TIMEOUT_MS)), kept)
        }

        @ScriptAccessible
        fun registerProvider(spec: Value, fn: Value) {
            val kept = requireFn(fn, "registerProvider")
            val key = spec.member("item")?.asString() ?: spec.member("tag")?.asString()?.let { "#" + it.removePrefix("#") }
                ?: throw IllegalArgumentException("registerProvider needs spec.item or spec.tag")
            p.registrar.provider(PackProviderSpec(key, spec.member("description")?.asString() ?: "scripted by pack ${p.id}"), kept)
        }

        @ScriptAccessible
        fun registerRecipeType(type: String, fn: Value) {
            p.registrar.recipeType(type, requireFn(fn, "registerRecipeType"))
        }
    }

    class EventsBinding(private val p: PackScope) {
        @ScriptAccessible
        fun on(event: String, fn: Value): Boolean {
            if (event !in EVENTS) throw IllegalArgumentException("unknown event '$event' (${EVENTS.joinToString()})")
            if (event in VOICE_EVENTS) requireVoice(p, "listen", "events.on('$event')")
            return p.registrar.on(event, requireFn(fn, "events.on"))
        }
    }

    internal fun requireVoice(p: PackScope, grant: String, what: String) {
        if (grant !in p.voice) throw IllegalStateException("$what needs the pack's voice \"$grant\" grant: add \"voice\": [\"$grant\"] to pack.json and approve it")
    }

    class VoiceBinding(private val p: PackScope, private val rt: Runtime) {
        private val voice get() = rt.agent.voice

        @ScriptAccessible
        fun say(text: String, opts: Value?): Long {
            requireVoice(p, "speak", "voice.say")
            val priority = VoiceOutput.Priority.parse(opts?.member("priority")?.asString())
            if (!allow(priority)) return -1
            return voice.say(text.take(500), priority, opts?.member("line")?.asString(), "pack:${p.id}")
        }

        @ScriptAccessible
        fun play(path: String, opts: Value?): Long {
            requireVoice(p, "speak", "voice.play")
            val sounds = (p.dir ?: throw IllegalStateException("voice.play needs a pack folder")).resolve("sounds").normalize()
            val file = sounds.resolve(path).normalize()
            if (!file.startsWith(sounds) || !Files.isRegularFile(file)) throw IllegalArgumentException("no file '$path' in the pack's sounds/ folder")
            if (Files.size(file) > MAX_CLIP_BYTES) throw IllegalArgumentException("'$path' is larger than ${MAX_CLIP_BYTES / 1_000_000} MB")
            val audio = Pcm.fromWav(Files.readAllBytes(file))
            if (audio.pcm.size.toLong() * 1000 / audio.rate > MAX_CLIP_MS) throw IllegalArgumentException("'$path' is longer than ${MAX_CLIP_MS / 1000} s")
            val priority = VoiceOutput.Priority.parse(opts?.member("priority")?.asString())
            if (!allow(priority)) return -1
            val pcm = Pcm.resample(audio.pcm, audio.rate, Pcm.SAMPLE_RATE)
            return voice.play(pcm, priority, opts?.member("line")?.asString(), "pack:${p.id}")
        }

        @ScriptAccessible
        fun stop(id: Value?) {
            requireVoice(p, "speak", "voice.stop")
            voice.output.cancel(id?.takeIf { it.fitsInLong() }?.asLong())
        }

        @ScriptAccessible
        fun speakers(): Any {
            requireVoice(p, "listen", "voice.speakers")
            return guest(voice.router.speakers().map { mapOf("speaker" to it.speaker.name, "uuid" to it.speaker.playerId?.toString(),
                "speaking" to it.speaking, "lastHeardMs" to it.lastHeardMs, "lines" to it.lines.toList()) })
        }

        @ScriptAccessible fun isSpeaking(): Boolean = voice.output.isSpeaking

        @ScriptAccessible
        fun ignore(name: String, on: Boolean) {
            requireVoice(p, "listen", "voice.ignore")
            voice.router.ignore(name, on)
        }

        @ScriptAccessible
        fun available(): Any {
            val s = voice.status()
            return guest(mapOf("transports" to s["transports"], "speakingOn" to s["speakingOn"], "listen" to s["listen"], "speak" to s["speak"],
                "granted" to p.voice.toList()))
        }

        @ScriptAccessible
        fun intercept(fn: Value) {
            requireVoice(p, "listen", "voice.intercept")
            if (rt.mode != Mode.EVENT) return
            p.registrar.intercept(requireFn(fn, "voice.intercept"))
        }

        private fun allow(priority: VoiceOutput.Priority): Boolean {
            val now = System.currentTimeMillis()
            synchronized(spoken) {
                val times = spoken.getOrPut(p.id) { ArrayDeque() }
                while (times.isNotEmpty() && now - times.first() > 60_000) times.removeFirst()
                if (times.size >= SAY_PER_MINUTE) return false
                if (priority == VoiceOutput.Priority.INTERRUPT) {
                    if (now - (lastInterrupt[p.id] ?: 0L) < 60_000) return false
                    lastInterrupt[p.id] = now
                }
                times.addLast(now)
                return true
            }
        }

        companion object {
            private const val SAY_PER_MINUTE = 6
            private const val MAX_CLIP_MS = 30_000L
            private const val MAX_CLIP_BYTES = 8_000_000L
            private val spoken = HashMap<String, ArrayDeque<Long>>()
            private val lastInterrupt = HashMap<String, Long>()
        }
    }

    class StoreBinding(private val store: PackStore) {
        @ScriptAccessible fun get(key: String): Any? = store.get(key)?.let { jsonToGuest(it) }
        @ScriptAccessible fun set(key: String, value: Value?): Boolean = store.set(key, valueToJson(value))
        @ScriptAccessible fun remove(key: String): Boolean = store.remove(key)
        @ScriptAccessible fun keys(): Any = guest(store.keys())
    }

    private const val NOTIFY_GAP_MS = 10_000L
    const val MAX_TOOL_TIMEOUT_MS = 600_000L
    private val lastNotify = HashMap<String, Long>()

    // pin callbacks that outlive the call since SCOPED access releases unpinned args
    private fun requireFn(fn: Value, what: String): Value {
        if (!fn.canExecute()) throw IllegalArgumentException("$what needs a function")
        fn.pin()
        return fn
    }

    private fun Value.member(key: String): Value? = if (hasMember(key)) getMember(key)?.takeUnless { it.isNull } else null

    private fun runTool(rt: Runtime, name: String, args: Value?): ToolResult {
        var targetName = name
        var argMap = valueToArgs(args)
        // unwrap useTool so action tools check requireAction and never reenter ActionManager.execute
        if (targetName == TaskToolContracts.USE_TOOL.name) {
            val innerName = argMap["name"]?.toString()?.let(org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants::normalizeToolName)
                ?.takeIf { it.isNotBlank() }
                ?: return ToolResult.failed("useTool needs a 'name'", ToolCodes.BAD_ARGS)
            if (innerName == targetName) return ToolResult.failed("Refused: useTool cannot invoke itself recursively.", ToolCodes.BAD_ARGS)
            val rawInner = argMap["args"]
            argMap = when (rawInner) {
                null -> emptyMap()
                is String -> parseToolArgs(rawInner)
                is Map<*, *> -> rawInner.entries.associate { (k, v) -> k.toString() to v }
                else -> return ToolResult.failed("useTool 'args' must be an object or JSON string", ToolCodes.BAD_ARGS)
            }
            targetName = innerName
        }
        val tool = ToolRegistry.get(targetName) ?: return ToolResult.failed("Unknown tool: $targetName", ToolCodes.UNKNOWN_TOOL)
        if (tool.isAction) rt.requireAction("the action tool '$targetName'")
        val raw = runSkillResult(rt) { tool.perform(rt.agent, argMap) }
        return if (tool is SavedActionTool) {
            rt.agent.recordSavedActionOutcome(tool, raw)
        } else raw
    }

    fun resultObject(r: ToolResult): Any = guest(mapOf(
        "ok" to r.succeeded, "status" to r.status.wire, "text" to r.text, "code" to r.code, "blocker" to r.blocker
    ))

    // return guest proxies since the sandbox hides host List/Map methods from js
    internal fun guest(v: Map<String, Any?>): Any =
        ProxyObject.fromMap(v.mapValues { toGuestValue(it.value) })

    internal fun guest(v: List<Any?>): Any =
        ProxyArray.fromArray(*v.map { toGuestValue(it) }.toTypedArray())

    private fun toGuestValue(v: Any?): Any? = when (v) {
        is Map<*, *> -> ProxyObject.fromMap(v.entries.associate { (k, value) -> k.toString() to toGuestValue(value) })
        is List<*> -> ProxyArray.fromArray(*v.map { toGuestValue(it) }.toTypedArray())
        is JsonElement -> jsonToGuest(v)
        else -> v
    }

    fun jsonToGuest(e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonPrimitive -> when {
            e.isString -> e.content
            e.booleanOrNull != null -> e.booleanOrNull
            e.longOrNull != null -> e.longOrNull!!.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            else -> e.doubleOrNull
        }
        is JsonArray -> ProxyArray.fromArray(*e.map { jsonToGuest(it) }.toTypedArray())
        is JsonObject -> ProxyObject.fromMap(e.mapValues { jsonToGuest(it.value) })
    }

    fun valueToJson(v: Value?): JsonElement = when {
        v == null || v.isNull -> JsonNull
        v.isBoolean -> JsonPrimitive(v.asBoolean())
        v.isNumber -> if (v.fitsInLong()) JsonPrimitive(v.asLong()) else JsonPrimitive(v.asDouble())
        v.isString -> JsonPrimitive(v.asString())
        v.hasArrayElements() -> JsonArray((0 until v.arraySize).map { valueToJson(v.getArrayElement(it)) })
        v.hasMembers() && !v.canExecute() -> JsonObject(v.memberKeys.associateWith { valueToJson(v.getMember(it)) })
        else -> JsonPrimitive(v.toString())
    }

    // return skill failures as strings instead of throwing into js while still propagating cancellation
    private inline fun runSkill(rt: Runtime, crossinline block: suspend () -> String): String = try {
        inCaller(rt) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: InterruptedException) {
        throw e
    } catch (e: Exception) {
        val msg = "error: ${e.message ?: e.javaClass.simpleName}"
        rt.logs.add(msg)
        msg
    }

    private inline fun runSkillResult(rt: Runtime, crossinline block: suspend () -> ToolResult): ToolResult = try {
        inCaller(rt) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: InterruptedException) {
        throw e
    } catch (e: Exception) {
        val msg = "error: ${e.message ?: e.javaClass.simpleName}"
        rt.logs.add(msg)
        ToolResult.failed(msg, ToolCodes.ERROR)
    }

    // attach to the caller's job so cancelling the action stops the skill
    private inline fun <T> inCaller(rt: Runtime, crossinline block: suspend () -> T): T {
        val supervisor = rt.job?.let { SupervisorJob(it) }
        try {
            return runBlocking(supervisor ?: EmptyCoroutineContext) { block() }
        } finally {
            supervisor?.complete()
        }
    }

    private fun describePath(result: PathResult, subject: String): String = when (result) {
        PathResult.SUCCESS -> "Reached $subject"
        PathResult.TIMEOUT -> "Timed out going to $subject"
        PathResult.FAILED -> "Couldn't reach $subject"
        PathResult.CANCELLED, PathResult.TOO_FAR -> "Interrupted going to $subject"
        PathResult.NO_BARITONE -> "Pathfinding unavailable"
    }

    private fun search(ids: Set<Identifier>, query: String): Any {
        val q = query.trim().lowercase()
        return guest(ids.asSequence()
            .filter { q.isEmpty() || it.toString().contains(q) }
            .map { idString(it) }
            .sorted()
            .take(100)
            .toList())
    }

    fun valueToArgs(v: Value?): Map<String, Any?> {
        if (v == null || v.isNull || !v.hasMembers()) return emptyMap()
        val map = HashMap<String, Any?>()
        for (key in v.memberKeys) map[key] = jsToKotlin(v.getMember(key))
        return map
    }

    private fun jsToKotlin(v: Value?): Any? = when {
        v == null || v.isNull -> null
        v.isBoolean -> v.asBoolean()
        v.isNumber -> when {
            v.fitsInInt() -> v.asInt()
            v.fitsInLong() -> v.asLong()
            else -> v.asDouble()
        }
        v.isString -> v.asString()
        v.hasArrayElements() -> (0 until v.arraySize).joinToString(",") { stringify(v.getArrayElement(it)) }
        else -> v.toString()
    }

    private fun stringify(v: Value?): String = when {
        v == null || v.isNull -> "null"
        v.isString -> v.asString()
        else -> v.toString()
    }
}
