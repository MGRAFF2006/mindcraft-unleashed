package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import kotlinx.coroutines.delay
import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.core.fixed
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.sqrt

object ResearchMessages {
    private val lines = ConcurrentLinkedDeque<Pair<Long, String>>()

    fun add(text: String) {
        if (text.isBlank()) return
        lines.addLast(System.currentTimeMillis() to text.trim())
        while (lines.size > 50) lines.pollFirst()
    }

    fun since(time: Long): List<String> = lines.filter { it.first >= time }.map { it.second }.distinct()
}

// tests an item in survival in the air and on stone and records what changed
class ItemTrial(private val agent: Agent, private val bot: ResearchBot) {
    private var menuClass: String? = null

    data class Snapshot(
        val inventory: Map<String, Int>,
        val pos: Vec3,
        val health: Float,
        val food: Int,
        val effects: Set<String>,
        val screen: String?,
        val entities: Map<String, Int>,
        val blocks: Map<String, String>,
        val cooldown: Boolean,
        val menuClass: String? = null,
    )

    suspend fun run(id: Identifier): Map<String, String> {
        val facts = LinkedHashMap<String, String>()
        menuClass = null
        bot.command("gamemode survival @s")
        try {
            var cell = setUp(id) ?: return mapOf("observed.use" to NOT_GIVEN)
            val air = use(cell, id, onBlock = false)
            facts["observed.use"] = air
            if (air != NOTHING) {
                tearDown(cell)
                cell = setUp(id) ?: return facts + ("observed.useOn" to "on stone: $NOT_GIVEN")
            }
            facts["observed.useOn"] = "on stone: " + use(cell, id, onBlock = true)
            tearDown(cell)
            menuClass?.let { facts["observed.menuClass"] = it }
        } finally {
            cleanup(5_000) {
                onMainThread {
                    agent.client.options.keyUse.isDown = false
                    agent.client.player?.closeContainer()
                }
                bot.command("gamemode creative @s")
            }
        }
        return facts
    }

    private suspend fun setUp(id: Identifier): BlockPos? {
        val cell = bot.nextCell()
        bot.command("setblock ${cell.x} ${cell.y} ${cell.z} minecraft:stone")
        bot.command("give @s $id 1")
        if (!bot.awaitClient(2_000) { c -> c.player?.inventory?.getItem(0)?.itemId == id }) {
            bot.clearCell(cell)
            return null
        }
        onMainThread { agent.client.player?.inventory?.selectedSlot = 0 }
        delay(100)
        return cell
    }

    private suspend fun tearDown(cell: BlockPos) {
        onMainThread {
            val p = agent.client.player
            if (p != null && (p.containerMenu !== p.inventoryMenu || agent.client.currentScreen() != null)) {
                p.closeContainer()
            }
        }
        if (onMainThread { agent.client.player?.activeEffects?.isNotEmpty() == true }) bot.command("effect clear @s")
        bot.clearCell(cell)
    }

