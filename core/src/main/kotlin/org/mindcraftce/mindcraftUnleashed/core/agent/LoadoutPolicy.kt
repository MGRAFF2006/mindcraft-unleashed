package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import kotlin.math.ceil

enum class ItemRole {
    ESSENTIAL_GEAR,
    TRAVEL_SUPPLY,
    CONTAINER_PACK,
    VALUABLE,
    STATION,
    BULK_MATERIAL,
    CLUTTER
}

data class InventoryItemSummary(
    val itemId: String,
    val count: Int,
    val durability: Int? = null,
    val maxDurability: Int? = null,
    val isFood: Boolean = false
) {
    val normalizedId: String get() = WorldMemory.normalizeItemId(itemId)
    val durabilityRatio: Double?
        get() = if (durability != null && maxDurability != null && maxDurability > 0) {
            durability.toDouble() / maxDurability.toDouble()
        } else null
}

enum class StashMode(val wire: String) {
    EXCESS("excess"),
    VALUABLES("valuables"),
    ALL_EXCEPT_GEAR("all_except_gear");

    companion object {
        fun parse(raw: String?): StashMode? {
            val clean = raw?.trim()?.lowercase()?.replace('-', '_') ?: return null
            return when (clean) {
                "excess", "default", "loot", "tidy" -> EXCESS
                "valuables", "ores", "treasure" -> VALUABLES
                "all", "all_except_gear", "dump", "unload" -> ALL_EXCEPT_GEAR
                else -> entries.firstOrNull { it.wire == clean || it.name.equals(clean, ignoreCase = true) }
            }
        }
    }
}

data class StashTransfer(val itemId: String, val count: Int, val reason: String)

data class TripKitStatus(
    val foodCount: Int,
    val torchCount: Int,
    val scaffoldBlocks: Int,
    val hasBed: Boolean,
    val hasWaterBucket: Boolean,
    val hasPortableStorage: Boolean,
    val lowDurabilityGear: List<String>,
    val missingForTrip: List<String>
)

data class RelocationEstimate(
    val totalStacks: Int,
    val estimatedTrips: Int,
    val shulkerBoxesNeeded: Int
)

object LoadoutPolicy {
    private val SCAFFOLD_BLOCKS = setOf(
        "cobblestone", "cobbled_deepslate", "dirt", "netherrack", "stone", "andesite", "diorite", "granite", "tuff"
    )

    private val CLUTTER_ITEMS = setOf(
        "rotten_flesh", "spider_eye", "poisonous_potato", "wheat_seeds", "beetroot_seeds", "melon_seeds",
        "pumpkin_seeds", "poppy", "dandelion", "cornflower", "azure_bluet", "oxeye_daisy", "lilac", "peony",
        "rose_bush", "sunflower", "pink_petals", "dead_bush", "fern", "short_grass", "tall_grass", "seagrass",
        "kelp", "snowball", "egg", "feather", "ink_sac", "bamboo", "stick", "flint", "gravel", "dirt",
        "coarse_dirt", "netherrack", "cobblestone", "cobbled_deepslate", "andesite", "diorite", "granite", "tuff"
    )

    private val PURE_JUNK = setOf(
        "rotten_flesh", "poisonous_potato", "spider_eye", "dead_bush", "poppy", "dandelion",
        "cornflower", "azure_bluet", "oxeye_daisy", "pink_petals", "short_grass", "tall_grass", "fern",
        "wheat_seeds", "beetroot_seeds"
    )

    private val VALUABLE_EXACT = setOf(
        "diamond", "emerald", "netherite_ingot", "netherite_scrap", "ancient_debris",
        "iron_ingot", "gold_ingot", "copper_ingot", "raw_iron", "raw_gold", "raw_copper",
        "iron_block", "gold_block", "diamond_block", "emerald_block", "netherite_block", "coal_block",
        "redstone", "lapis_lazuli", "quartz", "amethyst_shard", "glowstone_dust",
        "coal", "charcoal", "obsidian", "crying_obsidian", "blaze_rod", "blaze_powder",
        "ender_pearl", "ender_eye", "ghast_tear", "nether_star", "heavy_core", "breeze_rod",
        "dragon_egg", "heart_of_the_sea", "nautilus_shell", "echo_shard", "enchanted_book",
        "experience_bottle", "golden_apple", "enchanted_golden_apple", "name_tag", "saddle",
        "slime_ball", "gunpowder", "phantom_membrane", "prismarine_shard", "prismarine_crystals"
    )

    private val STATIONS = setOf(
        "crafting_table", "furnace", "blast_furnace", "smoker", "chest", "trapped_chest", "barrel",
        "anvil", "chipped_anvil", "damaged_anvil", "enchanting_table", "brewing_stand",
        "smithing_table", "stonecutter", "grindstone", "loom", "cartography_table", "fletching_table",
        "respawn_anchor", "lodestone", "beacon", "hopper", "composter"
    )

    private val GEAR_EXACT = setOf(
        "shield", "totem_of_undying", "elytra", "bow", "crossbow", "trident", "mace",
        "flint_and_steel", "water_bucket", "bucket", "shears", "fishing_rod", "compass", "recovery_compass", "clock"
    )

