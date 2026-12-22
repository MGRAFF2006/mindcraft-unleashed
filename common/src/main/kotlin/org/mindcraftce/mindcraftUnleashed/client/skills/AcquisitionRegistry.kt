package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class RequiredDimension { OVERWORLD, NETHER, END }

sealed class AcquisitionStrategy {
    open val requiredDimension: RequiredDimension? get() = null

    object Craft : AcquisitionStrategy()

    data class Smelt(val input: String) : AcquisitionStrategy()

    data class Mine(
        val blocks: List<String>,
        val preferredY: Int? = null,
        val requiredTier: String? = null,
        override val requiredDimension: RequiredDimension? = null
    ) : AcquisitionStrategy()

    data class Hunt(
        val entities: List<String>,
        val preferShear: Boolean = false,
        override val requiredDimension: RequiredDimension? = null,
        val note: String? = null
    ) : AcquisitionStrategy()

    // harvests mature crops with baritone's farm process and replants, unlike Mine
    data class Farm(
        val blocks: List<String>,
        override val requiredDimension: RequiredDimension? = null
    ) : AcquisitionStrategy()

    data class Fish(val note: String) : AcquisitionStrategy()

    data class Interact(val description: String) : AcquisitionStrategy()

    data class Process(val recipe: ProcessRecipe, val machine: MachineDef) : AcquisitionStrategy()

    data class Scripted(val pack: String, val key: String, val description: String) : AcquisitionStrategy()

    data class Unobtainable(val reason: String) : AcquisitionStrategy()
}

object AcquisitionRegistry {

    // planner leaves even though reversible recipes exist (iron_ingot from nuggets or blocks)
    val SMELT_INPUT: Map<String, String> = mapOf(
        "iron_ingot" to "raw_iron",
        "gold_ingot" to "raw_gold",
        "copper_ingot" to "raw_copper",
        "glass" to "sand",
        "stone" to "cobblestone",
        "smooth_stone" to "stone",
        "brick" to "clay_ball",
        "charcoal" to "oak_log",
        // netherite_scrap stays a smelt leaf so netherite_ingot plans all the way
        "netherite_scrap" to "ancient_debris",
        "cooked_beef" to "beef",
        "cooked_porkchop" to "porkchop",
        "cooked_chicken" to "chicken",
        "cooked_mutton" to "mutton",
        "cooked_rabbit" to "rabbit",
        "cooked_cod" to "cod",
        "cooked_salmon" to "salmon",
        "baked_potato" to "potato",
        "dried_kelp" to "kelp"
    )

    data class OreSource(
        val blocks: List<String>,
        val preferredY: Int? = null,
        val requiredTier: String? = null,
        val dimension: RequiredDimension? = null
    )

