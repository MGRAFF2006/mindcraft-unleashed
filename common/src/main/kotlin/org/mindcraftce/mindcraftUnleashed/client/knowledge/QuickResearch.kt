package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.mindcraftce.mindcraftUnleashed.core.fixed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeData
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

object QuickResearch {
    private val logger = LoggerFactory.getLogger("MindcraftKnowledge")
    private val DESCRIPTIVE = listOf("tooltip", "desc", "info", "lore", "hint", "usage", "guide")

    fun contentMods(): List<String> {
        val ns = (BuiltInRegistries.ITEM.keySet().map { it.namespace } + BuiltInRegistries.BLOCK.keySet().map { it.namespace }).toSet()
        return Platform.INSTANCE.loadedMods().map { it.id }.filter { it != "minecraft" && it in ns }.sorted()
    }

    fun version(mod: String): String? = Platform.INSTANCE.loadedMods().firstOrNull { it.id == mod }?.version

    suspend fun run(mod: String): Int {
        val version = version(mod) ?: return 0
        val started = System.currentTimeMillis()
        val langs = langFiles(mod)
        val en = langs["en_us"].orEmpty()
        val data = RecipeIndex.data()
        val uses = usesIndex(data)
        val items = BuiltInRegistries.ITEM.keySet().filter { it.namespace == mod }.sortedBy { it.path }
        val itemSet = items.toSet()
        val blocksOnly = BuiltInRegistries.BLOCK.keySet().filter { it.namespace == mod && it !in itemSet }.sortedBy { it.path }
        // tooltips in small main-thread batches so big mods don't stall frames
        val tooltips = items.chunked(64).flatMap { chunk -> runCatching { onMainThread { chunk.map { it to tooltip(it) } } }.getOrDefault(emptyList()) }.toMap()
        val old = SkillStore.cards(mod, version).associateBy { it.id }
        val cards = items.map { card(mod, it, en, langs, data, uses, tooltips[it].orEmpty(), isBlockOnly = false) } +
            blocksOnly.map { card(mod, it, en, langs, data, uses, emptyList(), isBlockOnly = true) }
        val merged = cards.map { c -> old[c.id]?.let { o -> SkillStore.merge(o.copy(facts = o.facts.filterKeys { it.startsWith("observed.") }), c) } ?: c }
        SkillStore.save(mod, version, merged, "quick")
        logger.info("Quick research of {} {}: {} cards in {} ms", mod, version, merged.size, System.currentTimeMillis() - started)
        return merged.size
    }

    fun actions(cls: Class<*>): List<String> {
        val names = generateSequence(cls) { it.superclass }.takeWhile { it != Item::class.java && it != Any::class.java }
            .flatMap { c -> c.declaredMethods.map { it.name } }.toSet()
        return ACTIONS.filter { (m, _) -> m in names }.map { it.second }.distinct()
    }

    fun blockActions(cls: Class<*>): List<String> {
        val names = generateSequence(cls) { it.superclass }
            .takeWhile { it != Block::class.java && it != Any::class.java && !it.name.startsWith("net.minecraft.") }
            .flatMap { c -> c.declaredMethods.map { it.name } }.toSet()
        return BLOCK_ACTIONS.filter { (m, _) -> m in names }.map { it.second }.distinct()
    }

    private val BLOCK_ACTIONS = listOf(
        "useWithoutItem" to "right-click", "useItemOn" to "right-click with an item", "attack" to "left-click",
        "stepOn" to "walked on", "entityInside" to "entities inside", "neighborChanged" to "reacts to neighbours (redstone)",
        "getTicker" to "ticks (block entity)", "tick" to "scheduled ticks", "onProjectileHit" to "hit by a projectile",
        "getSignal" to "gives a redstone signal", "getAnalogOutputSignal" to "comparator output",
    )

    private val ACTIONS = listOf(
        "use" to "right-click in the air", "useOn" to "right-click on a block", "interactLivingEntity" to "right-click on a mob",
        "releaseUsing" to "hold and release", "onUseTick" to "hold", "finishUsingItem" to "hold until done",
        "inventoryTick" to "works while carried", "overrideStackedOnOther" to "click onto another item in an inventory",
        "overrideOtherStackedOnMe" to "click another item onto it in an inventory", "hurtEnemy" to "hit a mob with it",
        "mineBlock" to "break blocks with it",
    )

