package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.LOST_SIGHT
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class HuntEntityToolTest {
    @Test
    fun aBrieflyHiddenCowIsEligibleForTheNextVisibleScanButFinishedTargetsAreSkipped() {
        val attempts = HuntEntityTool.HuntAttempts()
        assertTrue(!attempts.waitingForSight(0))
        assertTrue(attempts.retryAfterLoss(17, LOST_SIGHT, 1_000))
        assertTrue(attempts.waitingForSight(1_500))
        assertTrue(17 !in attempts.done)
        assertTrue(!attempts.retryAfterLoss(17, "Target killed", 1_800))
        assertTrue(17 in attempts.done)
        assertTrue(!attempts.waitingForSight(1_800))
        assertTrue(attempts.retryAfterLoss(23, "Target gone", 1_900))
        assertEquals(setOf(17, 23), attempts.done)
        assertTrue(!attempts.waitingForSight(1_900))
    }

    @Test
    fun repeatedSightLossHasBothADeadlineAndARetryLimit() {
        val attempts = HuntEntityTool.HuntAttempts()
        assertTrue(attempts.retryAfterLoss(17, LOST_SIGHT, 1_000))
        assertTrue(!attempts.waitingForSight(3_000))
        assertTrue(attempts.retryAfterLoss(17, LOST_SIGHT, 3_100))
        assertTrue(attempts.retryAfterLoss(17, LOST_SIGHT, 3_300))
        assertTrue(!attempts.retryAfterLoss(17, LOST_SIGHT, 3_500))
        assertTrue(!attempts.waitingForSight(3_500))
        assertTrue(!HuntEntityTool.HuntAttempts().retryAfterLoss(17, "Combat interrupted", 0))
    }

    @Test
    fun criticalSearchLimitOnlyAppliesToFastHelperMeleeForLivestock() {
        fun limited(type: String, attack: Boolean = true, ranged: Boolean = false, helper: Boolean = true) =
            HuntEntityTool.limitFoodSearch(HuntEntityTool.livestockTypes(type) ?: listOf(type), attack, ranged, helper)
        assertTrue(limited("chicken"))
        assertTrue(limited("Minecraft:Cow,pig"))
        for (type in listOf("horse", "mod:chicken", "pig,zombie", "player", "cod"))
            assertTrue(!limited(type))
        assertTrue(!limited("pig", attack = false))
        assertTrue(!limited("pig", ranged = true))
        assertTrue(!limited("pig", helper = false))
    }

    @Test
    fun longEmptySearchStopsAtCriticalHealthWithoutAnObtainRetry() {
        assertNull(HuntEntityTool.criticalSearchStop(2f, 41_000, null))
        assertNull(HuntEntityTool.criticalSearchStop(7f, 326_000, null))
        val stop = requireNotNull(HuntEntityTool.criticalSearchStop(6f, 60_000, null))
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertTrue("maxLegs=0" in stop.text)
        val beef = AcquisitionRegistry.HUNT_SOURCES.getValue("beef")
        assertEquals(stop.text, ObtainTool.huntSearchStop(beef, 1, stop, survivalHelper = true))
        val partial = requireNotNull(HuntEntityTool.criticalSearchStop(2f, 326_000, "Picked up 1 chicken."))
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertEquals(ToolCodes.BLOCKED, partial.code)
        assertTrue(partial.text.startsWith("Picked up 1 chicken."))
    }

    @Test
    fun failedLivestockSearchesDoNotRecommendRoamingAtNight() {
        fun failed(query: String, helper: Boolean = true) = HuntEntityTool.searchFailure(
            query, HuntEntityTool.livestockTypes(query) ?: listOf(query), 5, 237, helper)
        for (query in listOf("pig,cow", "chicken", "Minecraft:Sheep")) {
            val result = failed(query)
            assertEquals(ToolStatus.FAILED, result.status)
            assertEquals(ToolCodes.NOT_FOUND, result.code)
            assertTrue("237 blocks" in result.text && "daylight" in result.text && "shelter" in result.text)
            assertTrue("Overworld" in result.text && "sleep" !in result.text && "Try at night" !in result.text)
        }
        assertTrue("Try at night" in failed("zombie").text)
        assertTrue("daylight" !in failed("mod:cow").text)
        assertTrue("daylight" !in failed("pig", helper = false).text)
    }

    @Test
    fun obtainKeepsBiomeAndDaylightAdviceAfterTwoMisses() {
        val miss = ToolResult.failed("nothing nearby", ToolCodes.NOT_FOUND)
        fun advice(item: String, helper: Boolean = true) = requireNotNull(ObtainTool.huntSearchStop(
            AcquisitionRegistry.HUNT_SOURCES.getValue(item), 2, miss, helper))
        for (item in listOf("beef", "leather", "rabbit")) {
            val text = advice(item)
            assertTrue("daylight" in text && "wait for night" !in text)
            assertTrue(requireNotNull(AcquisitionRegistry.HUNT_SOURCES.getValue(item).note) in text)
        }
        assertTrue("wait for night" in advice("beef", helper = false))
        assertTrue("wait for night" in advice("bone"))
    }

    @Test
    fun huntSummaryKeepsExistingTotalsAcrossNamespaces() {
        val drops = mapOf(Identifier.parse("beef") to 1, Identifier.parse("mod:beef") to 2)
        assertEquals(" Picked up 3 beef.", HuntEntityTool.dropSummary(drops))
        assertEquals("", HuntEntityTool.dropSummary(emptyMap()))
    }

    @Test
    fun foodHuntUsesEachRequestedSpeciesForScanningAndTheSurfaceCheck() {
        val types = requireNotNull(HuntEntityTool.livestockTypes("cow,pig,chicken"))
        for ((type, drop) in mapOf("minecraft:cow" to "beef", "pig" to "porkchop", "chicken" to "chicken"))
            assertEquals(drop, HuntEntityTool.livestockDrop(types, Identifier.parse(type), named = false))
        for (other in listOf("sheep", "player", "zombie", "mod:cow"))
            assertNull(HuntEntityTool.livestockDrop(types, Identifier.parse(other), named = false))
        assertNull(HuntEntityTool.livestockDrop(types, Identifier.parse("cow"), named = true))
        val stop = requireNotNull(HuntEntityTool.undergroundStop(types, -34, 65, null))
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertTrue("goToYLevel" in stop.text)
        assertNull(HuntEntityTool.undergroundStop(types, 62, 65, null))
    }

    @Test
    fun unknownTerrainSuggestsDaylightWithoutRevealingTheSurfaceHeight() {
        val animals = listOf("cow", "pig")
        val deep = requireNotNull(HuntEntityTool.undergroundStop(animals, -34, null, null))
        assertEquals(ToolStatus.BLOCKED, deep.status)
        assertTrue("daylight" in deep.text && "goToYLevel" in deep.text)
        assertTrue("near Y=" !in deep.text && "63" !in deep.text)
        assertNull(HuntEntityTool.undergroundStop(animals, 61, null, null))
        assertNull(HuntEntityTool.undergroundStop(listOf("zombie"), -34, null, null))
        val known = requireNotNull(HuntEntityTool.undergroundStop(animals, -34, 79, null))
        assertTrue("near Y=79" in known.text)
    }

    @Test
    fun foodHuntsDoNotExpandSingleNamesOrAcceptPartialLists() {
        assertEquals(listOf("cow", "sheep"), HuntEntityTool.livestockTypes(" Minecraft:Cow, SHEEP, cow "))
        for (query in listOf("CowFarmer", "cow", "cow,", ",pig", "cow,,pig", "pig,Steve", "cow,mod:pig",
            "cow,horse", "chicken,zombie", "salmon,cod", "player,cow"))
            assertNull(HuntEntityTool.livestockTypes(query), query)
    }

    @Test
    fun unarmedNightHuntStopsBeforeSearchingOrRetryingAlternativeSources() {
        val types = requireNotNull(HuntEntityTool.livestockTypes("cow,pig,sheep,chicken"))
        val night = requireNotNull(HuntEntityTool.livestockSafetyStop(types, 18_000, false, 0, null))
        assertEquals(ToolStatus.BLOCKED, night.status)
        assertTrue("shelter" in night.text && "daylight" in night.text)
        val leather = AcquisitionRegistry.HUNT_SOURCES.getValue("leather")
        val cow = requireNotNull(HuntEntityTool.livestockSafetyStop(listOf("minecraft:cow"), 12_000, false,
            Threats.weaponScore("diamond_pickaxe"), null))
        assertEquals(cow.text, ObtainTool.huntSearchStop(leather, 1, cow))
        val partial = requireNotNull(HuntEntityTool.livestockSafetyStop(types, 6_000, true, 0, "Picked up beef."))
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertEquals(ToolCodes.BLOCKED, partial.code)
        assertTrue(partial.text.startsWith("Picked up beef."))
    }

    @Test
    fun starvingAtNightAllowsNearbyPreyButNoBlindSearchLegs() {
        val types = listOf("cow", "pig", "sheep")
        val stop = requireNotNull(HuntEntityTool.livestockSafetyStop(types, 18_000, false,
            Threats.weaponScore("wooden_pickaxe"), null))
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertTrue(!HuntEntityTool.emergencyMeal(stop, 6, hasTarget = false))
        assertTrue(!HuntEntityTool.emergencyMeal(stop, 7, hasTarget = true))
        assertTrue(HuntEntityTool.emergencyMeal(stop, 6, hasTarget = true))
        assertTrue(!HuntEntityTool.emergencyMeal(ToolResult.cancelled("Stop"), 5, hasTarget = true))
        val partial = requireNotNull(HuntEntityTool.livestockSafetyStop(types, 18_000, false, 0, "Picked up beef."))
        assertTrue(!HuntEntityTool.emergencyMeal(partial, 5, hasTarget = false))
        assertTrue(HuntEntityTool.emergencyMeal(partial, 5, hasTarget = true))
    }

    @Test
    fun daylightArmedAndNonLivestockSearchesKeepTheirNormalRules() {
        val pigs = listOf("pig")
        assertNull(HuntEntityTool.livestockSafetyStop(pigs, 11_999, false, 0, null))
        assertNull(HuntEntityTool.livestockSafetyStop(pigs, 23_000, false, 0, null))
        assertNull(HuntEntityTool.livestockSafetyStop(pigs, 18_000, false, Threats.weaponScore("stone_axe"), null))
        for (type in listOf("zombie", "skeleton", "mod:pig", "CowFarmer", "cod"))
            assertNull(HuntEntityTool.livestockSafetyStop(listOf(type), 18_000, false, 0, null))
    }

    @Test
    fun doNotResumeHuntingAfterAPickupWasStoppedForSafety() {
        val hazard = ToolResult.blocked("Stopped", "lava", ToolCodes.BLOCKED)
        val partial = ToolResult.partial("Picked up beef before retreat", ToolCodes.BLOCKED)
        val cancelled = ToolResult.cancelled("Stopped by operator")
        for (result in listOf(hazard, partial, cancelled))
            assertEquals(result, HuntEntityTool.pickupStop(result))
        assertNull(HuntEntityTool.pickupStop(ToolResult.ok("Picked up beef")))
        assertNull(HuntEntityTool.pickupStop(DropPickup.noDrops(5)))
    }

    @Test
    fun onlyFastHelperMeleeAgainstWildTropicalFishGetsAStationaryWindow() {
        fun hunt(type: String, named: Boolean = false, helper: Boolean = true) =
            HuntEntityTool.meleeHunt(Identifier.parse(type), named, helper, 120)
        val fish = hunt("minecraft:tropical_fish")
        assertTrue(fish.inReachOnly)
        assertEquals(3_000L, fish.totalMs)
        val normal = hunt("cow")
        assertTrue(!normal.inReachOnly)
        assertEquals(120_000L, normal.totalMs)
        assertEquals(120, normal.leashBlocks)
        assertEquals(normal, hunt("tropical_fish", named = true))
        assertEquals(normal, hunt("tropical_fish", helper = false))
        for (type in listOf("cod", "salmon", "mod:tropical_fish", "player"))
            assertEquals(normal, hunt(type))
    }

    @Test
    fun fishStopsPreserveProgress() {
        val stop = requireNotNull(HuntEntityTool.fishStop("Target out of reach or out of sight", null))
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertTrue("dry ground" in stop.text)
        val partial = requireNotNull(HuntEntityTool.fishStop("Attack timed out", "Killed 1/2."))
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertTrue(partial.text.startsWith("Killed 1/2."))
    }

    @Test
    fun chooseTheRodOnlyForCriticalMeleeHuntsOfFoodFish() {
        for (type in listOf("salmon", "minecraft:cod", ":salmon", "Salmon")) {
            val result = requireNotNull(HuntEntityTool.fishingAlternative(type, true, false, 5.29f, true))
            assertEquals(ToolStatus.BLOCKED, result.status)
            assertTrue("fish(count=3)" in result.text && "shelter" in result.text)
        }
        for (type in listOf("mod:salmon", "cow", "zombie", "squid", "tropical_fish"))
            assertNull(HuntEntityTool.fishingAlternative(type, true, false, 5f, true))
        assertNull(HuntEntityTool.fishingAlternative("cod", true, false, 20f, true))
        assertNull(HuntEntityTool.fishingAlternative("cod", true, false, 5f, false))
        assertNull(HuntEntityTool.fishingAlternative("cod", false, false, 5f, true))
        assertNull(HuntEntityTool.fishingAlternative("cod", true, true, 5f, true))
    }

    @Test
    fun deepLivestockSearchExplainsHowToReachTheSurface() {
        val result = requireNotNull(HuntEntityTool.undergroundStop("minecraft:cow", -40, 65, null))
        assertEquals(ToolStatus.BLOCKED, result.status)
        assertEquals(ToolCodes.NOT_FOUND, result.code)
        assertTrue(result.text.contains("Y=-40") && result.text.contains("Y=65"))
        assertTrue(result.text.contains("goToYLevel"))
        assertEquals(result.text, result.blocker)
    }

    @Test
    fun keepsSearchingNearTheSurfaceAndForOtherTargets() {
        assertNull(HuntEntityTool.undergroundStop("cow", -40, -40, null))
        assertNull(HuntEntityTool.undergroundStop("pig", 16, 64, null))
        for (target in listOf("skeleton", "player", "CowFarmer", "mod:cow"))
            assertNull(HuntEntityTool.undergroundStop(target, -40, 65, null))
    }

    @Test
    fun keepsPreviousKillsAndPickupsWhenTheNextSearchWouldTunnel() {
        val progress = "Hunted chicken: killed 1/5. Picked up 1 feather."
        val result = requireNotNull(HuntEntityTool.undergroundStop("chicken", -25, 70, progress))
        assertEquals(ToolStatus.PARTIAL, result.status)
        assertTrue(result.text.startsWith(progress))
        assertTrue(result.text.contains("surface"))
    }

    @Test
    fun obtainChecksAlternativeLivestockBeforePassingAlongTheAscentAdvice() {
        val beef = AcquisitionRegistry.HUNT_SOURCES.getValue("beef")
        val leather = AcquisitionRegistry.HUNT_SOURCES.getValue("leather")
        val cow = requireNotNull(HuntEntityTool.undergroundStop("cow", -40, 65, null))
        val horse = requireNotNull(HuntEntityTool.undergroundStop("horse", -40, 65, null))
        assertEquals(cow.text, ObtainTool.huntSearchStop(beef, 1, cow))
        assertNull(ObtainTool.huntSearchStop(leather, 1, cow))
        assertEquals(horse.text, ObtainTool.huntSearchStop(leather, 2, horse))
        val ordinaryMiss = ToolResult.failed("No cow found", ToolCodes.NOT_FOUND)
        assertNull(ObtainTool.huntSearchStop(beef, 1, ordinaryMiss))
        assertTrue(ObtainTool.huntSearchStop(beef, 2, ordinaryMiss).orEmpty().contains("plains"))
    }
}
