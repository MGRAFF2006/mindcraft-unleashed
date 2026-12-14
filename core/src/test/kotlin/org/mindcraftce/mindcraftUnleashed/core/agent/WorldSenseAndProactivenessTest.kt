package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystyleState
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness
import org.mindcraftce.mindcraftUnleashed.core.config.forResearch
import org.mindcraftce.mindcraftUnleashed.core.tools.WorldMemoryTools

class WorldSenseAndProactivenessTest {

    @Test
    fun proactivenessAndPlaystyleSerializeCleanly() {
        assertEquals(Proactiveness.PASSIVE, Proactiveness.parse("passive"))
        assertEquals(Proactiveness.AUTONOMOUS, Proactiveness.parse(" AUTONOMOUS "))
        assertNull(Proactiveness.parse("hyper"))

        assertEquals(Playstyle.CHILL, Playstyle.parse("chill"))
        assertEquals(Playstyle.EXPEDITION, Playstyle.parse("EXPEDITION"))
        assertEquals(Playstyle.AGGRESSIVE, Playstyle.parse("aggressive"))
        assertEquals(PlaystylePreference.AUTO, PlaystylePreference.parse("auto"))
        assertNull(PlaystylePreference.parse("wild"))

        val legacy = FileJson.decodeFromString(BehaviorConfig.serializer(), """{"agentMode":"rp"}""")
        assertEquals(Proactiveness.BALANCED, legacy.proactiveness)
        assertEquals(PlaystylePreference.AUTO, legacy.playstyle)
        assertTrue(legacy.effectiveAutonomousDrives)

        val passiveRp = BehaviorConfig(agentMode = AgentMode.RP, proactiveness = Proactiveness.PASSIVE)
        assertFalse(passiveRp.effectiveAutonomousDrives)
        val balancedHelper = BehaviorConfig(agentMode = AgentMode.HELPER, proactiveness = Proactiveness.BALANCED)
        assertFalse(balancedHelper.effectiveAutonomousDrives)
        val autonomousHelper = BehaviorConfig(agentMode = AgentMode.HELPER, proactiveness = Proactiveness.AUTONOMOUS)
        assertTrue(autonomousHelper.effectiveAutonomousDrives)

        val research = BehaviorConfig(proactiveness = Proactiveness.AUTONOMOUS)
        research.forResearch()
        assertEquals(Proactiveness.PASSIVE, research.proactiveness)
        assertFalse(research.effectiveAutonomousDrives)
    }

    @Test
    fun playstyleStateInfersPostureDynamicallyFromRequests() {
        val state = PlaystyleState()
        assertEquals(Playstyle.CHILL, state.current(PlaystylePreference.AUTO))

        val rush = state.applyInferred("Let's speedrun and beat the ender dragon!", PlaystylePreference.AUTO, hasHome = true)
        assertNotNull(rush)
        assertEquals(Playstyle.AGGRESSIVE, state.current(PlaystylePreference.AUTO))

        val settle = state.applyInferred("Now let's build a cozy base and organize chests", PlaystylePreference.AUTO, hasHome = false)
        assertNotNull(settle)
        assertEquals(Playstyle.CHILL, state.current(PlaystylePreference.AUTO))

        val trip = state.applyInferred("Let's go to the nether for blaze rods", PlaystylePreference.AUTO, hasHome = true)
        assertNotNull(trip)
        assertEquals(Playstyle.EXPEDITION, state.current(PlaystylePreference.AUTO))

        assertEquals(Playstyle.AGGRESSIVE, state.current(PlaystylePreference.AGGRESSIVE))
        assertNull(state.applyInferred("build a cozy base", PlaystylePreference.AGGRESSIVE, hasHome = false))
    }