    // ore Y levels and min pickaxe tiers (1.18+), wins over reversible block recipes
    val MINE_SOURCES: Map<String, OreSource> = mapOf(
        "raw_iron" to OreSource(listOf("iron_ore", "deepslate_iron_ore"), 16, "stone_pickaxe"),
        "raw_gold" to OreSource(listOf("gold_ore", "deepslate_gold_ore"), -16, "iron_pickaxe"),
        "raw_copper" to OreSource(listOf("copper_ore", "deepslate_copper_ore"), 48, "stone_pickaxe"),
        "coal" to OreSource(listOf("coal_ore", "deepslate_coal_ore"), 96, "wooden_pickaxe"),
        "diamond" to OreSource(listOf("diamond_ore", "deepslate_diamond_ore"), -59, "iron_pickaxe"),
        "emerald" to OreSource(listOf("emerald_ore", "deepslate_emerald_ore"), null, "iron_pickaxe"),
        "lapis_lazuli" to OreSource(listOf("lapis_ore", "deepslate_lapis_ore"), 0, "stone_pickaxe"),
        "redstone" to OreSource(listOf("redstone_ore", "deepslate_redstone_ore"), -59, "iron_pickaxe"),
        "quartz" to OreSource(listOf("nether_quartz_ore"), null, "wooden_pickaxe", RequiredDimension.NETHER),
        "glowstone_dust" to OreSource(listOf("glowstone"), null, null, RequiredDimension.NETHER),
        "ancient_debris" to OreSource(listOf("ancient_debris"), 15, "diamond_pickaxe", RequiredDimension.NETHER),
        "netherrack" to OreSource(listOf("netherrack"), null, "wooden_pickaxe", RequiredDimension.NETHER),
        "soul_sand" to OreSource(listOf("soul_sand"), null, null, RequiredDimension.NETHER),
        // obsidian goes through INTERACT (cast from lava) since natural lava lake obsidian is rarely reachable
        "cobblestone" to OreSource(listOf("stone", "cobblestone"), null, "wooden_pickaxe"),
        "flint" to OreSource(listOf("gravel")),
        "clay_ball" to OreSource(listOf("clay")),
        // plants with item id != block id that can be mined at any stage
        "melon_slice" to OreSource(listOf("melon")),
        "sweet_berries" to OreSource(listOf("sweet_berry_bush")),
        "cocoa_beans" to OreSource(listOf("cocoa")),
        "wheat_seeds" to OreSource(listOf("short_grass", "tall_grass"))
        // plants with same item/block id (sugar_cane, pumpkin, cactus) use the blockExists fallback
    )

    // field crops via baritone's farm process, wheat also blocks the reversible hay_block recipe
    val FARM_SOURCES: Map<String, AcquisitionStrategy.Farm> = mapOf(
        "wheat" to AcquisitionStrategy.Farm(listOf("wheat")),
        "carrot" to AcquisitionStrategy.Farm(listOf("carrots")),
        "potato" to AcquisitionStrategy.Farm(listOf("potatoes")),
        "beetroot" to AcquisitionStrategy.Farm(listOf("beetroots")),
        "nether_wart" to AcquisitionStrategy.Farm(listOf("nether_wart"), RequiredDimension.NETHER)
    )

    // mob drops, wins over reversible recipes like string -> white_wool
    val HUNT_SOURCES: Map<String, AcquisitionStrategy.Hunt> = mapOf(
        "string" to AcquisitionStrategy.Hunt(
            listOf("spider", "cave_spider"), note = "spiders spawn at night / in caves and mineshafts"),
        "spider_eye" to AcquisitionStrategy.Hunt(
            listOf("spider", "cave_spider"), note = "spiders spawn at night / in caves"),
        "bone" to AcquisitionStrategy.Hunt(
            listOf("skeleton"), note = "skeletons spawn at night / in dark caves"),
        "gunpowder" to AcquisitionStrategy.Hunt(
            listOf("creeper"), note = "creepers spawn at night / in dark caves"),
        "rotten_flesh" to AcquisitionStrategy.Hunt(
            listOf("zombie", "husk", "drowned"), note = "zombies spawn at night / in dark caves"),
        "ender_pearl" to AcquisitionStrategy.Hunt(
            listOf("enderman"), note = "endermen spawn at night, more in warped forests / the End"),
        "slime_ball" to AcquisitionStrategy.Hunt(
            listOf("slime"), note = "slimes spawn in swamps at night or in slime chunks below Y=40"),
        "leather" to AcquisitionStrategy.Hunt(listOf("cow", "horse"), note = "plains/meadows"),
        "beef" to AcquisitionStrategy.Hunt(listOf("cow"), note = "plains/meadows"),
        "porkchop" to AcquisitionStrategy.Hunt(listOf("pig"), note = "plains/forests"),
        "mutton" to AcquisitionStrategy.Hunt(listOf("sheep"), note = "plains/meadows"),
        "chicken" to AcquisitionStrategy.Hunt(listOf("chicken"), note = "plains/forests"),
        "rabbit" to AcquisitionStrategy.Hunt(listOf("rabbit"), note = "deserts/flower forests/snowy plains"),
        "feather" to AcquisitionStrategy.Hunt(listOf("chicken"), note = "plains/forests"),
        "white_wool" to AcquisitionStrategy.Hunt(
            listOf("sheep"), preferShear = true, note = "shears a sheep when possible (no kill needed)"),
        "blaze_rod" to AcquisitionStrategy.Hunt(
            listOf("blaze"), requiredDimension = RequiredDimension.NETHER,
            note = "blazes spawn at nether fortresses")
    )