    private val TRAVEL_EXACT = setOf(
        "torch", "soul_torch", "arrow", "spectral_arrow", "tipped_arrow", "firework_rocket", "boat", "oak_boat",
        "spruce_boat", "birch_boat", "jungle_boat", "acacia_boat", "dark_oak_boat", "mangrove_boat", "cherry_boat",
        "bamboo_raft", "lead"
    )

    private val BULK_SUFFIXES = listOf(
        "_log", "_wood", "_planks", "_wool", "_stone", "_bricks", "_terracotta", "_concrete",
        "_glass", "_sand", "_leaves", "_sapling", "_stairs", "_slab", "_fence", "_wall"
    )

    private val GEAR_SUFFIXES = listOf(
        "_sword", "_pickaxe", "_axe", "_shovel", "_hoe", "_helmet", "_chestplate", "_leggings", "_boots", "_spear"
    )

    private val UNSTACKABLE_SUFFIXES = GEAR_SUFFIXES + listOf("_bed", "_boat", "_minecart", "_shulker_box")

    fun classify(itemId: String, isFood: Boolean = false): ItemRole {
        val id = WorldMemory.normalizeItemId(itemId)
        val path = id.substringAfter(':')
        return when {
            path == "ender_chest" || path == "bundle" || path.endsWith("shulker_box") -> ItemRole.CONTAINER_PACK
            path in GEAR_EXACT || GEAR_SUFFIXES.any(path::endsWith) -> ItemRole.ESSENTIAL_GEAR
            isFood || path in TRAVEL_EXACT || path.endsWith("_bed") -> ItemRole.TRAVEL_SUPPLY
            path in VALUABLE_EXACT || path.endsWith("_ore") || path.endsWith("_smithing_template") || path.startsWith("music_disc_") -> ItemRole.VALUABLE
            path in STATIONS -> ItemRole.STATION
            path in PURE_JUNK -> ItemRole.CLUTTER
            BULK_SUFFIXES.any(path::endsWith) || path in SCAFFOLD_BLOCKS -> ItemRole.BULK_MATERIAL
            path in CLUTTER_ITEMS -> ItemRole.CLUTTER
            else -> ItemRole.BULK_MATERIAL
        }
    }

    fun computeStashPlan(
        items: List<InventoryItemSummary>,
        mode: StashMode = StashMode.EXCESS,
        keepFoodCount: Int = 20,
        keepTorches: Int = 32,
        keepScaffoldBlocks: Int = 64
    ): List<StashTransfer> {
        val totals = LinkedHashMap<String, Int>()
        val foodFlags = HashMap<String, Boolean>()
        for (item in items) {
            if (item.count <= 0) continue
            val id = item.normalizedId
            totals.merge(id, item.count, Int::plus)
            if (item.isFood) foodFlags[id] = true
        }

        val transfers = mutableListOf<StashTransfer>()
        var foodKept = 0
        var scaffoldKept = 0

        val ordered = totals.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { foodFlags[it.key] == true && it.key !in PURE_JUNK }
                .thenByDescending { it.value }
        )

