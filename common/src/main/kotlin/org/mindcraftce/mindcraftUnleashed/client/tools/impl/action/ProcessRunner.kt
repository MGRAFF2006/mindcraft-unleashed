package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.AbstractContainerMenu
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FuelPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import kotlin.math.ceil

// runs a machine through its menu: finds or places it, loads fuel/inputs, collects output
object ProcessRunner {
    private const val FIND_RADIUS = 32
    private const val STALL_FLOOR_MS = 15_000L

    // returns null on success or partial progress, or a blocker string on failure
    suspend fun run(
        agent: Agent,
        machine: MachineDef,
        target: Identifier,
        want: Int,
        inputs: List<Pair<Identifier, Int>>,
        log: MutableList<String>,
        roles: List<String?> = emptyList(),
        obtainItem: suspend (Identifier) -> String?
    ): String? {
        val pos = locate(agent, machine, log, obtainItem) ?: return "no ${machineName(machine)} nearby and could not place one " +
            "(needs a ${idString(Identifier.parse(machine.placeItem))} in the inventory)"
        when (val nav = agent.navigation.goToGetBlock(pos)) {
            PathResult.FAILED, PathResult.TIMEOUT -> return "could not reach the ${machineName(machine)} at ${pos.text()} ($nav)"
            PathResult.CANCELLED -> return "cancelled on the way to the ${machineName(machine)}"
            else -> {}
        }
        val menu = agent.blockInteraction.interactAndAwait(pos)
            ?: return "the ${machineName(machine)} at ${pos.text()} did not open a screen"
        val before = agent.inventoryOps.countItem(target)
        try {
            loadFuel(agent, menu, machine, inputs.sumOf { it.second })?.let { return it }
            val inputSlots = machine.inputSlots
            inputs.forEachIndexed { i, (item, n) ->
                val roleSlot = roles.getOrNull(i)?.let { machine.inputRoles?.get(it) }
                val slots = when {
                    roleSlot != null -> listOf(roleSlot)
                    inputSlots == null -> null
                    inputSlots.size == inputs.size -> listOf(inputSlots[i])
                    else -> inputSlots
                }
                val put = agent.menuOps.deposit(menu, item, n, slots)
                log += "load ${idString(item)} x$put into ${machineName(machine)}"
                if (put == 0) return "the ${machineName(machine)} took no ${idString(item)}" + (slots?.let { " in slot ${it.joinToString(",")}" } ?: "")
            }
            val outputs = outputSlots(agent, menu, machine)
            machine.button?.let { if (!agent.menuOps.clickButton(menu, it)) return "the ${machineName(machine)} refused button $it" }
            if (machine.selectByButton && agent.menuOps.selectOutputByButton(menu, target, outputs) == null) {
                return "no button of the ${machineName(machine)} makes ${idString(target)} from what was loaded"
            }
            collect(agent, menu, machine, target, want, before, outputs, inputs.map { it.first }.toSet())
            // also grab product from slots missing from the machine's outputSlots
            val stray = agent.menuOps.slots(menu).filter { it.block && it.item == target && it.index !in outputs }.map { it.index }
            if (stray.isNotEmpty()) {
                val n = agent.menuOps.withdraw(menu, target, 64 * 9, stray)
                log += "took ${idString(target)} x$n from slot ${stray.joinToString(",")}, not in the machine's outputSlots ${outputs.joinToString(",")}"
            }
        } finally {
            cleanup(5_000) {
                if (onMainThread { agent.client.player?.containerMenu === menu }) {
                    val back = (machine.inputSlots.orEmpty() + machine.inputRoles?.values.orEmpty() + listOfNotNull(machine.fuelSlot)).distinct().ifEmpty { null }
                    for ((item, _) in inputs) agent.menuOps.withdraw(menu, item, 64 * 9, back)
                    if (machine.fuelSlot != null) agent.menuOps.withdraw(menu, null, 64, listOf(machine.fuelSlot))
                    onMainThread { agent.client.player?.let { if (it.containerMenu === menu) it.closeContainer() } }
                }
            }
        }
        val got = agent.inventoryOps.countItem(target) - before
        log += "process ${idString(target)} at ${machineName(machine)} ${pos.text()}: +$got"
        return if (got > 0) null else "the ${machineName(machine)} produced no ${idString(target)} " +
            "(wrong input, no fuel, or it needs power/conditions the menu doesn't show)"
    }

