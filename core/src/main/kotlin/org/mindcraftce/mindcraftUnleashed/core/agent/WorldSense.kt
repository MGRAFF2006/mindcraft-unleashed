package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness
import kotlin.math.roundToInt

enum class InventoryPressure(val label: String) {
    OK("ok"),
    CROWDED("crowded"),
    FULL("almost full")
}

data class WorldSenseInput(
    val pos: WorldPos,
    val timeOfDay: Long = -1L,
    val biome: String = "",
    val openSky: Boolean = true,
    val isThundering: Boolean = false,
    val isSafeMode: Boolean = false,
    val health: Double = 20.0,
    val maxHealth: Double = 20.0,
    val foodLevel: Int = 20,
    val usedSlots: Int = 0,
    val totalSlots: Int = 36,
    val items: List<InventoryItemSummary> = emptyList(),
    val memory: WorldMemory = WorldMemory(),
    val playstyle: Playstyle = Playstyle.CHILL,
    val playstylePreference: PlaystylePreference = PlaystylePreference.AUTO,
    val playstyleReason: String = "",
    val proactiveness: Proactiveness = Proactiveness.BALANCED,
    val activeGoal: String? = null
)

data class WorldAssessment(
    val playstyle: Playstyle,
    val playstylePreference: PlaystylePreference,
    val playstyleReason: String,
    val proactiveness: Proactiveness,
    val usedSlots: Int,
    val totalSlots: Int,
    val freeSlots: Int,
    val inventoryPressure: InventoryPressure,
    val home: PlaceMemory?,
    val atHome: Boolean,
    val distanceToHome: Int?,
    val directionToHome: String?,
    val returnPlan: String,
    val respawnSummary: String,
    val respawnRisk: String?,
    val storageSummary: String,
    val tripKit: TripKitStatus,
    val relocationSummary: String?,
    val advisories: List<String>
)

object WorldSense {
    private const val AT_HOME_RADIUS = 36.0
    private const val FAR_FROM_HOME = 220
    private const val VERY_FAR_FROM_HOME = 500
    private const val DUSK_START = 11_000L
    private const val NIGHT_END = 23_000L

    fun assess(input: WorldSenseInput): WorldAssessment {
        val pos = input.pos.normalized()
        val totalSlots = input.totalSlots.coerceAtLeast(1)
        val usedSlots = input.usedSlots.coerceIn(0, totalSlots)
        val freeSlots = (totalSlots - usedSlots).coerceAtLeast(0)
        val fillRatio = usedSlots.toDouble() / totalSlots.toDouble()
        val pressure = when {
            freeSlots <= 3 || fillRatio >= 0.90 -> InventoryPressure.FULL
            freeSlots <= 9 || fillRatio >= 0.72 -> InventoryPressure.CROWDED
            else -> InventoryPressure.OK
        }

        val home = input.memory.home()
        val sameDimHome = home != null && home.pos.sameDimension(pos)
        val distHome = if (sameDimHome) home.pos.horizontalDist(pos).roundToInt() else null
        val dirHome = if (sameDimHome) pos.compassToward(home.pos) else null
        val atHome = distHome != null && distHome <= AT_HOME_RADIUS

        val returnPlan = buildReturnPlan(pos, home, atHome, distHome, dirHome, input.memory)
        val (respawnSummary, respawnRisk) = assessRespawn(pos, home, input.memory, input.playstyle, input.isSafeMode)
        val storageSummary = input.memory.summarizeTrustedStorage()
        val tripKit = LoadoutPolicy.evaluateTripKit(input.items, usedSlots, totalSlots, input.playstyle, input.isSafeMode)
        val relocationSummary = buildRelocationSummary(input.memory, freeSlots)

        val advisories = buildAdvisories(
            input = input,
            pos = pos,
            freeSlots = freeSlots,
            pressure = pressure,
            home = home,
            atHome = atHome,
            distHome = distHome,
            respawnRisk = respawnRisk,
            tripKit = tripKit,
            relocationSummary = relocationSummary
        )

        return WorldAssessment(
            playstyle = input.playstyle,
            playstylePreference = input.playstylePreference,
            playstyleReason = input.playstyleReason,
            proactiveness = input.proactiveness,
            usedSlots = usedSlots,
            totalSlots = totalSlots,
            freeSlots = freeSlots,
            inventoryPressure = pressure,
            home = home,
            atHome = atHome,
            distanceToHome = distHome,
            directionToHome = dirHome,
            returnPlan = returnPlan,
            respawnSummary = respawnSummary,
            respawnRisk = respawnRisk,
            storageSummary = storageSummary,
            tripKit = tripKit,
            relocationSummary = relocationSummary,
            advisories = advisories
        )
    }