        for ((id, count) in ordered) {
            val isFood = foodFlags[id] == true
            val role = classify(id, isFood)
            val path = id.substringAfter(':')

            if (role == ItemRole.ESSENTIAL_GEAR || role == ItemRole.CONTAINER_PACK) continue

            when (mode) {
                StashMode.VALUABLES -> {
                    if (role == ItemRole.VALUABLE) {
                        transfers += StashTransfer(id, count, "valuable")
                    }
                }
                StashMode.EXCESS -> {
                    when {
                        isFood && path !in PURE_JUNK -> {
                            val keepNow = (keepFoodCount - foodKept).coerceAtLeast(0).coerceAtMost(count)
                            foodKept += keepNow
                            val excess = count - keepNow
                            if (excess > 0) transfers += StashTransfer(id, excess, "excess food")
                        }
                        path == "torch" || path == "soul_torch" -> {
                            val excess = count - keepTorches
                            if (excess > 0) transfers += StashTransfer(id, excess, "excess torches")
                        }
                        path in SCAFFOLD_BLOCKS -> {
                            val keepNow = (keepScaffoldBlocks - scaffoldKept).coerceAtLeast(0).coerceAtMost(count)
                            scaffoldKept += keepNow
                            val excess = count - keepNow
                            if (excess > 0) transfers += StashTransfer(id, excess, "excess blocks")
                        }
                        role == ItemRole.TRAVEL_SUPPLY -> Unit
                        role == ItemRole.VALUABLE -> transfers += StashTransfer(id, count, "valuable")
                        role == ItemRole.STATION -> transfers += StashTransfer(id, count, "station")
                        role == ItemRole.BULK_MATERIAL -> transfers += StashTransfer(id, count, "bulk material")
                        role == ItemRole.CLUTTER -> transfers += StashTransfer(id, count, "clutter")
                    }
                }
                StashMode.ALL_EXCEPT_GEAR -> {
                    when {
                        isFood && path !in PURE_JUNK -> {
                            val keepNow = (12 - foodKept).coerceAtLeast(0).coerceAtMost(count)
                            foodKept += keepNow
                            val excess = count - keepNow
                            if (excess > 0) transfers += StashTransfer(id, excess, "unload")
                        }
                        else -> transfers += StashTransfer(id, count, "unload")
                    }
                }
            }
        }
        return transfers
    }

    fun computeDropJunkPlan(
        items: List<InventoryItemSummary>,
        freeSlotsNow: Int,
        targetFreeSlots: Int = 6
    ): List<StashTransfer> {
        val slotsNeeded = (targetFreeSlots - freeSlotsNow).coerceAtLeast(0)
        if (slotsNeeded == 0) return emptyList()

        val totals = LinkedHashMap<String, Int>()
        for (item in items) {
            if (item.count <= 0) continue
            totals.merge(item.normalizedId, item.count, Int::plus)
        }

        val drops = mutableListOf<StashTransfer>()
        var freed = 0

        for ((id, count) in totals) {
            if (freed >= slotsNeeded) break
            val path = id.substringAfter(':')
            if (path in PURE_JUNK) {
                drops += StashTransfer(id, count, "junk")
                freed += ceil(count / 64.0).toInt().coerceAtLeast(1)
            }
        }
        if (freed >= slotsNeeded) return drops

        var keptScaffold = 0
        for ((id, count) in totals.entries.sortedByDescending { it.value }) {
            if (freed >= slotsNeeded) break
            val path = id.substringAfter(':')
            if (path in SCAFFOLD_BLOCKS) {
                val keep = (64 - keptScaffold).coerceAtLeast(0).coerceAtMost(count)
                keptScaffold += keep
                val extra = count - keep
                if (extra >= 16) {
                    drops += StashTransfer(id, extra, "excess terrain block")
                    freed += ceil(extra / 64.0).toInt().coerceAtLeast(1)
                }
            }
        }
        return drops
    }

    fun evaluateTripKit(
        items: List<InventoryItemSummary>,
        usedSlots: Int,
        totalSlots: Int,
        playstyle: Playstyle,
        isSafeMode: Boolean
    ): TripKitStatus {
        var food = 0
        var torches = 0
        var scaffold = 0
        var hasBed = false
        var hasWater = false
        var hasPortable = false
        val lowGear = mutableListOf<String>()

        for (item in items) {
            val id = item.normalizedId
            val path = id.substringAfter(':')
            if (item.isFood && path !in PURE_JUNK) food += item.count
            if (path == "torch" || path == "soul_torch") torches += item.count
            if (path in SCAFFOLD_BLOCKS) scaffold += item.count
            if (path.endsWith("_bed")) hasBed = true
            if (path == "water_bucket") hasWater = true
            if (path == "ender_chest" || path == "bundle" || path.endsWith("shulker_box")) hasPortable = true

            val ratio = item.durabilityRatio
            val dur = item.durability
            if (ratio != null && dur != null && (ratio <= 0.15 || dur <= 20) && classify(id, item.isFood) == ItemRole.ESSENTIAL_GEAR) {
                lowGear += "$path ($dur/${item.maxDurability})"
            }
        }

        val missing = mutableListOf<String>()
        if (!isSafeMode) {
            val foodTarget = if (playstyle == Playstyle.EXPEDITION) 12 else 6
            if (food < foodTarget) missing += "food ($food/$foodTarget)"
            if (playstyle != Playstyle.AGGRESSIVE && torches < 8) missing += "torches ($torches)"
            if (scaffold < 16) missing += "scaffold blocks ($scaffold)"
        }
        val freeSlots = (totalSlots - usedSlots).coerceAtLeast(0)
        if (playstyle == Playstyle.EXPEDITION && freeSlots < 8) {
            missing += "bag space (only $freeSlots free slots)"
        }

        return TripKitStatus(
            foodCount = food,
            torchCount = torches,
            scaffoldBlocks = scaffold,
            hasBed = hasBed,
            hasWaterBucket = hasWater,
            hasPortableStorage = hasPortable,
            lowDurabilityGear = lowGear.distinct().take(4),
            missingForTrip = missing
        )
    }

    fun estimateRelocationTrips(storedCounts: Map<String, Int>, freeSlots: Int): RelocationEstimate {
        if (storedCounts.isEmpty()) return RelocationEstimate(0, 0, 0)
        var stacks = 0
        for ((rawId, count) in storedCounts) {
            if (count <= 0) continue
            val path = WorldMemory.normalizeItemId(rawId).substringAfter(':')
            val maxStack = if (path in GEAR_EXACT || UNSTACKABLE_SUFFIXES.any(path::endsWith)) 1 else 64
            stacks += ceil(count.toDouble() / maxStack).toInt().coerceAtLeast(1)
        }
        val usableSlots = freeSlots.coerceAtLeast(1)
        val trips = ceil(stacks.toDouble() / usableSlots).toInt().coerceAtLeast(1)
        val shulkers = ceil(stacks.toDouble() / 27.0).toInt().coerceAtLeast(1)
        return RelocationEstimate(stacks, trips, shulkers)
    }
}
