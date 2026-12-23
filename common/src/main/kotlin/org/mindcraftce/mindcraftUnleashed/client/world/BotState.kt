package org.mindcraftce.mindcraftUnleashed.client.world

import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.level.GameType
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.EquipGearMode
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.agent.EnchantedGear
import org.mindcraftce.mindcraftUnleashed.core.agent.InventoryItemSummary
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import kotlin.math.ceil

class BotState(private val client: Minecraft, private val worldReader: WorldReader) {

    fun getCompactStatsText(): String {
        val player = client.player ?: return "Not connected"
        val pos = player.blockPosition()
        val dim = client.level?.dimension()?.identifier()?.path ?: "unknown"
        val biome = worldReader.getBiome()
        val time = worldReader.getTimeOfDay()
        val timeName = worldReader.getTimeOfDayName()
        val weather = worldReader.getWeather()
        val gamemode = client.gameMode?.playerMode?.name?.lowercase() ?: "unknown"
        val difficulty = client.level?.difficulty?.name?.lowercase() ?: "unknown"
        return "HP ${player.health.toInt()}/${player.maxHealth.toInt()} | " +
            "Food ${player.foodData.foodLevel}/20 | " +
            "Pos (${pos.x}, ${pos.y}, ${pos.z}) $dim/$biome | " +
            "Time $timeName ($time) | $weather | $gamemode/$difficulty"
    }

    fun getStatsText(): String {
        val player = client.player ?: return "Not connected"
        val pos = player.blockPosition()
        val dim = client.level?.dimension()?.identifier()?.path ?: "unknown"
        val biome = worldReader.getBiome()
        val time = worldReader.getTimeOfDay()
        val timeName = worldReader.getTimeOfDayName()
        val weather = worldReader.getWeather()
        val gamemode = client.gameMode?.playerMode?.name?.lowercase() ?: "unknown"
        val difficulty = client.level?.difficulty?.name?.lowercase() ?: "unknown"

        return buildString {
            appendLine("Health: ${player.health.toInt()}/${player.maxHealth.toInt()} | Food: ${player.foodData.foodLevel}/20 | Saturation: ${player.foodData.saturationLevel}")
            appendLine("Position: (${pos.x}, ${pos.y}, ${pos.z}) | Dimension: $dim")
            appendLine("Biome: $biome | Time: $timeName ($time) | Weather: $weather")
            append("XP Level: ${player.experienceLevel} | Gamemode: $gamemode | Difficulty: $difficulty")
        }
    }

    data class InvItem(
        val slot: Int,
        val id: String,
        val name: String,
        val count: Int,
        val durability: Int?,
        val maxDurability: Int?
    )

    private fun stacks() = client.player?.inventory?.let { inv ->
        (0 until inv.containerSize).map { it to inv.getItem(it) }.filter { !it.second.isEmpty }
    }.orEmpty()

    fun getInventoryItems(): List<InvItem> = stacks().map { (slot, stack) ->
        InvItem(
            slot = slot,
            id = BuiltInRegistries.ITEM.getKey(stack.item).toString(),
            name = stack.hoverName.string,
            count = stack.count,
            durability = if (stack.isDamageableItem) stack.maxDamage - stack.damageValue else null,
            maxDurability = if (stack.isDamageableItem) stack.maxDamage else null
        )
    }

    fun getInventorySenseSummary(): Triple<Int, Int, List<InventoryItemSummary>> {
        val inv = client.player?.inventory ?: return Triple(0, 36, emptyList())
        val mainSlots = minOf(36, inv.containerSize)
        var used = 0
        val summaries = ArrayList<InventoryItemSummary>(mainSlots)
        for (slot in 0 until mainSlots) {
            val stack = inv.getItem(slot)
            if (stack.isEmpty) continue
            used++
            val id = BuiltInRegistries.ITEM.getKey(stack.item).toString()
            summaries += InventoryItemSummary(
                itemId = id,
                count = stack.count,
                durability = if (stack.isDamageableItem) stack.maxDamage - stack.damageValue else null,
                maxDurability = if (stack.isDamageableItem) stack.maxDamage else null,
                isFood = stack.get(DataComponents.FOOD) != null
            )
        }
        return Triple(used, mainSlots, summaries)
    }