    private fun card(mod: String, id: Identifier, en: Map<String, String>, langs: Map<String, Map<String, String>>, data: RecipeData,
                     uses: Map<Identifier, List<Identifier>>, tooltip: List<String>, isBlockOnly: Boolean): Card {
        val item: Item? = if (isBlockOnly) null else BuiltInRegistries.ITEM.getOptional(id).orElse(null)
        val block = BuiltInRegistries.BLOCK.getOptional(id).orElse(null) ?: (item as? BlockItem)?.block
        val keys = listOf("item.${id.namespace}.${id.path}", "block.${id.namespace}.${id.path}")
        val name = keys.firstNotNullOfOrNull { en[it] } ?: item?.let(ItemNames::displayName)?.takeIf { it.isNotBlank() }
            ?: id.path.replace('_', ' ').replaceFirstChar { it.uppercase() }
        val aliases = langs.values.flatMap { l -> keys.mapNotNull { l[it] } }.filter { it.isNotBlank() && it != name }.distinct().take(24)
        val description = describe(id, en, keys) + tooltip.filter { t -> t.isNotBlank() && t != name }.take(4)
        val facts = LinkedHashMap<String, String>()
        facts["id"] = id.toString()
        if (item != null) runCatching {
            val stack = ItemStack(item)
            facts["stack"] = stack.maxStackSize.toString()
            if (stack.maxDamage > 0) facts["durability"] = stack.maxDamage.toString()
            stack.get(DataComponents.FOOD)?.let { facts["food"] = "${it.nutrition()} hunger" }
            if (item !is BlockItem) {
                facts["class"] = item.javaClass.name
                actions(item.javaClass).takeIf { it.isNotEmpty() }?.let { facts["actions"] = it.joinToString() }
                stack.get(DataComponents.EQUIPPABLE)?.let { facts["equips"] = it.slot().name.lowercase() }
                if (stack.get(DataComponents.TOOL) != null) facts["tool"] = "yes (mines faster)"
                stack.get(DataComponents.CONSUMABLE)?.let { facts["consumable"] = "yes (${it.consumeSeconds().toDouble().fixed(1)} s)" }
            }
        }
        if (block != null) {
            facts["placeable"] = "yes"
            if (block is EntityBlock) facts["blockEntity"] = "yes (stores state; may have a screen)"
            blockActions(block.javaClass).takeIf { it.isNotEmpty() }?.let { facts["blockActions"] = it.joinToString() }
        }
        val tags = data.tagsOf(id).map { it.toString() }.sorted()
        if (tags.isNotEmpty()) facts["tags"] = tags.take(8).joinToString()
        val made = madeBy(id, data)
        if (made.isNotEmpty()) facts["madeBy"] = made.joinToString("; ")
        val usedIn = uses[id].orEmpty()
        if (usedIn.isNotEmpty()) facts["usedIn"] = "${usedIn.size} recipe(s): " + usedIn.take(6).joinToString { ItemNames.displayName(it)?.takeIf { n -> n.isNotBlank() } ?: it.toString() }
        val kind = if (block != null) "block" else "item"
        val category = tags.firstOrNull { it.startsWith("c:") }?.substringAfter(':')?.substringBefore('/')
        val summary = buildString {
            append("$name ($id), a $kind from $mod.")
            description.firstOrNull()?.let { append(" ").append(it.trimEnd('.')).append('.') }
            if (made.isNotEmpty()) append(" Made by ${made.first()}.") else if (block != null) append(" No recipe makes it: found in the world or as loot.")
            if (usedIn.isNotEmpty()) append(" Used in ${usedIn.size} recipe(s).")
        }
        return Card(id.toString(), mod, name, aliases, kind, category, facts, description.distinct(), summary,
            related = usedIn.take(6).map { it.toString() }, sources = listOf("registry", "lang") + (if (tooltip.isNotEmpty()) listOf("tooltip") else emptyList()) + "recipes")
    }

    private fun describe(id: Identifier, en: Map<String, String>, nameKeys: List<String>): List<String> =
        en.entries.filter { (k, _) ->
            k !in nameKeys && (k.endsWith(".${id.path}") || ".${id.path}." in k) && DESCRIPTIVE.any { it in k.lowercase() } ||
                nameKeys.any { nk -> k.startsWith("$nk.") }
        }.map { it.value.replace(Regex("§."), "").trim() }.filter { it.length > 3 }.take(4)

    private fun madeBy(id: Identifier, data: RecipeData): List<String> = buildList {
        data.crafting[id]?.let { r -> add("crafting (" + r.ingredients.joinToString(" + ") { "${it.perCraft}x ${it.accepted.firstOrNull() ?: "?"}" } + ")") }
        data.cooking[id].orEmpty().forEach { add("${it.type.substringAfter(':')} of ${it.input.firstOrNull() ?: "?"}") }
        data.processes[id].orEmpty().forEach { p -> add("machine ${p.machine} (" + p.inputs.joinToString(" + ") { "${it.count}x ${it.accepted.firstOrNull() ?: "?"}" } + ")") }
        data.unhandled[id].orEmpty().forEach { add("$it recipes (no machine file runs them yet)") }
    }

    private fun usesIndex(data: RecipeData): Map<Identifier, List<Identifier>> {
        val out = HashMap<Identifier, MutableSet<Identifier>>()
        data.crafting.forEach { (output, r) -> r.ingredients.flatMap { it.accepted }.forEach { out.getOrPut(it) { LinkedHashSet() } += output } }
        data.cooking.values.flatten().forEach { c -> c.input.forEach { out.getOrPut(it) { LinkedHashSet() } += c.output } }
        data.processes.values.flatten().forEach { p -> p.inputs.flatMap { it.accepted }.forEach { out.getOrPut(it) { LinkedHashSet() } += p.output } }
        return out.mapValues { it.value.toList() }
    }

    private fun tooltip(id: Identifier): List<String> {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return emptyList()
        val item = BuiltInRegistries.ITEM.getOptional(id).orElse(null) ?: return emptyList()
        return runCatching {
            ItemStack(item).getTooltipLines(Item.TooltipContext.of(level), mc.player, TooltipFlag.NORMAL).drop(1).map { it.string.trim() }
        }.getOrDefault(emptyList())
    }

    fun langFiles(mod: String): Map<String, Map<String, String>> {
        val roots = ModCode.source(mod)?.second ?: return emptyMap()
        val out = LinkedHashMap<String, MutableMap<String, String>>()
        for (root in roots) {
            val dir = root.resolve("assets/$mod/lang")
            if (!dir.isDirectory()) continue
            Files.list(dir).use { s ->
                s.filter { it.name.endsWith(".json") }.forEach { f ->
                    val obj = runCatching { LenientJson.parseToJsonElement(f.readText()) as? JsonObject }.getOrNull() ?: return@forEach
                    val map = out.getOrPut(f.nameWithoutExtension.lowercase()) { LinkedHashMap() }
                    obj.forEach { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { map.putIfAbsent(k, it) } }
                }
            }
        }
        return out
    }
}