    val FISH_SOURCES: Map<String, AcquisitionStrategy.Fish> = mapOf(
        "cod" to AcquisitionStrategy.Fish("about half of all catches"),
        "salmon" to AcquisitionStrategy.Fish("about one catch in five")
    )

    val INTERACT: Map<String, String> = mapOf(
        "water_bucket" to "fill an empty bucket from a water source (bucket = 3 iron ingots)",
        "lava_bucket" to "fill an empty bucket from a lava source (bucket = 3 iron ingots)",
        "milk_bucket" to "milk a cow with an empty bucket (bucket = 3 iron ingots)",
        "obsidian" to "cast it: build a cast frame next to lava, pour lava then water into it, " +
            "and mine the cooled obsidian (needs a diamond pickaxe, a water bucket and an empty bucket)"
    )

    private val UNOBTAINABLE_HINTS: Map<String, String> = mapOf(
        "egg" to "stand near chickens and collect dropped eggs (collect)",
        "saddle" to "loot dungeon/temple chests or fish for it; it has no recipe",
        "netherite_upgrade_smithing_template" to "loot bastion remnant chests in the nether; " +
            "it has no recipe (once you have one it can be duplicated with 7 diamonds + a netherrack)"
    ) + netheriteGearHints()

    private fun netheriteGearHints(): Map<String, String> = buildMap {
        for (piece in listOf("sword", "pickaxe", "axe", "shovel", "hoe",
                "helmet", "chestplate", "leggings", "boots")) {
            put("netherite_$piece", "upgrade the diamond $piece at a smithing table " +
                "(smithNetherite tool); needs 1 netherite_ingot and a " +
                "netherite_upgrade_smithing_template (bastion loot)")
        }
    }

    private val providers = CopyOnWriteArrayList<AcquisitionProvider>()

    fun register(provider: AcquisitionProvider) {
        providers.add(provider)
    }

    fun unregisterOwner(owner: String) {
        providers.removeIf { it.owner == owner }
        notes.entries.removeIf { it.value.first == owner }
    }

    private val notes = ConcurrentHashMap<String, Pair<String, String>>()

    fun noteUnavailable(owner: String, key: String, reason: String) {
        notes[key] = owner to reason
    }

    fun resolve(item: Identifier, ctx: AcquisitionContext, skip: (AcquisitionStrategy) -> Boolean = { false }): Resolution {
        fun from(p: AcquisitionProvider) = p.strategyFor(item, ctx)?.takeUnless(skip)?.let { Resolution(it, p.owner) }
        for (p in providers) if (p.namespace == item.namespace) from(p)?.let { return it }
        if (item.namespace == Identifier.DEFAULT_NAMESPACE) builtIn(item, ctx)?.let { return Resolution(it, "built-in") }
        for (p in providers) if (p.namespace != item.namespace) from(p)?.let { return it }

        val craft = ctx.recipes.craft(item)
        val storage = craft?.let { storageFormOf(item, it, ctx.recipes) }
        if (craft != null && storage == null) return Resolution(AcquisitionStrategy.Craft, "recipe")
        smeltInput(item, ctx.recipes)?.let { return Resolution(AcquisitionStrategy.Smelt(idString(it)), "furnace recipe") }
        for (r in ctx.recipes.processes(item)) {
            val machine = ctx.machine(r.machine) ?: continue
            return Resolution(AcquisitionStrategy.Process(r, machine), r.source)
        }
        if (craft != null) return Resolution(AcquisitionStrategy.Craft, "recipe: only unpacks ${idString(storage!!)}" +
            ctx.recipes.unhandled(item).takeIf { it.isNotEmpty() }?.let { "; otherwise ${unhandledText(it)}" }.orEmpty())
        if (ctx.blockExists(item)) return Resolution(AcquisitionStrategy.Mine(listOf(idString(item))), "block")
        val name = idString(item)
        val hint = if (item.namespace == Identifier.DEFAULT_NAMESPACE) UNOBTAINABLE_HINTS[item.path] else null
        val note = (listOf(item.toString()) + ctx.recipes.tagsOf(item).map { "#$it" }).firstNotNullOfOrNull { notes[it]?.second }
        val unhandled = ctx.recipes.unhandled(item)
        return Resolution(AcquisitionStrategy.Unobtainable(
            "$name has no crafting recipe, smelt source, machine recipe, or block form: " +
                (hint ?: if (unhandled.isNotEmpty()) unhandledText(unhandled) else "it likely comes from trading, fishing, or chest loot") +
                (note?.let { " ($it)" } ?: "")
        ), "none")
    }

