package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Response
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Seen

class CloseDefenseTest {
    private fun decide(
        type: String = "zombie", distance: Double = 2.0, baby: Boolean = false, weapon: Int = 303,
        health: Float = 20f, food: Int = 20, hard: Boolean = false, safe: Boolean = true,
        equipped: Boolean = false, paused: Boolean = false, extra: Seen? = null,
    ) = CloseDefense.decide(
        listOfNotNull(Seen(type, distance, baby = baby), extra), health, food, weapon, hard,
        safe, equipped, distance <= 3, paused,
    )

    @Test fun onlyWellGearedHelpersCanDiscountDistantSlowBackup() {
        val backup = Seen("zombie", 9.0)
        assertFalse(CloseDefense.relevant(backup, 304, 10, 20f))
        assertTrue(CloseDefense.relevant(backup.copy(distance = 4.0), 304, 10, 20f))
        assertTrue(CloseDefense.relevant(backup.copy(baby = true, distance = 14.0), 304, 10, 20f))
        assertTrue(CloseDefense.relevant(backup.copy(type = "skeleton"), 304, 10, 20f))
        assertTrue(CloseDefense.relevant(backup.copy(type = "creeper", distance = 14.0), 304, 10, 20f))
        assertTrue(CloseDefense.relevant(backup, 304, 0, 20f))
        assertTrue(CloseDefense.relevant(backup.copy(distance = 14.0), 0, 0, 20f))
    }

    @Test fun armedHelperCountersLoneAttackersButNeverPursues() {
        for (type in listOf("slime", "zombie", "spider", "husk", "drowned")) {
            assertEquals(Response.Fight(0), decide(type, weapon = 203))
            assertEquals(Response.Ignore, decide(type, distance = 6.0))
        }
        for (type in listOf("skeleton", "bogged", "stray")) {
            assertEquals(Response.Fight(0), decide(type, equipped = true))
            assertTrue(decide(type, distance = 4.0, equipped = true) is Response.Flee)
        }
    }

    @Test fun aSecondMobDamageOrAnOverrideEndsTheFight() {
        assertTrue(decide(extra = Seen("creeper", 4.0, fusing = true)) is Response.Flee)
        assertTrue(decide(extra = Seen("zombie", 4.0)) is Response.Flee)
        assertTrue(decide(health = 11f) is Response.Flee)
        assertTrue(decide(health = 14f, hard = true) is Response.Flee)
        assertTrue(decide(food = 4) is Response.Flee)
        assertTrue(decide(paused = true) is Response.Flee)
        assertTrue(decide(safe = false) is Response.Flee)
        assertEquals(Response.Ignore, CloseDefense.decide(emptyList(), 20f, 20, 304, false, true, false, true, false))
    }

    @Test fun onlyPlainAdultZombiesQualifyForAnUnarmedCounter() {
        assertEquals(Response.Fight(0), decide(weapon = 0))
        assertTrue(decide(weapon = 0, extra = Seen("zombie", 14.0)) is Response.Flee)
        assertTrue(decide("mod:zombie", weapon = 0) is Response.Flee)
        assertTrue(decide("mod:spider", weapon = 304) is Response.Flee)
        assertTrue(decide(weapon = 0, equipped = true) is Response.Flee)
        assertTrue(decide(weapon = 0, hard = true) is Response.Flee)
        assertTrue(decide(weapon = 0, baby = true) is Response.Flee)
        assertTrue(decide("spider", weapon = 0) is Response.Flee)
        for (type in listOf("creeper", "warden", "player", "witch", "cow", "cave_spider")) {
            assertTrue(decide(type) is Response.Flee)
        }
    }
}
