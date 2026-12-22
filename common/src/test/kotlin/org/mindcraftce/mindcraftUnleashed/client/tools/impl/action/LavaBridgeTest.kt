package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalRoute
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

class LavaBridgeTest {
    private val feet = BlockPos(10, -54, 6)
    private val floor = feet.below()
    private fun gap(width: Int, obstacle: BlockPos? = null, banks: Boolean = true) = LavaBridge.span(
        feet, Direction.WEST, clear = { it != obstacle },
        bank = { banks && (it == floor || it == floor.west(width + 1)) },
        lava = { p -> (1..width).any { p == floor.west(it) } }
    )

    @Test fun buildBackFromSolidLandingWithoutSteppingOut() {
        val span = gap(3)!!
        assertEquals(feet.west(4), span.bank)
        assertEquals(listOf(floor.west(3), floor.west(2), floor.west()), span.floors)
        assertEquals(listOf(floor.west()), gap(1)!!.floors)
        assertNull(gap(0))
        assertNull(gap(4))
        assertNull(gap(2, obstacle = feet.west()))
        assertNull(gap(2, obstacle = feet.west(3)))
        assertNull(gap(2, banks = false))
        assertNull(LavaBridge.span(feet, Direction.WEST, { true }, { it == floor }, { it == floor.west() }))
    }

    @Test fun stopOnMissingSupportOrChangedTargetEvenIfTheCellIsOccupied() {
        val span = gap(2)!!
        val lava = span.floors.toMutableSet()
        val placed = mutableSetOf<BlockPos>()
        fun current(done: Int) = span.intact(done, placed::contains, lava::contains)
        assertTrue(current(0))
        assertFalse(current(1))
        lava.remove(floor.west(2))
        assertFalse(current(0))
        assertFalse(current(1))
        placed.add(floor.west(2))
        assertTrue(current(1))
        lava.clear()
        assertFalse(current(1))
        placed.add(floor.west())
        assertTrue(current(2))
        placed.remove(floor.west(2))
        assertFalse(current(2))
    }

    @Test fun onlySpendEnoughCommonNonFallingBlocks() {
        val counts = mapOf("gravel" to 64, "oak_planks" to 16, "diamond_block" to 4, "cobblestone" to 1)
        assertNull(LavaBridge.material(2, counts))
        assertEquals("cobbled_deepslate", LavaBridge.material(2, counts + ("cobbled_deepslate" to 2)))
    }

    @Test fun gearRoutineProposesASeparateBridgeThenRechecksBeforeMining() {
        val ore = "deepslate_diamond_ore"
        val plan = LavaBridge.Plan(gap(2)!!, "cobbled_deepslate", ore)
        fun state(blocks: Int) = SurvivalRoute.State(mapOf("iron_pickaxe" to 1, "cobbled_deepslate" to blocks), -54)
        fun start() = SurvivalRoute.parse("Get fully enchanted diamond gear")!!.also { route ->
            val proposal = route.next(state(3)) { names -> plan.call().takeIf { ore in names } }
            assertEquals(Call("bridge", mapOf("block" to "cobbled_deepslate", "direction" to "west",
                "length" to 2, "lavaOre" to ore)), proposal)
        }
        assertTrue(start().next(state(2)) is RoutineStep.Blocked)
        val route = start()
        assertEquals(Call("mine", mapOf("block" to ore, "count" to 3)), route.next(state(1)) { plan.call() })
        assertTrue(route.next(state(1)) is RoutineStep.Blocked)
    }
}
