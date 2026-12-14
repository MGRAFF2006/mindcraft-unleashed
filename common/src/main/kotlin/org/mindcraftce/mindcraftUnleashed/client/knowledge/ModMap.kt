package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.Serializable
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.block.EntityBlock
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.objectweb.asm.Opcodes
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class ModMap(
    val mod: String,
    val version: String,
    val classes: Int,
    val packages: List<Count> = emptyList(),
    val blocks: List<Thing> = emptyList(),
    val items: List<Thing> = emptyList(),
    val menus: List<Menu> = emptyList(),
    val recipeTypes: List<Thing> = emptyList(),
    val systems: List<SystemGroup> = emptyList(),
    val apis: List<Count> = emptyList(),
    val recipeClasses: List<String> = emptyList(),
) {
    @Serializable data class Count(val name: String, val count: Int)
    @Serializable data class Thing(val id: String, val cls: String, val blockEntity: String? = null, val blockEntityClass: String? = null)
    @Serializable data class Menu(val cls: String, val screens: List<String>, val syncsData: Boolean, val types: List<String> = emptyList())
    @Serializable data class SystemGroup(
        val cls: String,
        val kind: String,
        val members: List<String>,
        val also: List<String> = emptyList(),
    )

    fun describe(maxChars: Int = 4_000): String = buildString {
        append("Code map of $mod $version: $classes classes")
        if (packages.isNotEmpty()) append(" in ").append(packages.take(8).joinToString { "${it.name} (${it.count})" })
        append(".\n")
        if (systems.isNotEmpty()) {
            append("Systems (the mod's own bases and interfaces its things share; read these classes first):\n")
            systems.forEach { s -> append("- ${s.kind} ${s.cls}${s.also.takeIf { it.isNotEmpty() }?.let { " (is ${it.joinToString()})" } ?: ""}: ${s.members.size} - ${s.members.take(6).joinToString()}${if (s.members.size > 6) ", ..." else ""}\n") }
        }
        if (apis.isNotEmpty()) append("Loader APIs it uses: ").append(apis.joinToString { "${it.name} (${it.count})" }).append('\n')
        if (menus.isNotEmpty()) {
            append("Menus:\n")
            menus.forEach { m -> append("- ${m.cls}${m.types.takeIf { it.isNotEmpty() }?.let { " = ${it.joinToString()}" } ?: ""}" +
                "${if (m.syncsData) " (syncs data)" else ""}${m.screens.takeIf { it.isNotEmpty() }?.let { "; screen ${it.joinToString()}" } ?: ""}\n") }
        }
        val withBe = blocks.filter { it.blockEntityClass != null }
        if (withBe.isNotEmpty()) {
            append("Blocks with a block entity (block -> block entity class):\n")
            withBe.forEach { append("- ${it.id} ${it.cls.substringAfterLast('.')} -> ${it.blockEntityClass}\n") }
        }
        if (recipeTypes.isNotEmpty()) append("Recipe serializers: ").append(recipeTypes.joinToString { r ->
            r.id + (r.cls.takeIf { it.substringAfterLast('.') != "RecipeSerializer" && it != "?" }?.let { " ($it)" } ?: "") }).append('\n')
        if (recipeClasses.isNotEmpty()) append("Recipe classes: ").append(recipeClasses.joinToString()).append('\n')
        val itemClasses = items.groupBy { it.cls }.entries.sortedByDescending { it.value.size }
        if (itemClasses.isNotEmpty()) append("Item classes: ").append(itemClasses.take(20).joinToString { (c, l) -> "${c.substringAfterLast('.')} (${l.size})" }).append('\n')
    }.let { if (it.length > maxChars) it.take(maxChars) + "\n... (modSource(action=map) has the rest)" else it }

    companion object {
        private val logger = LoggerFactory.getLogger("MindcraftModMap")
        private const val FILE = "codemap.json"
        private const val MAX_SYSTEMS = 14
        private const val RECIPE = "net.minecraft.world.item.crafting.Recipe"

        fun stored(mod: String, version: String): ModMap? = SkillStore.dir(mod, version).resolve(FILE).takeIf { Files.isRegularFile(it) }
            ?.let { f -> runCatching { LenientJson.decodeFromString(serializer(), f.readText()) }.getOrNull() }

        fun of(mod: String, refresh: Boolean = false): ModMap? {
            val (version, _) = ModCode.source(mod) ?: return null
            if (!refresh) stored(mod, version)?.let { return it }
            val index = ModCode.index(mod) ?: return null
            val started = System.currentTimeMillis()
            val map = build(index)
            runCatching {
                val f = SkillStore.dir(mod, version).resolve(FILE)
                f.parent.createDirectories()
                f.writeText(FileJson.encodeToString(serializer(), map))
            }.onFailure { logger.warn("Could not store the code map of {}: {}", mod, it.message) }
            logger.info("Code map of {} {}: {} systems, {} menus in {} ms", mod, version, map.systems.size, map.menus.size, System.currentTimeMillis() - started)
            return map
        }

        fun build(index: CodeIndex): ModMap {
            val mod = index.modId
            val blocks = BuiltInRegistries.BLOCK.keySet().filter { it.namespace == mod }.sortedBy { it.path }.map { id ->
                val block = BuiltInRegistries.BLOCK.getValue(id)
                // detached block entity without a level, just to see its type and class
                val be = (block as? EntityBlock)?.let { runCatching { it.newBlockEntity(BlockPos.ZERO, block.defaultBlockState()) }.getOrNull() }
                Thing(id.toString(), block.javaClass.name, be?.let { BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(it.type)?.toString() }, be?.javaClass?.name)
            }
            val items = BuiltInRegistries.ITEM.keySet().filter { it.namespace == mod }.sortedBy { it.path }
                .map { it to BuiltInRegistries.ITEM.getValue(it) }.filter { it.second !is BlockItem }.map { (id, item) -> Thing(id.toString(), item.javaClass.name) }
            val recipeTypes = BuiltInRegistries.RECIPE_SERIALIZER.keySet().filter { it.namespace == mod }.sortedBy { it.path }
                .map { Thing(it.toString(), BuiltInRegistries.RECIPE_SERIALIZER.getValue(it)?.javaClass?.name ?: "?") }
            val observed = observedMenus(SkillStore.cards(mod, index.version))
            val menus = ModLinks.menus(index).map { Menu(it.name, it.screens, it.syncsData, observed[it.name].orEmpty().sorted()) }
            return assemble(index, blocks, items, menus, recipeTypes)
        }

        fun observedMenus(cards: List<Card>): Map<String, Set<String>> =
            cards.mapNotNull { c ->
                val cls = c.facts["observed.menuClass"] ?: return@mapNotNull null
                val type = c.facts["observed.screen"]?.takeIf { it.startsWith("Menu ") }?.removePrefix("Menu ")?.substringBefore(' ')?.substringBefore(',')
                    ?: listOfNotNull(c.facts["observed.use"], c.facts["observed.useOn"]).firstNotNullOfOrNull { OPENS.find(it)?.groupValues?.get(1) }
                    ?: return@mapNotNull null
                cls to type
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

        private val OPENS = Regex("""opens menu ([\w.-]+:[\w/.-]+)""")

        fun assemble(index: CodeIndex, blocks: List<Thing>, items: List<Thing>, menus: List<Menu>, recipeTypes: List<Thing>): ModMap {
            val packages = index.classes.keys.groupBy { pkg(it) }.map { Count(it.key, it.value.size) }
                .sortedWith(compareByDescending<Count> { it.count }.thenBy { it.name }).take(12)
            val registered = LinkedHashMap<String, MutableList<String>>()
            blocks.forEach { registered.getOrPut(it.cls) { mutableListOf() } += it.id }
            blocks.forEach { b -> b.blockEntityClass?.let { registered.getOrPut(it) { mutableListOf() } += "be:${b.blockEntity ?: b.id}" } }
            items.forEach { registered.getOrPut(it.cls) { mutableListOf() } += it.id }
            val recipeClasses = index.classes.values.filter { c -> c.access and Opcodes.ACC_INTERFACE == 0 &&
                (setOf(c.name) + ancestors(index, c.name)).any { n -> index.get(n)?.interfaces?.contains(RECIPE) == true } }.map { it.name }.sorted()
            return ModMap(index.modId, index.version, index.classes.size, packages, blocks, items, menus, recipeTypes, systems(index, registered), apis(index), recipeClasses)
        }

        private fun pkg(cls: String): String = cls.split('.').let { parts -> parts.take(minOf(3, parts.size - 1)).joinToString(".") }

        fun systems(index: CodeIndex, registered: Map<String, List<String>>): List<SystemGroup> {
            val members = LinkedHashMap<String, MutableSet<String>>()
            for ((cls, ids) in registered) for (a in ancestors(index, cls)) members.getOrPut(a) { sortedSetOf() } += ids
            return members.filter { it.value.size >= 3 }.map { (cls, ids) ->
                val info = index.get(cls)
                val kind = if (info != null && info.access and Opcodes.ACC_INTERFACE != 0) "interface"
                    else if (info != null && info.access and Opcodes.ACC_ABSTRACT != 0) "abstract class" else "class"
                SystemGroup(cls, kind, ids.toList())
            }.sortedWith(compareByDescending<SystemGroup> { it.members.size }.thenBy { it.cls })
                // type chains with the same members collapse into the most specific one, supertypes go in also
                .let { list ->
                    list.filter { s -> list.none { o -> o !== s && o.members == s.members && s.cls in ancestors(index, o.cls) } }
                        .map { s -> s.copy(also = list.filter { o -> o !== s && o.members == s.members && o.cls in ancestors(index, s.cls) }.map { it.cls }.sorted()) }
                }
                .take(MAX_SYSTEMS)
        }

        private fun ancestors(index: CodeIndex, cls: String): Set<String> {
            val out = LinkedHashSet<String>()
            val queue = ArrayDeque<String>()
            index.get(cls)?.let { c ->
                c.superName?.let(queue::add)
                queue.addAll(c.interfaces)
            }
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                val c = index.get(n) ?: continue
                if (!out.add(n)) continue
                c.superName?.let(queue::add)
                queue.addAll(c.interfaces)
            }
            return out
        }

        fun apis(index: CodeIndex): List<Count> {
            val seen = HashMap<String, Int>()
            for (c in index.classes.values) for (m in c.methods) for (r in m.reads + m.calls) {
                val name = API.firstNotNullOfOrNull { (prefix, label) -> label.takeIf { r.owner.startsWith(prefix) } } ?: continue
                seen.merge(name, 1, Int::plus)
            }
            return seen.map { Count(it.key, it.value) }.sortedWith(compareByDescending<Count> { it.count }.thenBy { it.name })
        }

        private val API = listOf(
            "net.neoforged.neoforge.capabilities.Capabilities\$ItemHandler" to "item handler (NeoForge)",
            "net.neoforged.neoforge.capabilities.Capabilities\$Item" to "item handler (NeoForge)",
            "net.neoforged.neoforge.capabilities.Capabilities\$FluidHandler" to "fluid handler (NeoForge)",
            "net.neoforged.neoforge.capabilities.Capabilities\$Fluid" to "fluid handler (NeoForge)",
            "net.neoforged.neoforge.capabilities.Capabilities\$EnergyStorage" to "energy (NeoForge)",
            "net.neoforged.neoforge.capabilities.Capabilities\$Energy" to "energy (NeoForge)",
            "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent" to "capability registration (NeoForge)",
            "net.neoforged.neoforge.transfer" to "transfer API (NeoForge)",
            "net.fabricmc.fabric.api.transfer.v1.item" to "item storage (Fabric)",
            "net.fabricmc.fabric.api.transfer.v1.fluid" to "fluid storage (Fabric)",
            "net.fabricmc.fabric.api.lookup" to "API lookup (Fabric)",
            "team.reborn.energy" to "energy (Team Reborn)",
        )
    }
}