    fun unhandledText(types: List<String>): String =
        "it is made by ${types.joinToString(" / ")} recipes that no machine file or recipe parser turns into a usable machine recipe " +
            "(if a block's menu runs them, a machine file in mindcraft/mods/${types.first().substringBefore(':')}/machines/ " +
            "with \"recipeTypes\": [\"${types.first()}\"] would)"

    fun strategyFor(item: Identifier, ctx: AcquisitionContext): AcquisitionStrategy = resolve(item, ctx).strategy

    fun isPlannerLeaf(item: Identifier, ctx: AcquisitionContext): Boolean = strategyFor(item, ctx) !is AcquisitionStrategy.Craft

    fun strategyFor(
        item: Identifier,
        hasRecipe: (Identifier) -> Boolean,
        blockExists: (Identifier) -> Boolean
    ): AcquisitionStrategy = strategyFor(item, AcquisitionContext(RecipeView.of(hasRecipe), blockExists))

    fun isPlannerLeaf(item: Identifier): Boolean = item.namespace == Identifier.DEFAULT_NAMESPACE && builtIn(item) != null

    private fun builtIn(item: Identifier, ctx: AcquisitionContext? = null): AcquisitionStrategy? {
        val name = item.path
        if (name == "charcoal" && ctx != null) {
            charcoalInput(item, ctx)?.let { return AcquisitionStrategy.Smelt(idString(it)) }
        }
        INTERACT[name]?.let { return AcquisitionStrategy.Interact(it) }
        SMELT_INPUT[name]?.let { return AcquisitionStrategy.Smelt(it) }
        MINE_SOURCES[name]?.let { return AcquisitionStrategy.Mine(it.blocks, it.preferredY, it.requiredTier, it.dimension) }
        FARM_SOURCES[name]?.let { return it }
        HUNT_SOURCES[name]?.let { return it }
        FISH_SOURCES[name]?.let { return it }
        return null
    }

    // Charcoal accepts a wide log tag, unlike the small input sets allowed by smeltInput.
    private fun charcoalInput(item: Identifier, ctx: AcquisitionContext): Identifier? {
        val inventory = ctx.inventory()
        val inputs = ctx.recipes.cooking(item).filter { it.type == "minecraft:smelting" }.flatMap { it.input }
        val candidates = inputs.ifEmpty { inventory.keys.filter { it.namespace == Identifier.DEFAULT_NAMESPACE } }
            .filter { it.path.endsWith("_log") || it.path.endsWith("_wood") }
        val held = candidates.filter { (inventory[it] ?: 0) > 0 }
        val fallback = Identifier.parse(SMELT_INPUT.getValue(item.path))
        return held.maxByOrNull { inventory.getValue(it) }
            ?: fallback.takeIf { it in candidates }
            ?: candidates.firstOrNull()
    }