    private fun buildReturnPlan(
        pos: WorldPos,
        home: PlaceMemory?,
        atHome: Boolean,
        distHome: Int?,
        dirHome: String?,
        memory: WorldMemory
    ): String {
        if (home == null) return "none (no home base saved)"
        if (atHome) return "at home '${home.name}' ${home.pos.shortText()}"
        if (distHome != null && dirHome != null) {
            return when {
                distHome <= FAR_FROM_HOME -> "walk ~${distHome}m $dirHome to '${home.name}' ${home.pos.shortText()}"
                distHome <= VERY_FAR_FROM_HOME -> "long walk ~${distHome}m $dirHome to '${home.name}' ${home.pos.shortText()} (pack food / travel in legs)"
                else -> {
                    val netherEq = home.pos.toNetherEquivalent()
                    val shortcut = if (pos.dimension == WorldPos.OVERWORLD) " or Nether shortcut toward (${netherEq.x}, ${netherEq.z})" else ""
                    "very far (~${distHome}m $dirHome) from '${home.name}' ${home.pos.shortText()}: walk in legs, elytra$shortcut"
                }
            }
        }
        val portal = memory.nearestPlace(pos, setOf(PlaceCategory.PORTAL))
        val portalText = portal?.let {
            val d = pos.horizontalDist(it.pos).roundToInt()
            "via portal '${it.name}' ${it.pos.shortText()} (~${d}m ${pos.compassToward(it.pos)})"
        } ?: "find or build a return portal first"
        return "in ${pos.dimension} (home '${home.name}' is in ${home.pos.dimension} ${home.pos.shortText()}), $portalText"
    }

    private fun assessRespawn(
        pos: WorldPos,
        home: PlaceMemory?,
        memory: WorldMemory,
        playstyle: Playstyle,
        isSafeMode: Boolean
    ): Pair<String, String?> {
        val anchor = memory.respawnAnchor()
        if (anchor == null) {
            val risk = if (!isSafeMode && playstyle != Playstyle.AGGRESSIVE) {
                "no respawn bed recorded (dying sends you to world spawn)"
            } else null
            return "not set / world spawn" to risk
        }
        if (anchor.uncertain) {
            return "${anchor.kind} at ${anchor.pos.shortText(true)} (possibly broken/unverified)" to
                "respawn bed may be missing; sleep at home to re-anchor"
        }
        if (anchor.isAtHome) {
            val far = !anchor.pos.sameDimension(pos) || anchor.pos.horizontalDist(pos) > 96.0
            val risk = if (far && playstyle != Playstyle.AGGRESSIVE) {
                "respawn is at home; sleeping in a roadside bed and breaking it resets respawn to world spawn"
            } else null
            return "${anchor.kind} at home ${anchor.pos.shortText()}" to risk
        }
        val risk = if (home != null && playstyle == Playstyle.CHILL) {
            "respawn is at ${anchor.pos.shortText()}, not at home '${home.name}'"
        } else null
        return "${anchor.kind} at ${anchor.pos.shortText(includeDim = !anchor.pos.sameDimension(pos))} (field/outpost)" to risk
    }

    private fun buildRelocationSummary(memory: WorldMemory, freeSlots: Int): String? {
        val rel = memory.activeRelocation() ?: return null
        val oldContainers = memory.containersNear(rel.fromPos, WorldMemory.HOME_RADIUS, includeOtherPlayers = false)
            .filter { it.items.isNotEmpty() }
        val storedTotals = LinkedHashMap<String, Int>()
        oldContainers.forEach { c -> c.items.forEach { (id, n) -> storedTotals.merge(id, n, Int::plus) } }
        val est = LoadoutPolicy.estimateRelocationTrips(storedTotals, freeSlots.coerceAtLeast(18))
        val dest = rel.toPos?.shortText(true) ?: "(scouting destination)"
        val cargo = if (est.totalStacks > 0) " | ~${est.totalStacks} stacks left in ${oldContainers.size} chest(s) (~${est.estimatedTrips} trip(s))" else ""
        val notePart = if (rel.notes.isNotBlank()) " | ${rel.notes}" else ""
        return "Relocating '${rel.fromBase}' ${rel.fromPos.shortText()} -> '${rel.toBase.ifBlank { "new base" }}' $dest [${rel.phase.wire}]$cargo$notePart"
    }