    internal fun enchantedGear(): EnchantedGear? {
        val player = client.player?.takeIf { it.isAlive } ?: return null
        val worn = buildMap {
            for ((slot, piece) in EquipGearMode.ARMOR_SUFFIX) {
                val stack = player.getItemBySlot(slot)
                if (!stack.isEmpty && stack.isEnchanted) put(piece, stack.itemId.toString())
            }
        }
        val carried = buildSet {
            for (slot in 0 until minOf(36, player.inventory.containerSize)) {
                val stack = player.inventory.getItem(slot)
                if (!stack.isEmpty && stack.isEnchanted) add(stack.itemId.toString())
            }
            val offhand = player.getItemBySlot(EquipmentSlot.OFFHAND)
            if (!offhand.isEmpty && offhand.isEnchanted) add(offhand.itemId.toString())
        }
        return EnchantedGear(worn, carried, client.gameMode?.playerMode == GameType.SURVIVAL)
    }

    fun getInventoryText(): String {
        if (client.player == null) return "Not connected"
        val gear = mutableListOf<String>()
        val counts = LinkedHashMap<String, Int>()
        for ((_, stack) in stacks()) {
            val id = BuiltInRegistries.ITEM.getKey(stack.item)
            val name = idString(id) + (ItemNames.displayNameIfDifferent(id)?.let { " \"$it\"" } ?: "") +
                (if (stack.isEnchanted) " [enchanted]" else "")
            if (stack.isDamageableItem) gear.add("$name (${stack.maxDamage - stack.damageValue}/${stack.maxDamage})")
            else counts.merge(name, stack.count, Int::plus)
        }
        return (gear + counts.map { (name, count) -> "$name x$count" }).joinToString(", ").ifEmpty { "Empty inventory" }
    }

    fun getEquipmentText(): String {
        val player = client.player ?: return "Not connected"
        val slots = listOf(
            "Head" to EquipmentSlot.HEAD, "Chest" to EquipmentSlot.CHEST, "Legs" to EquipmentSlot.LEGS,
            "Feet" to EquipmentSlot.FEET, "Mainhand" to EquipmentSlot.MAINHAND, "Offhand" to EquipmentSlot.OFFHAND
        )
        return slots.mapNotNull { (label, slot) ->
            player.getItemBySlot(slot).takeUnless { it.isEmpty }?.let { s ->
                val id = BuiltInRegistries.ITEM.getKey(s.item)
                "$label: ${idString(id)}" + (ItemNames.displayNameIfDifferent(id)?.let { " \"$it\"" } ?: "") +
                    (if (s.isEnchanted) " [enchanted]" else "")
            }
        }.joinToString("\n").ifEmpty { "No equipment" }
    }

    fun getNearbyBlocksText(radius: Int = 16, maxTypes: Int = 20): String {
        val player = client.player ?: return "Not connected"
        val summary = worldReader.getNearbyBlocksSummary(player.blockPosition(), radius)
        if (summary.isEmpty()) return "No blocks nearby"

        val entries = summary.entries.take(maxTypes).joinToString(", ") { "${it.key} x${it.value}" }
        val more = if (summary.size > maxTypes) " (+${summary.size - maxTypes} more types)" else ""
        return "Nearby blocks (${radius} block radius):\n$entries$more"
    }

    fun getCompactNearbyBlocksText(radius: Int = 16, maxTypes: Int = 10): String {
        val player = client.player ?: return "Not connected"
        return formatCompactNearbyBlocks(worldReader.getNearbyBlocksSummary(player.blockPosition(), radius), radius, maxTypes)
    }

    fun getNearbyEntitiesText(radius: Double = 32.0): String {
        val entities = worldReader.getNearbyEntities(radius)
        if (entities.isEmpty()) return "No entities nearby"

        val players = entities.filter { it.type == "player" }.map { e ->
            "player '${e.name}' at (${e.pos.x.toInt()}, ${e.pos.y.toInt()}, ${e.pos.z.toInt()}), " +
                "${e.distance.fixed(1)} blocks away"
        }
        val mobs = entities.filter { it.type != "player" }
            .groupBy { it.type }
            .map { (type, list) ->
                val nearest = list.minOf { it.distance }.toInt()
                if (list.size == 1) "$type (${nearest}m)" else "$type x${list.size} (nearest ${nearest}m)"
            }
        val lines = players + listOfNotNull(mobs.joinToString(", ").ifEmpty { null })
        return "Nearby entities:\n${lines.joinToString("\n")}"
    }

    fun getCompactNearbyText(
        radius: Double = 32.0, discarded: (BlockPos, String) -> Boolean, canApproach: (BlockPos) -> Boolean
    ): String = getCompactNearbyText(radius, false, discarded, canApproach)