    private suspend fun locate(agent: Agent, machine: MachineDef, log: MutableList<String>, obtainItem: suspend (Identifier) -> String?): BlockPos? {
        val me = agent.client.player?.blockPosition() ?: return null
        val found = machine.blocks.mapNotNull { Identifier.tryParse(it) }
            .flatMap { agent.worldReader.findBlocksFast(it, 4, FIND_RADIUS) }
            .minByOrNull { it.distSqr(me) }
        if (found != null) return found
        val item = Identifier.parse(machine.placeItem)
        if (agent.inventoryOps.countItem(item) == 0) {
            val blocker = obtainItem(item)
            log += "obtain ${idString(item)} (machine): ${blocker ?: "ok"}"
            if (agent.inventoryOps.countItem(item) == 0) return null
        }
        val placed = agent.building.placeNearby(item)
        log += "place ${idString(item)}: ${placed?.text() ?: "failed"}"
        return placed
    }

    private suspend fun loadFuel(agent: Agent, menu: AbstractContainerMenu, machine: MachineDef, items: Int): String? {
        val slot = machine.fuelSlot ?: return null
        if (agent.menuOps.slots(menu).getOrNull(slot)?.isEmpty == false) return null
        val player = agent.client.player ?: return "Not connected"
        val held = InventorySnapshot.takeByPath(player)
        val candidates = machine.fuel ?: FuelPolicy.preferenceOrder(held, emptyMap())
        for (name in candidates) {
            val id = Identifier.tryParse(name) ?: continue
            val have = agent.inventoryOps.countItem(id)
            if (have == 0) continue
            val burn = FuelPolicy.burnValue(id.path).takeIf { it > 0 } ?: 1.0
            val n = minOf(have, ceil(items / burn).toInt().coerceAtLeast(1))
            if (agent.menuOps.deposit(menu, id, n, listOf(slot)) > 0) return null
        }
        return "no fuel for the ${machineName(machine)} (${candidates.take(4).joinToString("/")})"
    }

    private suspend fun outputSlots(agent: Agent, menu: AbstractContainerMenu, machine: MachineDef): List<Int> =
        machine.outputSlots ?: agent.menuOps.slots(menu).filter { it.block }.map { it.index }
            .filter { it != machine.fuelSlot && it !in machine.inputSlots.orEmpty() && it !in machine.inputRoles?.values.orEmpty() }

    private suspend fun collect(
        agent: Agent, menu: AbstractContainerMenu, machine: MachineDef, target: Identifier, want: Int, before: Int, outputs: List<Int>,
        inputItems: Set<Identifier>
    ) {
        val perBatchMs = (machine.secondsPerBatch * 1000).toLong()
        val deadline = System.currentTimeMillis() + machine.timeoutSeconds * 1000L
        val stallMs = maxOf(STALL_FLOOR_MS, perBatchMs * 2)
        var lastGain = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            if (onMainThread { agent.client.player?.containerMenu !== menu }) return
            val got = agent.menuOps.withdraw(menu, target, 64 * 9, outputs)
            if (got > 0) lastGain = System.currentTimeMillis()
            if (agent.inventoryOps.countItem(target) - before >= want) return
            val slots = agent.menuOps.slots(menu)
            val loaded = slots.any { it.block && it.item in inputItems && it.index != machine.fuelSlot }
            if (!loaded && slots.none { it.index in outputs && it.item == target }) return
            if (System.currentTimeMillis() - lastGain > stallMs) return
            delay(500)
        }
    }

    private fun machineName(m: MachineDef) = idString(Identifier.parse(m.blocks.first())).replace('_', ' ')

    private fun BlockPos.text() = "($x, $y, $z)"
}