    // reversible storage crafts (block/nugget <-> ingot) so furnace/machine sources win
    private fun storageFormOf(item: Identifier, recipe: CraftPlanner.Recipe, recipes: RecipeView): Identifier? {
        val only = recipe.ingredients.singleOrNull()?.accepted?.singleOrNull() ?: return null
        val back = recipes.craft(only) ?: return null
        return only.takeIf { back.ingredients.singleOrNull()?.accepted == setOf(item) }
    }

    // prefer smelting over blasting/smoking, skip wide multi-input recipes like tool recycling
    private fun smeltInput(item: Identifier, recipes: RecipeView): Identifier? = recipes.cooking(item)
        .filter { it.input.size <= MAX_SMELT_ALTERNATIVES && item !in it.input }
        .sortedWith(compareBy({ COOKING_PREFERENCE.indexOf(it.type).let { i -> if (i < 0) 99 else i } }, { it.input.size }))
        .firstOrNull()?.input?.first()

    private const val MAX_SMELT_ALTERNATIVES = 3
    private val COOKING_PREFERENCE = listOf("minecraft:smelting", "minecraft:blasting", "minecraft:smoking")
}

data class Resolution(val strategy: AcquisitionStrategy, val source: String)

interface RecipeView {
    fun craft(id: Identifier): CraftPlanner.Recipe?
    fun cooking(id: Identifier): List<CookRecipe> = emptyList()
    fun processes(id: Identifier): List<ProcessRecipe> = emptyList()
    fun tagsOf(id: Identifier): Set<Identifier> = emptySet()
    fun unhandled(id: Identifier): List<String> = emptyList()

    companion object {
        private val ANY = CraftPlanner.Recipe(1, emptyList())

        fun of(hasRecipe: (Identifier) -> Boolean) = object : RecipeView {
            override fun craft(id: Identifier) = if (hasRecipe(id)) ANY else null
        }

        fun of(crafting: Map<Identifier, CraftPlanner.Recipe>, data: RecipeData) = object : RecipeView {
            override fun craft(id: Identifier) = crafting[id]
            override fun cooking(id: Identifier) = data.cooking[id].orEmpty()
            override fun processes(id: Identifier) = data.processes[id].orEmpty()
            override fun tagsOf(id: Identifier) = data.tagsOf(id)
            override fun unhandled(id: Identifier) = data.unhandled[id].orEmpty()
        }
    }
}

class AcquisitionContext(
    val recipes: RecipeView,
    val blockExists: (Identifier) -> Boolean,
    val machine: (String) -> MachineDef? = Machines::get,
    val inventory: () -> Map<Identifier, Int> = { emptyMap() },
)

interface AcquisitionProvider {
    val owner: String
    // providers for the item's namespace rank before built-ins, null ranks after
    val namespace: String?
    fun strategyFor(item: Identifier, ctx: AcquisitionContext): AcquisitionStrategy?
}

class KeyedProvider(
    override val owner: String,
    override val namespace: String?,
    private val items: Map<Identifier, (AcquisitionContext) -> AcquisitionStrategy?>,
    private val tags: Map<Identifier, (AcquisitionContext) -> AcquisitionStrategy?> = emptyMap(),
) : AcquisitionProvider {
    override fun strategyFor(item: Identifier, ctx: AcquisitionContext): AcquisitionStrategy? {
        items[item]?.invoke(ctx)?.let { return it }
        if (tags.isEmpty()) return null
        for (tag in ctx.recipes.tagsOf(item)) tags[tag]?.invoke(ctx)?.let { return it }
        return null
    }
}

class MachineRecipeProvider(
    override val owner: String,
    override val namespace: String?,
    private val machineIds: Set<String>,
) : AcquisitionProvider {
    override fun strategyFor(item: Identifier, ctx: AcquisitionContext): AcquisitionStrategy? {
        val r = ctx.recipes.processes(item).firstOrNull { it.machine in machineIds && it.explicit } ?: return null
        return ctx.machine(r.machine)?.let { AcquisitionStrategy.Process(r, it) }
    }
}