    internal fun getCompactNearbyText(
        radius: Double = 32.0, reportEmptyDrops: Boolean,
        discarded: (BlockPos, String) -> Boolean, canApproach: (BlockPos) -> Boolean
    ): String = formatCompactNearby(worldReader.getNearbyEntities(radius).filterNot { entity ->
        entity.drop?.let { discarded(BlockPos.containing(entity.pos), it.itemId) } == true
    }, radius.toInt().takeIf { reportEmptyDrops }, canApproach)

    fun getActionText(currentAction: String?): String = "Currently: ${currentAction ?: "idle"}"

    companion object {
        private const val OTHER_ENTITY_TYPES_CAP = 5

        internal fun formatCompactNearbyBlocks(summary: Map<String, Int>, radius: Int = 16, maxTypes: Int = 10): String {
            if (summary.isEmpty()) return "Blocks (${radius}m): none"
            // Surface scarce logs even when terrain fills all the top slots.
            val logs = summary.keys.filter { it.endsWith("_log") }.take(minOf(3, maxTypes))
            val shown = (logs + summary.keys).distinct().take(maxTypes)
            val entries = shown.joinToString(", ") { "$it x${summary.getValue(it)}" }
            val more = if (summary.size > maxTypes) " (+${summary.size - maxTypes} more)" else ""
            return "Blocks (${radius}m): $entries$more"
        }

        internal fun formatCompactNearby(
            entities: List<EntityInfo>,
            emptyPickupRadius: Int? = null,
            canApproach: (BlockPos) -> Boolean = { true }
        ): String {
            val lines = mutableListOf<String>()
            if (entities.isEmpty()) lines += "Nearby: none"
            val players = entities.filter { it.type == "player" }
            if (players.isNotEmpty()) {
                lines += "Players: " + players.joinToString(", ") { e ->
                    "${e.name} (${e.pos.x.toInt()}, ${e.pos.y.toInt()}, ${e.pos.z.toInt()}, ${e.distance.fixed(1)}m)"
                }
            }
            val hostiles = entities.filter { it.type != "player" && it.hostile }
                .groupBy { it.type }
                .entries
                .sortedBy { (_, list) -> list.minOf { it.distance } }
            if (hostiles.isNotEmpty()) {
                lines += "Hostiles: " + hostiles.joinToString(", ") { (type, list) ->
                    val nearest = list.minOf { it.distance }.toInt()
                    if (list.size == 1) "$type (${nearest}m)" else "$type x${list.size} (${nearest}m)"
                }
            }
            // Entity counts include unreachable stacks. Only suggest radii that actually
            // include a candidate, and never treat the entity's custom name as an item ID.
            val drops = entities.filter { it.drop != null }
            // The worker can otherwise retry collect after a failed hunt with no new drops.
            if (drops.isEmpty() && emptyPickupRadius != null) {
                lines += "No pickup candidates within $emptyPickupRadius blocks. Skip collect here."
            } else if (drops.isNotEmpty()) {
                val candidates = drops.sortedBy { it.distance }.asSequence()
                    .filter { it.drop?.hasRoom == true && canApproach(BlockPos.containing(it.pos)) }
                    .distinctBy { it.drop?.itemId }
                    .take(4).toList()
                if (drops.none { it.drop?.hasRoom == true }) {
                    lines += "Drops: no inventory space for nearby items. Free space before collecting."
                } else if (candidates.isEmpty()) {
                    lines += "Drops: all ${drops.size} stacks blocked or recently missed. Skip collect."
                } else {
                    lines += "Pickup candidates (path unverified): " + candidates.joinToString(", ") { e ->
                        val stack = e.drop!!
                        val radius = ceil(e.distance).toInt().coerceAtLeast(1)
                        "${stack.itemId} x${stack.count} at y=${BlockPos.containing(e.pos).y} (collect radius >= $radius)"
                    }
                }
            }
            val others = entities.filter { it.type != "player" && !it.hostile && it.drop == null }
                .groupBy { it.type }
                .entries
                .sortedBy { (_, list) -> list.minOf { it.distance } }
            if (others.isNotEmpty()) {
                val shown = others.take(OTHER_ENTITY_TYPES_CAP).joinToString(", ") { (type, list) ->
                    val nearest = list.minOf { it.distance }.toInt()
                    if (list.size == 1) "$type (${nearest}m)" else "$type x${list.size} (${nearest}m)"
                }
                val extra = if (others.size > OTHER_ENTITY_TYPES_CAP) " (+${others.size - OTHER_ENTITY_TYPES_CAP} more)" else ""
                lines += "Other nearby: $shown$extra"
            }
            return lines.joinToString("\n").ifEmpty { "Nearby: none" }
        }
    }
}