    @Test
    fun worldMemoryTracksDimensionAwarePlaces() {
        val mem = WorldMemory()
        val homePos = WorldPos(100, 64, -50, "overworld")
        mem.setHome("home", homePos, description = "oak cottage")
        mem.rememberPlace("steves_house", WorldPos(300, 64, 100, "overworld"), category = PlaceCategory.PLAYER_BASE, owner = "Steve")
        mem.rememberPlace("nether_hub", WorldPos(12, 64, -6, "the_nether"), category = PlaceCategory.PORTAL)

        val ownChest = mem.recordContainer(WorldPos(104, 64, -48, "overworld"), mapOf("minecraft:iron_ingot" to 32, "coal" to 20), freeSlots = 20)
        assertEquals(ContainerOwnership.OWN, ownChest.ownership)
        val steveChest = mem.recordContainer(WorldPos(302, 64, 101, "overworld"), mapOf("diamond" to 64), freeSlots = 10)
        assertEquals(ContainerOwnership.OTHER_PLAYER, steveChest.ownership)

        val ironHits = mem.findItemInContainers("iron_ingot", near = homePos)
        assertEquals(1, ironHits.size)
        assertEquals(32, ironHits.first().second)
        assertTrue(mem.findItemInContainers("diamond", near = WorldPos(300, 64, 100, "overworld")).isEmpty())

        val anchor = mem.setRespawn(WorldPos(102, 64, -49, "overworld"), "bed")
        assertTrue(anchor.isAtHome)
        mem.markRespawnBroken()
        assertTrue(mem.respawnAnchor()!!.uncertain)

        val rel = mem.startRelocation(toBase = "mountain_base", toPos = WorldPos(600, 90, -200, "overworld"), notes = "moving to mountains")
        assertNotNull(rel)
        assertEquals(RelocationPhase.PACKING, rel!!.phase)
        mem.updateRelocation(phase = RelocationPhase.HAULING)
        mem.finishRelocation(promoteNewHome = true)
        assertEquals("mountain_base", mem.home()?.name)
        assertEquals(PlaceCategory.OLD_BASE, mem.recallPlace("home")?.category)

        mem.rememberNote("spawner", "Skeleton spawner in ravine east of mountain base", KnowledgeCategory.DANGER)
        val reloaded = WorldMemory()
        reloaded.loadFromJson(mem.toJson())
        assertEquals("mountain_base", reloaded.home()?.name)
        assertEquals(32, reloaded.findItemInContainers("iron_ingot").first().second)
        assertEquals(KnowledgeCategory.DANGER, reloaded.recallNote("spawner")?.category)
        assertTrue(reloaded.respawnAnchor()!!.uncertain)

        val legacy = WorldMemory()
        legacy.loadFromJson(Json.parseToJsonElement("""{"locations":{"home":[10,64,20]},"notes":{"k":"old note"}}""") as JsonObject)
        legacy.importLegacyContainers(Json.parseToJsonElement("""{"12,64,20":{"recordedMs":123,"counts":{"minecraft:oak_log":16}}}""") as JsonObject)
        assertEquals(WorldPos(10, 64, 20, "overworld"), legacy.home()?.pos)
        assertEquals("old note", legacy.recallNote("k")?.value)
        assertEquals(16, legacy.findItemInContainers("oak_log").first().second)
    }

    @Test
    fun loadoutPolicySeparatesAdventureKitFromValuables() {
        val inv = listOf(
            InventoryItemSummary("iron_sword", 1, durability = 180, maxDurability = 250),
            InventoryItemSummary("iron_pickaxe", 1, durability = 12, maxDurability = 250),
            InventoryItemSummary("cooked_beef", 40, isFood = true),
            InventoryItemSummary("torch", 64),
            InventoryItemSummary("cobblestone", 192),
            InventoryItemSummary("diamond", 6),
            InventoryItemSummary("raw_iron", 24),
            InventoryItemSummary("rotten_flesh", 18),
            InventoryItemSummary("poppy", 5)
        )

        val stashExcess = LoadoutPolicy.computeStashPlan(inv, StashMode.EXCESS)
        val byId = stashExcess.associate { it.itemId to it.count }
        assertNull(byId["iron_sword"])
        assertNull(byId["iron_pickaxe"])
        assertEquals(20, byId["cooked_beef"])
        assertEquals(32, byId["torch"])
        assertEquals(128, byId["cobblestone"])
        assertEquals(6, byId["diamond"])
        assertEquals(24, byId["raw_iron"])
        assertEquals(18, byId["rotten_flesh"])

        val drops = LoadoutPolicy.computeDropJunkPlan(inv, freeSlotsNow = 2, targetFreeSlots = 6)
        val droppedIds = drops.map { it.itemId }.toSet()
        assertTrue("rotten_flesh" in droppedIds)
        assertTrue("poppy" in droppedIds)
        assertFalse("diamond" in droppedIds)
        assertFalse("cooked_beef" in droppedIds)
        assertFalse("iron_sword" in droppedIds)

        val kit = LoadoutPolicy.evaluateTripKit(inv, usedSlots = 32, totalSlots = 36, playstyle = Playstyle.EXPEDITION, isSafeMode = false)
        assertEquals(1, kit.lowDurabilityGear.size)
        assertTrue(kit.lowDurabilityGear.first().contains("iron_pickaxe"))
        assertTrue(kit.missingForTrip.any { "bag space" in it })

        val est = LoadoutPolicy.estimateRelocationTrips(mapOf("cobblestone" to 640, "diamond" to 12, "iron_sword" to 2), freeSlots = 20)
        assertEquals(13, est.totalStacks)
        assertEquals(1, est.estimatedTrips)
    }