    private suspend fun use(cell: BlockPos, id: Identifier, onBlock: Boolean): String {
        val before = snapshot(cell, id)
        val start = System.currentTimeMillis()
        val player = agent.client.player ?: error("no player")
        if (onBlock) {
            onMainThread { player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3(cell.x + 0.5, cell.y + 1.0, cell.z + 0.5)) }
            delay(100)
            agent.blockInteraction.interact(cell, face = Direction.UP)
        } else {
            agent.blockInteraction.useHeldItemLookingAt(player.eyePosition.add(-4.0, 8.0, 0.0))
        }
        // hold items with a use duration (food, bows, charged tools) up to 4s
        val ticks = onMainThread { if (player.isUsingItem) player.useItem.getUseDuration(player) else 0 }
        if (ticks > 0) {
            onMainThread { agent.client.options.keyUse.isDown = true }
            delay(minOf(ticks * 50L + 300L, 4_000L))
            onMainThread { agent.client.options.keyUse.isDown = false }
        }
        delay(600)
        val after = snapshot(cell, id)
        if (menuClass == null) menuClass = after.menuClass
        return describe(id.toString(), before, after, ResearchMessages.since(start))
    }

    private suspend fun snapshot(cell: BlockPos, id: Identifier): Snapshot = onMainThread {
        val p = agent.client.player ?: error("no player")
        val level = agent.client.level ?: error("no level")
        val inv = p.inventory.nonEmptyStacks()
            .groupBy({ it.value.itemId.toString() }, { it.value.count })
            .mapValues { it.value.sum() }
        val effects = p.activeEffects
            .mapNotNull { e -> e.effect.unwrapKey().orElse(null)?.identifier()?.toString() }
            .toSortedSet()
        val menu = p.containerMenu.takeIf { it !== p.inventoryMenu }?.let { m ->
            runCatching { BuiltInRegistries.MENU.getKey(m.type)?.toString() }.getOrNull() ?: m.javaClass.simpleName
        }
        val screen = menu?.let { "menu $it" } ?: agent.client.currentScreen()?.let { "screen ${it.javaClass.simpleName}" }
        val entities = level.entitiesForRendering()
            .filter { it !== p && it.distanceToSqr(Vec3.atCenterOf(cell)) < 16.0 * 16.0 }
            .groupBy { e ->
                if (e is ItemEntity) "item ${e.item.itemId}"
                else BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString()
            }
            .mapValues { it.value.size }
        val blocks = LinkedHashMap<String, String>()
        for (dx in -4..4) {
            for (dy in -1..4) {
                for (dz in -4..4) {
                    val at = cell.offset(dx, dy, dz)
                    val info = BlockStates.read(level, at)
                    if (info.id.path != "air") {
                        val props = info.properties.entries
                            .sortedBy { it.key }
                            .joinToString(",", "[", "]") { "${it.key}=${it.value}" }
                            .takeIf { info.properties.isNotEmpty() }
                            .orEmpty()
                        blocks["$dx,$dy,$dz"] = "${info.id}$props"
                    }
                }
            }
        }
        val held = BuiltInRegistries.ITEM.getValue(id).defaultInstance
        Snapshot(
            inv,
            p.position(),
            p.health,
            p.foodData.foodLevel,
            effects,
            screen,
            entities,
            blocks,
            runCatching { p.cooldowns.isOnCooldown(held) }.getOrDefault(false),
            p.containerMenu.takeIf { it !== p.inventoryMenu }?.javaClass?.name,
        )
    }

    companion object {
        const val NOTHING = "nothing visible happens"
        const val NOT_GIVEN = "could not be given (not an item a player can hold)"

        fun describe(item: String, before: Snapshot, after: Snapshot, messages: List<String>): String {
            val out = mutableListOf<String>()
            after.screen?.takeIf { it != before.screen }?.let { out += "opens $it" }
            val had = before.inventory[item] ?: 0
            val has = after.inventory[item] ?: 0
            val gained = after.inventory.filter { (k, n) -> k != item && n > (before.inventory[k] ?: 0) }.toSortedMap()
            when {
                has < had && gained.isNotEmpty() -> out += "turns into " + gained.entries.joinToString { "${it.key} x${it.value - (before.inventory[it.key] ?: 0)}" }
                has < had -> out += "is used up (${had - has})"
                gained.isNotEmpty() -> out += "gives " + gained.entries.joinToString { "${it.key} x${it.value - (before.inventory[it.key] ?: 0)}" }
            }
            if (after.cooldown && !before.cooldown) out += "goes on cooldown"
            val dx = after.pos.x - before.pos.x
            val dy = after.pos.y - before.pos.y
            val dz = after.pos.z - before.pos.z
            val moved = sqrt(dx * dx + dy * dy + dz * dz)
            if (moved > 1.5) out += "moves the player ${moved.fixed(0)} blocks"
            (after.effects - before.effects).takeIf { it.isNotEmpty() }?.let { out += "gives the effect " + it.joinToString() }
            if (after.health < before.health - 0.5f) out += "hurts the player (${(before.health - after.health).toDouble().fixed(0)})"
            if (after.food > before.food) out += "feeds (+${after.food - before.food})"
            val appeared = after.entities.filter { (k, n) -> n > (before.entities[k] ?: 0) }.toSortedMap()
            if (appeared.isNotEmpty()) out += "spawns " + appeared.entries.joinToString { "${it.key} x${it.value - (before.entities[it.key] ?: 0)}" }
            val changed = (before.blocks.keys + after.blocks.keys)
                .filter { before.blocks[it] != after.blocks[it] }
                .sortedWith(compareBy({ it.split(',').map(String::toInt).sumOf { v -> v * v } }, { it }))
            if (changed.isNotEmpty()) {
                out += "changes ${changed.size} block(s): " + changed.take(4).joinToString { k ->
                    "${before.blocks[k] ?: "air"} -> ${after.blocks[k] ?: "air"} at $k"
                }
            }
            messages.distinct().take(2).forEach { out += "says \"${it.take(120)}\"" }
            return out.joinToString("; ").ifEmpty { NOTHING }
        }
    }
}
