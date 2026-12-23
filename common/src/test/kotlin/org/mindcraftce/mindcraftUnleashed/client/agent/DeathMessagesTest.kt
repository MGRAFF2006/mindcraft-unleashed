package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathArg
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathMessages
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig

class DeathMessagesTest {
    private val self = setOf("MrElmida")
    private val uuid = "00000000-0000-0000-0000-000000000001"

    @Test
    fun mobKillParsesKillerAndType() {
        val parsed = DeathMessages.fromTranslation(
            "death.attack.mob", "MrElmida was slain by Bench Zombie",
            listOf(DeathArg("MrElmida", "player", uuid), DeathArg("Bench Zombie", "zombie", "u2")), self, uuid
        )!!
        assertEquals("MrElmida was slain by Bench Zombie", parsed.cause)
        assertEquals("Bench Zombie", parsed.killer)
        assertEquals("zombie", parsed.killerType)
        assertTrue(parsed.killedByMob(emptySet()))
    }

    @Test
    fun playerKillIsNotMobKill() {
        val parsed = DeathMessages.fromTranslation(
            "death.attack.player", "MrElmida was slain by Alex",
            listOf(DeathArg("MrElmida", "player", uuid), DeathArg("Alex", "player", "u3")), self, uuid
        )!!
        assertFalse(parsed.killedByMob(setOf("Alex")))
    }

    @Test
    fun genericAndLightningHaveNoKiller() {
        val kill = DeathMessages.fromTranslation(
            "death.attack.genericKill", "MrElmida was killed",
            listOf(DeathArg("MrElmida", "player", uuid)), self, uuid
        )!!
        assertNull(kill.killer)
        assertFalse(kill.killedByMob(emptySet()))
        val lightning = DeathMessages.fromTranslation(
            "death.attack.lightningBolt", "MrElmida was struck by lightning",
            listOf(DeathArg("MrElmida", "player", uuid)), self, uuid
        )!!
        assertNull(lightning.killer)
    }

    @Test
    fun fleeingMobCountsAsMobDeath() {
        val parsed = DeathMessages.fromTranslation(
            "death.fell.assist", "MrElmida was doomed to fall by Skeleton",
            listOf(DeathArg("MrElmida", "player", uuid), DeathArg("Skeleton", "skeleton", "u4")), self, uuid
        )!!
        assertEquals("skeleton", parsed.killerType)
        assertTrue(parsed.killedByMob(emptySet()))
    }

    @Test
    fun ignoresOtherPlayersAndChat() {
        assertNull(DeathMessages.fromTranslation(
            "death.attack.mob", "Alex was slain by Zombie",
            listOf(DeathArg("Alex", "player", "u3"), DeathArg("Zombie", "zombie", "u2")), self, uuid
        ))
        assertNull(DeathMessages.fromTranslation(
            "chat.type.text", "<MrElmida> hi",
            listOf(DeathArg("MrElmida", "player", uuid), DeathArg("hi")), self, uuid
        ))
    }

    @Test
    fun matchesVictimByUuidBeforeName() {
        assertNull(DeathMessages.fromTranslation(
            "death.attack.mob", "MrElmida was slain by Zombie",
            listOf(DeathArg("MrElmida", "player", "someone-else"), DeathArg("Zombie", "zombie")), self, uuid
        ))
    }

    @Test
    fun plainTextFallback() {
        val slain = DeathMessages.fromText("MrElmida was slain by Zombie", self)!!
        assertEquals("Zombie", slain.killer)
        assertTrue(slain.killedByMob(setOf("MrElmida")))
        assertEquals("Skeleton", DeathMessages.fromText("MrElmida was shot by Skeleton using Bow", self)!!.killer)
        assertEquals("Zombie", DeathMessages.fromText("MrElmida drowned whilst trying to escape Zombie", self)!!.killer)
        assertNull(DeathMessages.fromText("MrElmida fell from a high place", self)!!.killer)
        assertNull(DeathMessages.fromText("MrElmida was struck by lightning", self)!!.killer)
    }

    @Test
    fun ignoresOtherSystemLines() {
        assertNull(DeathMessages.fromText("MrElmida joined the game", self))
        assertNull(DeathMessages.fromText("MrElmida has made the advancement [Stone Age]", self))
        assertNull(DeathMessages.fromText("Alex was slain by Zombie", self))
    }