    @Test
    fun worldSenseAdaptsAdvisoriesToChillVsExpedition() {
        val mem = WorldMemory()
        mem.setHome("home", WorldPos(0, 64, 0, "overworld"))
        mem.rememberPlace("portal_the_nether_side", WorldPos(10, 64, -5, "the_nether"), category = PlaceCategory.PORTAL)
        mem.setRespawn(WorldPos(2, 64, 0, "overworld"), "bed")

        val fullBagItems = listOf(
            InventoryItemSummary("cooked_beef", 16, isFood = true),
            InventoryItemSummary("cobblestone", 256),
            InventoryItemSummary("diamond", 10)
        )

        val netherAssessment = WorldSense.assess(
            WorldSenseInput(
                pos = WorldPos(80, 64, 40, "the_nether"),
                usedSlots = 34,
                totalSlots = 36,
                items = fullBagItems,
                memory = mem,
                playstyle = Playstyle.EXPEDITION,
                proactiveness = Proactiveness.PROACTIVE
            )
        )
        assertEquals(InventoryPressure.FULL, netherAssessment.inventoryPressure)
        assertTrue(netherAssessment.returnPlan.contains("portal_the_nether_side"))
        assertTrue(netherAssessment.advisories.any { "bank loot" in it || "head back" in it })
        assertTrue(WorldSense.formatBrainSection(netherAssessment).contains("=== WORLD SENSE ==="))

        val aggAssessment = WorldSense.assess(
            WorldSenseInput(
                pos = WorldPos(400, 64, 400, "overworld"),
                usedSlots = 34,
                totalSlots = 36,
                items = fullBagItems,
                memory = WorldMemory(),
                playstyle = Playstyle.AGGRESSIVE,
                proactiveness = Proactiveness.PROACTIVE
            )
        )
        assertTrue(aggAssessment.advisories.any { "drop clutter" in it })
        assertFalse(aggAssessment.advisories.any { "No home base" in it })
    }

    @Test
    fun driveEngineScalesByProactiveness() {
        var now = 1_000_000L
        val engine = DriveEngine(clock = { now })

        now += 600_000L
        val passiveSnap = DriveSnapshot(
            nowMs = now, isBusy = false, hasActiveGoal = false, hasActiveDirective = false,
            inDeathRecovery = false, llmPaused = false, foodCount = 20, healthRatio = 1.0,
            hasBedOrHome = false, isDuskOrNight = false, nearbyPlayers = listOf("Alice"),
            otherPlayersOnline = 1, proactiveness = Proactiveness.PASSIVE, playstyle = Playstyle.CHILL
        )
        assertNull(engine.evaluate(passiveSnap))

        val proactiveEngine = DriveEngine(clock = { now })
        now += 46_000L
        val noHomeThought = proactiveEngine.evaluate(
            passiveSnap.copy(nowMs = now, proactiveness = Proactiveness.PROACTIVE, hasHome = false, playstyle = Playstyle.CHILL)
        )
        assertNotNull(noHomeThought)
        assertTrue("home base" in noHomeThought!!.lowercase(), noHomeThought)

        val aggEngine = DriveEngine(clock = { now })
        now += 46_000L
        val fullAggThought = aggEngine.evaluate(
            passiveSnap.copy(
                nowMs = now, proactiveness = Proactiveness.PROACTIVE, playstyle = Playstyle.AGGRESSIVE,
                hasHome = false, freeInventorySlots = 2
            )
        )
        assertNotNull(fullAggThought)
        assertTrue("drop" in fullAggThought!!.lowercase(), fullAggThought)
    }

    @Test
    fun testWorldMemoryToolsExecutesRemember() {
        val mem = WorldMemory()
        val playstyle = PlaystyleState()
        val pos = WorldPos(25, 70, -10, "overworld")

        val r1 = WorldMemoryTools.run("basePlan", mapOf("action" to "setHome", "notes" to "river camp"), mem, playstyle, currentPos = { pos })
        assertTrue(r1!!.contains("Primary home set"))
        assertEquals(pos, mem.home()?.pos)

        mem.recordContainer(WorldPos(26, 70, -10, "overworld"), mapOf("gold_ingot" to 14), ownership = ContainerOwnership.OWN)
        val itemRecall = WorldMemoryTools.run("recall", mapOf("item" to "gold_ingot"), mem, currentPos = { pos })
        assertTrue(itemRecall!!.contains("14") && itemRecall.contains("(26, 70, -10)"), itemRecall)

        val shifted = WorldMemoryTools.run("setPlaystyle", mapOf("style" to "aggressive", "reason" to "dragon rush"), mem, playstyle, PlaystylePreference.AUTO)
        assertTrue(shifted!!.contains("aggressive"))
        assertEquals(Playstyle.AGGRESSIVE, playstyle.current(PlaystylePreference.AUTO))

        val blocked = WorldMemoryTools.run("setPlaystyle", mapOf("style" to "chill"), mem, playstyle, PlaystylePreference.AGGRESSIVE)
        assertTrue(blocked!!.contains("pinned"))
    }
}
