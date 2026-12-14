package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.NightContext
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.NightSchedule
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.config.SettingsUpdate
import org.mindcraftce.mindcraftUnleashed.client.skills.ContainerMemory
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness

class WorldSenseClientIntegrationTest {

    @Test
    fun memoryBankAndContainerMemoryShareWorldMemory() {
        val bank = MemoryBank()
        val containers = ContainerMemory(bank.world)

        bank.remember("home", BlockPos(10, 64, 20), dimension = "overworld")
        assertNotNull(bank.recallInDimension("home", "overworld"))
        assertNull(bank.recallInDimension("home", "the_nether"))

        containers.record(
            pos = BlockPos(12, 64, 20),
            counts = mapOf(Identifier.parse("minecraft:iron_ingot") to 18),
            dimension = "overworld",
            ownership = ContainerOwnership.OWN,
            freeSlots = 24
        )
        assertEquals(1, containers.sourcesFor(Identifier.parse("minecraft:iron_ingot"), BlockPos(10, 64, 20), dimension = "overworld").size)
        assertTrue(containers.sourcesFor(Identifier.parse("minecraft:iron_ingot"), BlockPos(10, 64, 20), dimension = "the_nether").isEmpty())
    }

    @Test
    fun nightScheduleLetsAggressiveArmedBusyBotKeep() {
        val base = NightContext(
            isCreativeOrSpectator = false,
            isPeaceful = false,
            timeOfDay = 14_000L,
            openSky = true,
            health = 18f,
            weaponScore = 204,
            armor = 0,
            busy = true,
            playstyle = Playstyle.CHILL
        )
        assertFalse(NightSchedule.canStayOut(base))
        assertTrue(NightSchedule.canStayOut(base.copy(playstyle = Playstyle.AGGRESSIVE)))
    }

    @Test
    fun settingsUpdateExposes() {
        val cfg = MindcraftConfig()
        val view = SettingsUpdate.view(cfg, ConfigRefs())
        assertEquals("balanced", view["behavior"]!!.toString().let { it.substringAfter("\"proactiveness\":\"").substringBefore("\"") })

        val updated = SettingsUpdate.apply(
            cfg,
            ConfigRefs(),
            buildJsonObject {
                putJsonObject("behavior") {
                    put("proactiveness", "PROACTIVE")
                    put("playstyle", "aggressive")
                }
            }
        )
        assertEquals(Proactiveness.PROACTIVE, updated.config.behavior.proactiveness)
        assertEquals(PlaystylePreference.AGGRESSIVE, updated.config.behavior.playstyle)
        assertTrue("behavior" in updated.changed)

        assertThrows(SettingsUpdate.Invalid::class.java) {
            SettingsUpdate.apply(
                cfg,
                ConfigRefs(),
                buildJsonObject { putJsonObject("behavior") { put("proactiveness", "chaotic") } }
            )
        }
    }

    @Test
    fun brainToolRegistryExposesWorldSense() {
        val names = BrainToolRegistry.all().map { it.name }.toSet()
        assertTrue("setPlaystyle" in names)
        assertTrue("basePlan" in names)
        assertTrue("remember" in names)
        assertTrue("recall" in names)
        assertTrue("forget" in names)
    }

    @Test
    fun stateSnapshotIncludesWorldSenseSummary() {
        val snap = Prompter.formatStateSnapshot(
            stats = "HP 20/20",
            equipment = "No equipment",
            inventory = "oak_log x16",
            nearbyBlocks = "Blocks (16m): grass_block x10",
            nearbyEntities = "Nearby: none",
            currentAction = null,
            navStatus = "Navigation: idle",
            goalContext = "none",
            memory = "Places: home (0, 64, 0)",
            worldSense = "World sense: posture=chill, bags=5/36 (31 free)"
        )
        assertTrue("World sense: posture=chill" in snap)
        assertEquals(WorldPos.OVERWORLD, WorldPos.normalizeDimension("minecraft:overworld"))
    }
}
