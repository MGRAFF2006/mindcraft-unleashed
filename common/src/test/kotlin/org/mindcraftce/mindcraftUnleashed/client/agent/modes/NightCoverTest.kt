package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Cell
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool

class NightCoverTest {
    private val exposed = NightContext(false, false, timeOfDay = 15_000, busy = true)
    private val feet = BlockPos(-92, 67, 10)

    @Test fun anOutstandingModelReplyDoesNotPreventCover() {
        assertTrue(NightCover.vulnerable(exposed, 15, idle = true))
        assertTrue(NightCover.vulnerable(exposed.copy(openSky = false), 13, idle = true))
        assertFalse(NightCover.vulnerable(exposed.copy(openSky = false), 0, idle = true))
        assertFalse(NightCover.vulnerable(exposed, 15, idle = false))
        for (safe in listOf(exposed.copy(timeOfDay = 5_000), exposed.copy(isPeaceful = true),
            exposed.copy(safeOrHandling = true), exposed.copy(blockLight = 9),
            exposed.copy(health = 20f, weaponScore = 305, armor = 18),
            exposed.copy(hostileNear = true), exposed.copy(isOverworld = false)))
            assertFalse(NightCover.vulnerable(safe, 15, idle = true))
    }

    @Test fun twoPlanksCanSealAPocketButCannotBuildOpenGroundWalls() {
        val surface = { p: BlockPos -> if (p.y < feet.y) Cell.SOLID else Cell.AIR }
        val pocket = ShelterPlanner.plan(feet, surface, 2) as ShelterPlanner.Plan.Pocket
        assertEquals(1, pocket.seal.size)
        assertNull(ShelterPlanner.plan(feet, surface, 2, allowDig = false))
        assertNull(ShelterPlanner.plan(feet, { if (it == feet.below(3)) Cell.FLUID else surface(it) }, 2))
        assertTrue(ShelterPlanner.plan(feet, surface, 0, drops = { true }) is ShelterPlanner.Plan.Pocket)
        assertTrue(ShelterTool.expendable("oak_planks"))
        assertTrue(ShelterTool.expendable("dirt"))
        for (rare in listOf("diamond_block", "obsidian", "crafting_table", "bookshelf", "sand"))
            assertFalse(ShelterTool.expendable(rare))
    }

    @Test fun aFailedAttemptNeedsANewSiteOrNewMaterials() {
        assertTrue(NightCover.canRetry(null, feet, 0, 0))
        assertFalse(NightCover.canRetry(feet, feet.east(), 2, 2))
        assertTrue(NightCover.canRetry(feet, feet.east(4), 2, 2))
        assertTrue(NightCover.canRetry(feet, feet, 2, 9))
    }
}