    private fun buildAdvisories(
        input: WorldSenseInput,
        pos: WorldPos,
        freeSlots: Int,
        pressure: InventoryPressure,
        home: PlaceMemory?,
        atHome: Boolean,
        distHome: Int?,
        respawnRisk: String?,
        tripKit: TripKitStatus,
        relocationSummary: String?
    ): List<String> {
        val notes = mutableListOf<String>()
        val isDuskOrNight = input.timeOfDay >= 0L && (
            input.isThundering || (Math.floorMod(input.timeOfDay, 24_000L) in DUSK_START until NIGHT_END)
        )

        when (pressure) {
            InventoryPressure.FULL -> {
                notes += when {
                    input.playstyle == Playstyle.AGGRESSIVE ->
                        "Bags nearly full (${input.usedSlots}/${input.totalSlots}, $freeSlots free): drop clutter (drop junk=true) so pickups aren't lost."
                    atHome ->
                        "Bags nearly full (${input.usedSlots}/${input.totalSlots}) at home: stash loot in your chests (container action=stash)."
                    home != null ->
                        "Bags nearly full (${input.usedSlots}/${input.totalSlots}) away from home: head back and bank loot, or use a shulker/ender chest."
                    else ->
                        "Bags nearly full (${input.usedSlots}/${input.totalSlots}) and no home chests: place a chest for a camp, or drop clutter."
                }
            }
            InventoryPressure.CROWDED -> {
                if (input.playstyle == Playstyle.CHILL && atHome && input.proactiveness != Proactiveness.PASSIVE) {
                    val stashable = LoadoutPolicy.computeStashPlan(input.items, StashMode.EXCESS)
                    if (stashable.size >= 3) {
                        notes += "At home with crowded bags (${input.usedSlots}/${input.totalSlots}) : stash the ${stashable.size} spare item types."
                    }
                }
            }
            InventoryPressure.OK -> {}
        }

        if (relocationSummary != null && input.playstyle != Playstyle.AGGRESSIVE) {
            notes += "Base move in progress: keep hauling chest cargo before leaving the old base."
        }

        if (!input.isSafeMode) {
            if (tripKit.lowDurabilityGear.isNotEmpty()) {
                notes += "Gear nearly broken: ${tripKit.lowDurabilityGear.joinToString()} ; craft spares or repair soon."
            }
            if (tripKit.foodCount < 5) {
                notes += "Low food (${tripKit.foodCount} items): gather or cook some before long trips or fights."
            }
            if (isDuskOrNight && input.openSky && pos.dimension == WorldPos.OVERWORLD && distHome != null && distHome > 96 && !tripKit.hasBed) {
                notes += "Getting dark ${distHome}m from home with no bed: find shelter or head back."
            }
        }

        if (input.proactiveness != Proactiveness.PASSIVE && input.playstyle != Playstyle.AGGRESSIVE) {
            if (home == null && input.playstyle == Playstyle.CHILL && input.proactiveness.anticipatesUpkeep && !input.isSafeMode) {
                notes += "No home base yet: pick a flat spot near wood and water, place a bed, stations and a chest, then basePlan(setHome)."
            } else if (respawnRisk != null && notes.size < MAX_ADVISORIES) {
                notes += respawnRisk.replaceFirstChar { it.uppercase() } + "."
            }
        }

        return notes.take(MAX_ADVISORIES)
    }

    fun formatBrainSection(a: WorldAssessment): String = buildString {
        appendLine("=== WORLD SENSE ===")
        val prefTag = if (a.playstylePreference == PlaystylePreference.AUTO) "auto" else "pinned:${a.playstylePreference.wire}"
        val reasonTag = if (a.playstyleReason.isNotBlank()) ": ${a.playstyleReason}" else ""
        appendLine("Posture: ${a.playstyle.label} ($prefTag)$reasonTag | Proactiveness: ${a.proactiveness.wire}")
        appendLine("Bags: ${a.usedSlots}/${a.totalSlots} slots used (${a.freeSlots} free, ${a.inventoryPressure.label}) | Kit: food=${a.tripKit.foodCount}, torches=${a.tripKit.torchCount}, blocks=${a.tripKit.scaffoldBlocks}, bed=${if (a.tripKit.hasBed) "yes" else "no"}${if (a.tripKit.hasPortableStorage) ", portable-storage=yes" else ""}")
        appendLine("Home & Return: ${a.returnPlan} | Respawn: ${a.respawnSummary}")
        if (a.storageSummary.isNotBlank()) {
            appendLine(a.storageSummary)
        }
        a.relocationSummary?.let { appendLine("Relocation: $it") }
        if (a.advisories.isNotEmpty()) {
            appendLine("Sense check:")
            a.advisories.forEach { appendLine("  - $it") }
        }
    }.trim()

    fun formatTaskSummary(a: WorldAssessment): String = buildString {
        append("World sense: posture=${a.playstyle.wire}, bags=${a.usedSlots}/${a.totalSlots} (${a.freeSlots} free), ")
        append("return=${a.returnPlan}, respawn=${a.respawnSummary}")
        if (a.relocationSummary != null) {
            append("\nRelocation: ${a.relocationSummary}")
        }
        if (a.advisories.isNotEmpty()) {
            append("\nWatch: ${a.advisories.take(2).joinToString(" | ")}")
        }
    }

    private const val MAX_ADVISORIES = 4
}