    @Test
    fun onlyFixedLocalGemmaRolesOnTheSameEndpointShareRecoveryInference() {
        val gemma = LlmConfig(provider = "local", model = "gemma4-it:12b", baseUrl = "http://localhost:8000/v1")
        val config = MindcraftConfig(llm = gemma)
        val routing = ModelSelectionConfig(enabled = true)
        assertTrue(DeathWatcher.sharesRecoveryModel(config, gemma, gemma.copy(temperature = 0.1)))
        assertFalse(DeathWatcher.sharesRecoveryModel(config, gemma, gemma.copy(baseUrl = "http://localhost:9000/v1")))
        assertFalse(DeathWatcher.sharesRecoveryModel(config, gemma.copy(model = "other"), gemma))
        assertFalse(DeathWatcher.sharesRecoveryModel(config, gemma, gemma.copy(provider = "remote")))
        assertFalse(DeathWatcher.sharesRecoveryModel(config.copy(modelSelection = routing), gemma, gemma))
        assertFalse(DeathWatcher.sharesRecoveryModel(config.copy(brainModelSelection = routing), gemma, gemma))
    }

    @Test
    fun replacementDuringSubmissionDoesNotInheritTheRecovery() {
        val death = DeathRecord(at = 1L, cause = "fall", x = 1, y = 2, z = 3,
            dimension = "overworld", timeOfDay = 5000, itemsLost = mapOf("diamond" to 1))
        val normalized = TaskDirective("Recover lost gear", modelId = "worker")
        val assigned = DeathWatcher.Recovery(death, normalized, 300_001L)
        assertTrue(assigned.owns(death, normalized))
        assertFalse(assigned.owns(death, normalized.copy()))
        assertFalse(assigned.owns(death.copy(), normalized))
        assertFalse(assigned.owns(death, null))
    }

    @Test
    fun retreatCanWaitOnlyWhileTheOriginalRecoveryWorkerIsHealthyAndBusy() {
        val recovery = TaskDirective("Recover lost gear")
        assertTrue(DeathWatcher.busyRecovering(recovery, recovery, true, 20f, 15))
        assertFalse(DeathWatcher.busyRecovering(recovery, recovery.copy(), true, 20f, 15))
        assertFalse(DeathWatcher.busyRecovering(recovery, null, true, 20f, 15))
        assertFalse(DeathWatcher.busyRecovering(recovery, recovery, false, 20f, 15))
        assertFalse(DeathWatcher.busyRecovering(recovery, recovery, true, 12f, 15))
        assertFalse(DeathWatcher.busyRecovering(recovery, recovery, true, 20f, 6))
    }

    @Test
    fun onlyAWideEmptyScanAtTheLateRecoverySiteAdvisesReplacement() {
        val death = DeathRecord(at = 1L, cause = "fall", x = 1, y = -40, z = 3,
            dimension = "overworld", timeOfDay = 5000, itemsLost = mapOf("diamond" to 1))
        val recovery = DeathWatcher.Recovery(death, TaskDirective("Recover lost gear"), 300_001L)
        val here = WorldPos(1, -40, 4)
        val late = 800_000L
        assertNull(recovery.observeScan(here, 16, false, 10_000L))
        assertNull(recovery.observeScan(here.copy(y = 64), 16, false, late))
        assertNull(recovery.observeScan(here.copy(dimension = "the_nether"), 16, false, late))
        assertNull(recovery.observeScan(here, 8, false, late))
        assertNull(recovery.scanNote)
        val result = requireNotNull(recovery.observeScan(here, 16, false, late))
        assertTrue("replace missing gear" in result)
        assertEquals(result, recovery.scanNote)
        val memory = MemoryBank()
        memory.recordDeath(death)
        assertEquals(result, recovery.forLatestDeath(memory.recentDeaths().last())?.scanNote)
        memory.recordDeath(death.copy(at = late + 1))
        assertNull(recovery.forLatestDeath(memory.recentDeaths().last()))
        recovery.observeScan(here, 8, true, late)
        assertNull(recovery.scanNote)
    }

    @Test
    fun memoryBankKeepsLastTenDeaths() {
        val bank = MemoryBank()
        repeat(12) { i ->
            bank.recordDeath(DeathRecord(
                at = i.toLong(), cause = "death $i", x = i, y = -60, z = 0,
                dimension = "overworld", timeOfDay = 18000, itemsLost = mapOf("dirt" to i)
            ))
        }
        assertEquals(10, bank.recentDeaths().size)
        assertEquals("death 2", bank.recentDeaths().first().cause)
        val copy = MemoryBank().apply { loadFromJson(bank.toJson()) }
        assertEquals(bank.recentDeaths(), copy.recentDeaths())
        bank.clear()
        assertTrue(bank.recentDeaths().isEmpty())
    }
}
