package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.long
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
data class WorldPos(
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String = OVERWORLD
) {
    fun normalized(): WorldPos = copy(dimension = normalizeDimension(dimension))

    fun sameDimension(other: WorldPos): Boolean =
        normalizeDimension(dimension) == normalizeDimension(other.dimension)

    fun horizontalDist(other: WorldPos): Double =
        hypot((x - other.x).toDouble(), (z - other.z).toDouble())

    fun distSqr(other: WorldPos): Double {
        val dx = (x - other.x).toDouble()
        val dy = (y - other.y).toDouble()
        val dz = (z - other.z).toDouble()
        return dx * dx + dy * dy + dz * dz
    }

    fun dist3d(other: WorldPos): Double = sqrt(distSqr(other))

    fun compassToward(target: WorldPos): String {
        val dx = (target.x - x).toDouble()
        val dz = (target.z - z).toDouble()
        if (abs(dx) < 2.0 && abs(dz) < 2.0) return "here"
        // 0 = east (+X), 90 = south (+Z), -90 = north (-Z), +-180 = west (-X)
        val deg = Math.toDegrees(atan2(dz, dx))
        return when {
            deg >= -22.5 && deg < 22.5 -> "E"
            deg >= 22.5 && deg < 67.5 -> "SE"
            deg >= 67.5 && deg < 112.5 -> "S"
            deg >= 112.5 && deg < 157.5 -> "SW"
            deg >= 157.5 || deg < -157.5 -> "W"
            deg >= -157.5 && deg < -112.5 -> "NW"
            deg >= -112.5 && deg < -67.5 -> "N"
            else -> "NE"
        }
    }

    fun toNetherEquivalent(): WorldPos = WorldPos(x / 8, y.coerceIn(32, 120), z / 8, THE_NETHER)

    fun toOverworldEquivalent(): WorldPos = WorldPos(x * 8, 64, z * 8, OVERWORLD)

    fun shortText(includeDim: Boolean = false): String =
        if (includeDim) "($x, $y, $z) [$dimension]" else "($x, $y, $z)"

    fun storageKey(): String = "${normalizeDimension(dimension)}:$x,$y,$z"

    companion object {
        const val OVERWORLD = "overworld"
        const val THE_NETHER = "the_nether"
        const val THE_END = "the_end"

        fun normalizeDimension(raw: String?): String {
            val clean = raw?.trim()?.lowercase()?.removePrefix("minecraft:").orEmpty()
            return when (clean) {
                "", "overworld" -> OVERWORLD
                "nether", "the_nether" -> THE_NETHER
                "end", "the_end" -> THE_END
                else -> clean
            }
        }
    }
}

@Serializable
enum class MemoryGrade { TEMPORARY, PERMANENT }

@Serializable
enum class PlaceCategory(val wire: String) {
    HOME("home"),
    OUTPOST("outpost"),
    OLD_BASE("old_base"),
    MINE("mine"),
    FARM("farm"),
    PORTAL("portal"),
    VILLAGE("village"),
    STRUCTURE("structure"),
    PLAYER_BASE("player_base"),
    CHEST("chest"),
    WAYPOINT("waypoint");

    companion object {
        fun parse(raw: String?): PlaceCategory? {
            val clean = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            if (clean.isEmpty()) return null
            return when (clean) {
                "base", "home", "house" -> HOME
                "camp", "outpost", "hub" -> OUTPOST
                "old_base", "old_home", "previous_base" -> OLD_BASE
                "mine", "cave", "quarry" -> MINE
                "farm", "crops", "ranch" -> FARM
                "portal", "nether_portal", "end_portal" -> PORTAL
                "village", "villager", "trading" -> VILLAGE
                "structure", "fortress", "bastion", "stronghold", "monument", "dungeon", "spawner" -> STRUCTURE
                "player_base", "player_home", "other_base" -> PLAYER_BASE
                "chest", "storage", "stash" -> CHEST
                "waypoint", "poi", "spot", "location" -> WAYPOINT
                else -> entries.firstOrNull { it.wire == clean || it.name.equals(clean, ignoreCase = true) }
            }
        }

        fun inferFromName(name: String, blockType: String? = null): PlaceCategory {
            val n = name.trim().lowercase()
            val b = blockType?.trim()?.lowercase().orEmpty()
            return when {
                n == "home" || n == "base" || n == "main_base" || n.startsWith("home_") || n.endsWith("_home") -> HOME
                n.startsWith("old_") && ("base" in n || "home" in n) -> OLD_BASE
                "outpost" in n || "camp" in n || "hub" in n -> OUTPOST
                "portal" in n || b == "nether_portal" -> PORTAL
                "mine" in n || "cave" in n || "quarry" in n -> MINE
                "farm" in n || "crop" in n -> FARM
                "village" in n || "trader" in n -> VILLAGE
                "fortress" in n || "bastion" in n || "stronghold" in n || "spawner" in n || "monument" in n -> STRUCTURE
                "chest" in n || "storage" in n || "barrel" in b || "chest" in b -> CHEST
                else -> WAYPOINT
            }
        }
    }
}

@Serializable
enum class ContainerOwnership(val wire: String) {
    OWN("own"),
    SHARED("shared"),
    OTHER_PLAYER("other_player"),
    WORLD_LOOT("world_loot"),
    UNKNOWN("unknown");

    val isSafeForBotStorage: Boolean get() = this == OWN || this == SHARED
    val isOtherPlayerProperty: Boolean get() = this == OTHER_PLAYER

    companion object {
        fun parse(raw: String?): ContainerOwnership? {
            val clean = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (clean) {
                "own", "self", "mine", "bot" -> OWN
                "shared", "team", "base", "coop" -> SHARED
                "other", "other_player", "stranger", "player" -> OTHER_PLAYER
                "world", "world_loot", "loot", "village", "dungeon" -> WORLD_LOOT
                "unknown" -> UNKNOWN
                else -> entries.firstOrNull { it.wire == clean || it.name.equals(clean, ignoreCase = true) }
            }
        }
    }
}

@Serializable
enum class KnowledgeCategory(val wire: String) {
    FACT("fact"),
    WORLD("world"),
    BASE("base"),
    DANGER("danger"),
    PLAYER("player"),
    PLAN("plan"),
    RECIPE("recipe"),
    GENERAL("general");

    companion object {
        fun parse(raw: String?): KnowledgeCategory? {
            val clean = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

@Serializable
enum class RelocationPhase(val wire: String) {
    SCOUTING("scouting"),
    PACKING("packing"),
    HAULING("hauling"),
    SETTLING("settling"),
    COMPLETE("complete");

    companion object {
        fun parse(raw: String?): RelocationPhase? {
            val clean = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

@Serializable
data class PlaceMemory(
    val name: String,
    val pos: WorldPos,
    val category: PlaceCategory = PlaceCategory.WAYPOINT,
    val grade: MemoryGrade = MemoryGrade.PERMANENT,
    val description: String = "",
    val stations: Set<String> = emptySet(),
    val blockType: String? = null,
    val owner: String? = null,
    val updatedAtMs: Long = 0L
)

@Serializable
data class ContainerRecord(
    val pos: WorldPos,
    val blockType: String = "chest",
    val label: String = "",
    val ownership: ContainerOwnership = ContainerOwnership.UNKNOWN,
    val ownerName: String? = null,
    val items: Map<String, Int> = emptyMap(),
    val freeSlots: Int? = null,
    val recordedMs: Long = 0L
)

@Serializable
data class RespawnAnchor(
    val pos: WorldPos,
    val kind: String = "bed",
    val isAtHome: Boolean = false,
    val verifiedAtMs: Long = 0L,
    val uncertain: Boolean = false
)

@Serializable
data class BaseRelocation(
    val fromBase: String,
    val fromPos: WorldPos,
    val toBase: String = "",
    val toPos: WorldPos? = null,
    val phase: RelocationPhase = RelocationPhase.SCOUTING,
    val notes: String = "",
    val startedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

@Serializable
data class KnowledgeNote(
    val key: String,
    val value: String,
    val category: KnowledgeCategory = KnowledgeCategory.GENERAL,
    val grade: MemoryGrade = MemoryGrade.PERMANENT,
    val anchorPos: WorldPos? = null,
    val updatedAtMs: Long = 0L
)

// pure-kotlin world memory shared by client and server extension
class WorldMemory {
    private val places = LinkedHashMap<String, PlaceMemory>()
    private val notes = LinkedHashMap<String, KnowledgeNote>()
    private val containers = LinkedHashMap<String, ContainerRecord>()
    private val deaths = ArrayDeque<DeathRecord>()
    private var primaryHomeName: String? = null
    private var respawn: RespawnAnchor? = null
    private var relocation: BaseRelocation? = null

    val isEmpty: Boolean
        @Synchronized get() = places.isEmpty() && notes.isEmpty() && containers.isEmpty() && respawn == null && relocation == null

    @Synchronized
    fun rememberPlace(
        name: String,
        pos: WorldPos,
        category: PlaceCategory? = null,
        grade: MemoryGrade = MemoryGrade.PERMANENT,
        description: String = "",
        stations: Set<String> = emptySet(),
        blockType: String? = null,
        owner: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): PlaceMemory {
        val cleanName = name.trim()
        val normPos = pos.normalized()
        val existing = places[cleanName]
        val resolvedCategory = category ?: existing?.category ?: PlaceCategory.inferFromName(cleanName, blockType)
        val mergedStations = (existing?.stations.orEmpty() + stations.map { it.trim().lowercase() }.filter { it.isNotEmpty() }).toSet()
        val mergedDesc = description.trim().ifEmpty { existing?.description.orEmpty() }
        val resolvedOwner = owner?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.owner
        val record = PlaceMemory(
            name = cleanName,
            pos = normPos,
            category = resolvedCategory,
            grade = if (resolvedCategory in NON_EVICTABLE_CATEGORIES) MemoryGrade.PERMANENT else grade,
            description = mergedDesc.take(MAX_DESC_CHARS),
            stations = mergedStations,
            blockType = blockType?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.blockType,
            owner = resolvedOwner,
            updatedAtMs = nowMs
        )
        places[cleanName] = record
        if (resolvedCategory == PlaceCategory.HOME && primaryHomeName == null) {
            primaryHomeName = cleanName
        }
        return record
    }

    @Synchronized
    fun setHome(
        name: String = "home",
        pos: WorldPos,
        description: String = "",
        stations: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): PlaceMemory {
        val cleanName = name.trim().ifEmpty { "home" }
        val normPos = pos.normalized()
        val prev = home()
        if (prev != null && (!prev.pos.sameDimension(normPos) || prev.pos.horizontalDist(normPos) > 48.0)) {
            if (prev.name != cleanName) {
                places[prev.name] = prev.copy(category = PlaceCategory.OLD_BASE, updatedAtMs = nowMs)
            } else {
                val oldKey = uniqueOldBaseName()
                places[oldKey] = prev.copy(name = oldKey, category = PlaceCategory.OLD_BASE, updatedAtMs = nowMs)
            }
        }
        primaryHomeName = cleanName
        val saved = rememberPlace(
            name = cleanName,
            pos = normPos,
            category = PlaceCategory.HOME,
            grade = MemoryGrade.PERMANENT,
            description = description,
            stations = stations,
            owner = "self",
            nowMs = nowMs
        )
        respawn?.let { r ->
            respawn = r.copy(isAtHome = r.pos.sameDimension(normPos) && r.pos.horizontalDist(normPos) <= HOME_RADIUS)
        }
        return saved
    }

    @Synchronized
    fun noteStationNearHome(station: String, pos: WorldPos, nowMs: Long = System.currentTimeMillis()) {
        val h = home() ?: return
        val norm = pos.normalized()
        if (!h.pos.sameDimension(norm) || h.pos.horizontalDist(norm) > HOME_RADIUS) return
        val clean = station.trim().lowercase().removePrefix("minecraft:")
        if (clean.isEmpty() || clean in h.stations) return
        places[h.name] = h.copy(stations = h.stations + clean, updatedAtMs = nowMs)
    }

    @Synchronized
    fun home(): PlaceMemory? {
        primaryHomeName?.let { key ->
            places[key]?.takeIf { it.category == PlaceCategory.HOME }?.let { return it }
        }
        val found = places["home"]
            ?: places["base"]
            ?: places.values.firstOrNull { it.category == PlaceCategory.HOME }
        if (found != null) primaryHomeName = found.name
        return found
    }

    @Synchronized
    fun recallPlace(name: String): PlaceMemory? {
        val clean = name.trim()
        places[clean]?.let { return it }
        return places.entries.firstOrNull { it.key.equals(clean, ignoreCase = true) }?.value
    }

    @Synchronized
    fun placesByCategory(vararg categories: PlaceCategory): List<PlaceMemory> {
        val set = categories.toSet()
        return places.values.filter { it.category in set }
    }

    @Synchronized
    fun nearestPlace(pos: WorldPos, categories: Set<PlaceCategory>? = null, maxDist: Double = Double.MAX_VALUE): PlaceMemory? {
        val norm = pos.normalized()
        return places.values
            .asSequence()
            .filter { it.pos.sameDimension(norm) }
            .filter { categories == null || it.category in categories }
            .map { it to it.pos.horizontalDist(norm) }
            .filter { it.second <= maxDist }
            .minByOrNull { it.second }
            ?.first
    }

    @Synchronized
    fun allPlaces(): List<PlaceMemory> = places.values.toList()

    @Synchronized
    fun forgetPlace(name: String): Boolean {
        val key = places.keys.firstOrNull { it.equals(name.trim(), ignoreCase = true) } ?: return false
        places.remove(key)
        if (primaryHomeName.equals(key, ignoreCase = true)) primaryHomeName = null
        return true
    }

    @Synchronized
    fun recordContainer(
        pos: WorldPos,
        items: Map<String, Int>,
        blockType: String = "chest",
        ownership: ContainerOwnership? = null,
        ownerName: String? = null,
        label: String = "",
        freeSlots: Int? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ContainerRecord {
        val normPos = pos.normalized()
        val key = normPos.storageKey()
        val existing = containers[key]
        val normalizedItems = LinkedHashMap<String, Int>()
        items.forEach { (rawId, count) ->
            if (count > 0) {
                val id = normalizeItemId(rawId)
                if (id.isNotEmpty()) normalizedItems.merge(id, count, Int::plus)
            }
        }
        val inferredOwnership = ownership
            ?: existing?.ownership?.takeIf { it != ContainerOwnership.UNKNOWN }
            ?: inferContainerOwnership(normPos)
        val record = ContainerRecord(
            pos = normPos,
            blockType = blockType.trim().lowercase().removePrefix("minecraft:").ifEmpty { existing?.blockType ?: "chest" },
            label = label.trim().ifEmpty { existing?.label.orEmpty() },
            ownership = inferredOwnership,
            ownerName = ownerName?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.ownerName,
            items = normalizedItems,
            freeSlots = freeSlots ?: existing?.freeSlots,
            recordedMs = nowMs
        )
        containers[key] = record
        if (inferredOwnership.isSafeForBotStorage) {
            noteStationNearHome(record.blockType, normPos, nowMs)
        }
        return record
    }

    private fun inferContainerOwnership(pos: WorldPos): ContainerOwnership {
        val h = home()
        if (h != null && h.pos.sameDimension(pos) && h.pos.horizontalDist(pos) <= HOME_RADIUS) {
            return ContainerOwnership.OWN
        }
        val otherBase = places.values.firstOrNull {
            it.category == PlaceCategory.PLAYER_BASE && it.pos.sameDimension(pos) && it.pos.horizontalDist(pos) <= HOME_RADIUS
        }
        if (otherBase != null) return ContainerOwnership.OTHER_PLAYER
        val village = places.values.firstOrNull {
            (it.category == PlaceCategory.VILLAGE || it.category == PlaceCategory.STRUCTURE) &&
                it.pos.sameDimension(pos) && it.pos.horizontalDist(pos) <= HOME_RADIUS
        }
        if (village != null) return ContainerOwnership.WORLD_LOOT
        return ContainerOwnership.UNKNOWN
    }

    @Synchronized
    fun containerAt(pos: WorldPos): ContainerRecord? = containers[pos.normalized().storageKey()]

    @Synchronized
    fun forgetContainer(pos: WorldPos): Boolean = containers.remove(pos.normalized().storageKey()) != null

    @Synchronized
    fun allContainers(): List<ContainerRecord> = containers.values.toList()

    @Synchronized
    fun containersNear(pos: WorldPos, radius: Double = 48.0, includeOtherPlayers: Boolean = false): List<ContainerRecord> {
        val norm = pos.normalized()
        return containers.values
            .filter { c ->
                c.pos.sameDimension(norm) &&
                    c.pos.horizontalDist(norm) <= radius &&
                    (includeOtherPlayers || !c.ownership.isOtherPlayerProperty)
            }
            .sortedBy { it.pos.distSqr(norm) }
    }

    @Synchronized
    fun homeContainers(radius: Double = HOME_RADIUS): List<ContainerRecord> {
        val h = home() ?: return emptyList()
        return containersNear(h.pos, radius, includeOtherPlayers = false)
            .filter { it.ownership != ContainerOwnership.WORLD_LOOT }
    }

    @Synchronized
    fun findItemInContainers(
        itemQuery: String,
        near: WorldPos? = null,
        maxDist: Double = Double.MAX_VALUE,
        allowOtherPlayers: Boolean = false
    ): List<Pair<ContainerRecord, Int>> {
        val query = normalizeItemId(itemQuery)
        if (query.isEmpty()) return emptyList()
        val normNear = near?.normalized()
        return containers.values
            .asSequence()
            .filter { allowOtherPlayers || !it.ownership.isOtherPlayerProperty }
            .filter { normNear == null || (it.pos.sameDimension(normNear) && it.pos.horizontalDist(normNear) <= maxDist) }
            .mapNotNull { record ->
                val exact = record.items[query]
                val count = exact ?: record.items.entries
                    .filter { (k, _) -> k.contains(query, ignoreCase = true) }
                    .sumOf { it.value }
                if (count > 0) record to count else null
            }
            .sortedWith(
                compareBy<Pair<ContainerRecord, Int>> { !it.first.ownership.isSafeForBotStorage }
                    .thenBy { if (normNear != null) it.first.pos.distSqr(normNear) else 0.0 }
                    .thenByDescending { it.second }
            )
            .toList()
    }

    @Synchronized
    fun summarizeTrustedStorage(maxItems: Int = 8): String {
        val h = home()
        val list = if (h != null) {
            homeContainers().ifEmpty { containers.values.filter { it.ownership.isSafeForBotStorage } }
        } else {
            containers.values.filter { it.ownership.isSafeForBotStorage }
        }
        if (list.isEmpty()) return ""
        val totals = LinkedHashMap<String, Int>()
        var knownFree = 0
        var hasFreeInfo = false
        for (c in list) {
            c.items.forEach { (id, n) -> totals.merge(id, n, Int::plus) }
            c.freeSlots?.let {
                knownFree += it
                hasFreeInfo = true
            }
        }
        val scope = if (h != null) "Home storage" else "Stored chests"
        val freePart = if (hasFreeInfo) ", ~$knownFree free slots" else ""
        if (totals.isEmpty()) return "$scope (${list.size} container(s)$freePart): empty"
        val top = totals.entries.sortedByDescending { it.value }.take(maxItems)
            .joinToString(", ") { "${it.key} x${it.value}" }
        val more = if (totals.size > maxItems) " (+${totals.size - maxItems} more; use recall(item=...))" else ""
        return "$scope (${list.size} container(s)$freePart): $top$more"
    }

    @Synchronized
    fun setRespawn(pos: WorldPos, kind: String = "bed", nowMs: Long = System.currentTimeMillis()): RespawnAnchor {
        val norm = pos.normalized()
        val h = home()
        val atHome = h != null && h.pos.sameDimension(norm) && h.pos.horizontalDist(norm) <= HOME_RADIUS
        val anchor = RespawnAnchor(norm, kind.trim().lowercase().ifEmpty { "bed" }, atHome, nowMs, uncertain = false)
        respawn = anchor
        if (atHome) noteStationNearHome(anchor.kind, norm, nowMs)
        return anchor
    }

    @Synchronized
    fun markRespawnBroken(nowMs: Long = System.currentTimeMillis()) {
        respawn = respawn?.copy(uncertain = true, verifiedAtMs = nowMs)
    }

    @Synchronized
    fun clearRespawn() {
        respawn = null
    }

    @Synchronized
    fun respawnAnchor(): RespawnAnchor? = respawn

    @Synchronized
    fun startRelocation(
        fromBase: String? = null,
        fromPos: WorldPos? = null,
        toBase: String = "",
        toPos: WorldPos? = null,
        notes: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): BaseRelocation? {
        val sourcePlace = fromBase?.let(::recallPlace) ?: home()
        val resolvedFromPos = (fromPos ?: sourcePlace?.pos)?.normalized() ?: return null
        val resolvedFromName = fromBase?.trim()?.takeIf { it.isNotEmpty() } ?: sourcePlace?.name ?: "old_base"
        val phase = if (toPos != null) RelocationPhase.PACKING else RelocationPhase.SCOUTING
        val plan = BaseRelocation(
            fromBase = resolvedFromName,
            fromPos = resolvedFromPos,
            toBase = toBase.trim(),
            toPos = toPos?.normalized(),
            phase = phase,
            notes = notes.trim().take(MAX_DESC_CHARS),
            startedAtMs = nowMs,
            updatedAtMs = nowMs
        )
        relocation = plan
        return plan
    }

    @Synchronized
    fun updateRelocation(
        phase: RelocationPhase? = null,
        toBase: String? = null,
        toPos: WorldPos? = null,
        notes: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): BaseRelocation? {
        val cur = relocation ?: return null
        val updated = cur.copy(
            phase = phase ?: cur.phase,
            toBase = toBase?.trim()?.takeIf { it.isNotEmpty() } ?: cur.toBase,
            toPos = toPos?.normalized() ?: cur.toPos,
            notes = notes?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_DESC_CHARS) ?: cur.notes,
            updatedAtMs = nowMs
        )
        relocation = updated
        return updated
    }

    @Synchronized
    fun finishRelocation(promoteNewHome: Boolean = true, nowMs: Long = System.currentTimeMillis()): BaseRelocation? {
        val cur = relocation ?: return null
        if (promoteNewHome && cur.toPos != null) {
            val newName = cur.toBase.ifBlank { "home" }
            setHome(newName, cur.toPos, description = cur.notes, nowMs = nowMs)
        }
        val done = cur.copy(phase = RelocationPhase.COMPLETE, updatedAtMs = nowMs)
        relocation = null
        return done
    }

    @Synchronized
    fun cancelRelocation(): Boolean {
        val had = relocation != null
        relocation = null
        return had
    }

    @Synchronized
    fun activeRelocation(): BaseRelocation? = relocation?.takeIf { it.phase != RelocationPhase.COMPLETE }

    @Synchronized
    fun rememberNote(
        key: String,
        value: String,
        category: KnowledgeCategory = KnowledgeCategory.GENERAL,
        grade: MemoryGrade = MemoryGrade.PERMANENT,
        anchorPos: WorldPos? = null,
        nowMs: Long = System.currentTimeMillis()
    ): KnowledgeNote {
        val cleanKey = key.trim()
        val note = KnowledgeNote(
            key = cleanKey,
            value = value.trim().take(MAX_NOTE_CHARS),
            category = category,
            grade = grade,
            anchorPos = anchorPos?.normalized(),
            updatedAtMs = nowMs
        )
        notes[cleanKey] = note
        return note
    }

    @Synchronized
    fun recallNote(key: String): KnowledgeNote? {
        val clean = key.trim()
        notes[clean]?.let { return it }
        return notes.entries.firstOrNull { it.key.equals(clean, ignoreCase = true) }?.value
    }

    @Synchronized
    fun allNotes(): List<KnowledgeNote> = notes.values.toList()

    @Synchronized
    fun searchNotes(query: String, category: KnowledgeCategory? = null): List<KnowledgeNote> {
        val tokens = query.lowercase().split(TOKEN_SPLIT).filter { it.isNotBlank() }.distinct()
        return notes.values.filter { note ->
            (category == null || note.category == category) &&
                (tokens.isEmpty() || tokens.any { t ->
                    note.key.contains(t, ignoreCase = true) ||
                        note.value.contains(t, ignoreCase = true) ||
                        note.category.wire.contains(t, ignoreCase = true)
                })
        }
    }

    @Synchronized
    fun forgetNote(key: String): Boolean {
        val found = notes.keys.firstOrNull { it.equals(key.trim(), ignoreCase = true) } ?: return false
        notes.remove(found)
        return true
    }

    @Synchronized
    fun forget(name: String): Boolean {
        val p = forgetPlace(name)
        val n = forgetNote(name)
        return p || n
    }

    @Synchronized
    fun recordDeath(record: DeathRecord) {
        deaths.addLast(record)
        while (deaths.size > MAX_DEATHS) deaths.removeFirst()
    }

    @Synchronized
    fun recentDeaths(): List<DeathRecord> = deaths.toList()

    @Synchronized
    fun evictOutOfRange(currentPos: WorldPos, maxRange: Double = 64.0): Int {
        val norm = currentPos.normalized()
        val maxSq = maxRange * maxRange
        val stalePlaces = places.filterValues { p ->
            p.grade == MemoryGrade.TEMPORARY &&
                p.category !in NON_EVICTABLE_CATEGORIES &&
                (!p.pos.sameDimension(norm) || p.pos.distSqr(norm) > maxSq)
        }.keys.toList()
        stalePlaces.forEach { places.remove(it) }

        val staleNotes = notes.filterValues { n ->
            n.grade == MemoryGrade.TEMPORARY &&
                n.anchorPos?.let { !it.sameDimension(norm) || it.distSqr(norm) > maxSq } == true
        }.keys.toList()
        staleNotes.forEach { notes.remove(it) }

        return stalePlaces.size + staleNotes.size
    }

    @Synchronized
    fun clear() {
        places.clear()
        notes.clear()
        containers.clear()
        deaths.clear()
        primaryHomeName = null
        respawn = null
        relocation = null
    }

    @Synchronized
    fun toCompactText(currentPos: WorldPos? = null): String {
        val parts = mutableListOf<String>()
        val norm = currentPos?.normalized()
        if (places.isNotEmpty()) {
            val ordered = places.values.sortedWith(
                compareBy<PlaceMemory> { it.category != PlaceCategory.HOME }
                    .thenBy { it.category == PlaceCategory.WAYPOINT }
                    .thenBy { if (norm != null && it.pos.sameDimension(norm)) it.pos.horizontalDist(norm) else 10_000.0 }
            )
            val shown = ordered.take(8).joinToString(", ") { p ->
                val redundantTag = p.category == PlaceCategory.WAYPOINT ||
                    p.name.equals(p.category.wire, ignoreCase = true) ||
                    (p.category == PlaceCategory.HOME && p.name.equals("base", ignoreCase = true))
                val catTag = if (redundantTag) "" else "[${p.category.wire}]"
                val dimTag = if (norm != null && !p.pos.sameDimension(norm)) " ${p.pos.dimension}" else ""
                val distTag = if (norm != null && p.pos.sameDimension(norm)) " ~${p.pos.horizontalDist(norm).roundToInt()}m" else ""
                "${p.name}$catTag ${p.pos.shortText()}$dimTag$distTag"
            }
            val more = if (places.size > 8) " (+${places.size - 8} more; use recall())" else ""
            parts += "Waypoints: $shown$more"
        }
        if (notes.isNotEmpty()) {
            val shown = notes.values.take(6).joinToString("; ") { n ->
                val cat = if (n.category != KnowledgeCategory.GENERAL) "[${n.category.wire}] " else ""
                "$cat${n.key}=${n.value.replace('\n', ' ').take(60)}"
            }
            val more = if (notes.size > 6) " (+${notes.size - 6} more; use recall())" else ""
            parts += "Notes: $shown$more"
        }
        return parts.joinToString("\n")
    }

    @Synchronized
    fun toFullText(currentPos: WorldPos? = null): String {
        val norm = currentPos?.normalized()
        return buildString {
            home()?.let { h ->
                val stationsText = if (h.stations.isEmpty()) "" else " | stations: ${h.stations.sorted().joinToString()}"
                val desc = if (h.description.isBlank()) "" else " - ${h.description}"
                appendLine("Primary home: ${h.name} at ${h.pos.shortText(includeDim = true)}$stationsText$desc")
            }
            respawn?.let { r ->
                val state = when {
                    r.uncertain -> "uncertain/possibly broken"
                    r.isAtHome -> "at home"
                    else -> "away from home"
                }
                appendLine("Respawn anchor: ${r.kind} at ${r.pos.shortText(includeDim = true)} ($state)")
            }
            activeRelocation()?.let { rel ->
                val dest = rel.toPos?.shortText(includeDim = true) ?: "(scouting)"
                appendLine("Active base relocation: ${rel.fromBase} ${rel.fromPos.shortText(true)} -> ${rel.toBase.ifBlank { "new base" }} $dest [phase: ${rel.phase.wire}]")
            }
            if (places.isNotEmpty()) {
                appendLine("Saved places:")
                for (p in places.values) {
                    val temp = if (p.grade == MemoryGrade.TEMPORARY) " [temp]" else ""
                    val dist = if (norm != null && p.pos.sameDimension(norm)) " (~${p.pos.horizontalDist(norm).roundToInt()}m ${norm.compassToward(p.pos)})" else ""
                    val ownerPart = p.owner?.let { " owner=$it" }.orEmpty()
                    val descPart = if (p.description.isNotBlank()) " - ${p.description}" else ""
                    appendLine("  ${p.name} [${p.category.wire}]$temp: ${p.pos.shortText(includeDim = true)}$dist$ownerPart$descPart")
                }
            } else {
                appendLine("Saved places:\n  (none)")
            }
            if (containers.isNotEmpty()) {
                appendLine("Remembered containers:")
                for (c in containers.values.take(12)) {
                    val summary = if (c.items.isEmpty()) "empty" else c.items.entries.take(6).joinToString(", ") { "${it.key} x${it.value}" } +
                        if (c.items.size > 6) " (+${c.items.size - 6} more)" else ""
                    val free = c.freeSlots?.let { ", $it free slots" }.orEmpty()
                    val labelPart = if (c.label.isNotBlank()) " '${c.label}'" else ""
                    appendLine("  ${c.blockType}$labelPart [${c.ownership.wire}] at ${c.pos.shortText(includeDim = true)}$free: $summary")
                }
                if (containers.size > 12) appendLine("  (+${containers.size - 12} more containers; use recall(item=...) to search)")
            }
            if (notes.isNotEmpty()) {
                appendLine("World knowledge & notes:")
                for (n in notes.values) {
                    val temp = if (n.grade == MemoryGrade.TEMPORARY) " [temp]" else ""
                    appendLine("  [${n.category.wire}] ${n.key}$temp: ${n.value}")
                }
            } else {
                appendLine("World knowledge & notes:\n  (none)")
            }
        }.trimEnd()
    }

    @Synchronized
    fun toJson(): JsonObject = buildJsonObject {
        put("formatVersion", 2)
        primaryHomeName?.let { put("primaryHome", it) }
        putJsonObject("locations") {
            places.forEach { (name, p) ->
                putJsonObject(name) {
                    put("x", p.pos.x)
                    put("y", p.pos.y)
                    put("z", p.pos.z)
                    put("dimension", p.pos.dimension)
                    put("category", p.category.wire)
                    put("grade", p.grade.name)
                    if (p.description.isNotBlank()) put("description", p.description)
                    if (p.stations.isNotEmpty()) putJsonArray("stations") { p.stations.sorted().forEach { add(JsonPrimitive(it)) } }
                    p.blockType?.let { put("blockType", it) }
                    p.owner?.let { put("owner", it) }
                    if (p.updatedAtMs > 0L) put("updatedAtMs", p.updatedAtMs)
                }
            }
        }
        putJsonObject("notes") {
            notes.forEach { (key, n) ->
                putJsonObject(key) {
                    put("value", n.value)
                    put("category", n.category.wire)
                    put("grade", n.grade.name)
                    n.anchorPos?.let {
                        put("anchorX", it.x)
                        put("anchorY", it.y)
                        put("anchorZ", it.z)
                        put("anchorDimension", it.dimension)
                    }
                    if (n.updatedAtMs > 0L) put("updatedAtMs", n.updatedAtMs)
                }
            }
        }
        putJsonArray("containers") {
            containers.values.forEach { c ->
                add(FileJson.encodeToJsonElement(ContainerRecord.serializer(), c))
            }
        }
        respawn?.let { put("respawn", FileJson.encodeToJsonElement(RespawnAnchor.serializer(), it)) }
        relocation?.let { put("relocation", FileJson.encodeToJsonElement(BaseRelocation.serializer(), it)) }
        putJsonArray("deaths") { deaths.forEach { add(FileJson.encodeToJsonElement(DeathRecord.serializer(), it)) } }
    }

    // keeps reading legacy MemoryBank json alongside formatVersion 2
    @Synchronized
    fun loadFromJson(json: JsonObject) {
        clear()
        primaryHomeName = json.str("primaryHome")?.trim()?.takeIf { it.isNotEmpty() }

        json["locations"]?.jsonObject?.forEach { (name, elem) ->
            runCatching {
                when (elem) {
                    is JsonArray -> {
                        val pos = WorldPos(elem[0].jsonPrimitive.int, elem[1].jsonPrimitive.int, elem[2].jsonPrimitive.int)
                        places[name] = PlaceMemory(name, pos, PlaceCategory.inferFromName(name), MemoryGrade.PERMANENT)
                    }
                    is JsonObject -> {
                        val pos = WorldPos(
                            elem.int("x") ?: 0,
                            elem.int("y") ?: 0,
                            elem.int("z") ?: 0,
                            WorldPos.normalizeDimension(elem.str("dimension"))
                        )
                        val blockType = elem.str("blockType")
                        val category = PlaceCategory.parse(elem.str("category")) ?: PlaceCategory.inferFromName(name, blockType)
                        val stations = elem.arr("stations")
                            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.lowercase() }
                            ?.filter { it.isNotEmpty() }
                            ?.toSet()
                            .orEmpty()
                        places[name] = PlaceMemory(
                            name = name,
                            pos = pos,
                            category = category,
                            grade = parseGrade(elem.str("grade")),
                            description = elem.str("description").orEmpty(),
                            stations = stations,
                            blockType = blockType,
                            owner = elem.str("owner"),
                            updatedAtMs = elem.long("updatedAtMs") ?: 0L
                        )
                    }
                    else -> {}
                }
            }
        }

        json["notes"]?.jsonObject?.forEach { (key, elem) ->
            runCatching {
                when (elem) {
                    is JsonPrimitive -> {
                        notes[key] = KnowledgeNote(key, elem.content, KnowledgeCategory.GENERAL, MemoryGrade.PERMANENT)
                    }
                    is JsonObject -> {
                        val ax = elem.int("anchorX")
                        val ay = elem.int("anchorY")
                        val az = elem.int("anchorZ")
                        val anchor = if (ax != null && ay != null && az != null) {
                            WorldPos(ax, ay, az, WorldPos.normalizeDimension(elem.str("anchorDimension")))
                        } else null
                        notes[key] = KnowledgeNote(
                            key = key,
                            value = elem.str("value").orEmpty(),
                            category = KnowledgeCategory.parse(elem.str("category")) ?: KnowledgeCategory.GENERAL,
                            grade = parseGrade(elem.str("grade")),
                            anchorPos = anchor,
                            updatedAtMs = elem.long("updatedAtMs") ?: 0L
                        )
                    }
                    else -> {}
                }
            }
        }

        json.arr("containers")?.forEach { elem ->
            runCatching {
                val c = FileJson.decodeFromJsonElement(ContainerRecord.serializer(), elem)
                val norm = c.copy(pos = c.pos.normalized())
                containers[norm.pos.storageKey()] = norm
            }
        }

        json.obj("respawn")?.let { elem ->
            runCatching {
                val r = FileJson.decodeFromJsonElement(RespawnAnchor.serializer(), elem)
                respawn = r.copy(pos = r.pos.normalized())
            }
        }

        json.obj("relocation")?.let { elem ->
            runCatching {
                val rel = FileJson.decodeFromJsonElement(BaseRelocation.serializer(), elem)
                if (rel.phase != RelocationPhase.COMPLETE) {
                    relocation = rel.copy(fromPos = rel.fromPos.normalized(), toPos = rel.toPos?.normalized())
                }
            }
        }

        json.arr("deaths")?.forEach { elem ->
            runCatching { deaths.addLast(FileJson.decodeFromJsonElement(DeathRecord.serializer(), elem)) }
        }
        while (deaths.size > MAX_DEATHS) deaths.removeFirst()
    }

    // imports legacy ContainerMemory json without overwriting newer entries
    @Synchronized
    fun importLegacyContainers(json: JsonObject, defaultDimension: String = WorldPos.OVERWORLD) {
        for ((key, elem) in json) {
            runCatching {
                val (x, y, z) = key.split(",").map { it.trim().toInt() }
                val obj = elem.jsonObject
                val dim = WorldPos.normalizeDimension(obj.str("dimension") ?: defaultDimension)
                val pos = WorldPos(x, y, z, dim)
                if (pos.storageKey() in containers) return@runCatching
                val recorded = obj.long("recordedMs") ?: System.currentTimeMillis()
                val ownership = ContainerOwnership.parse(obj.str("ownership"))
                val counts = LinkedHashMap<String, Int>()
                obj.obj("counts")?.forEach { (id, countElem) ->
                    val n = (countElem as? JsonPrimitive)?.content?.toIntOrNull() ?: return@forEach
                    if (n > 0) counts[normalizeItemId(id)] = n
                }
                recordContainer(pos, counts, ownership = ownership, nowMs = recorded)
            }
        }
    }

    private fun uniqueOldBaseName(): String {
        if ("old_base" !in places) return "old_base"
        for (i in 2..99) {
            val candidate = "old_base_$i"
            if (candidate !in places) return candidate
        }
        return "old_base_prev"
    }

    private fun parseGrade(name: String?): MemoryGrade =
        name?.let { runCatching { MemoryGrade.valueOf(it) }.getOrNull() } ?: MemoryGrade.PERMANENT

    companion object {
        const val MAX_DEATHS = 10
        const val HOME_RADIUS = 48.0
        private const val MAX_DESC_CHARS = 180
        private const val MAX_NOTE_CHARS = 300
        private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{N}_:]+")
        private val NON_EVICTABLE_CATEGORIES = setOf(
            PlaceCategory.HOME,
            PlaceCategory.OUTPOST,
            PlaceCategory.OLD_BASE,
            PlaceCategory.PLAYER_BASE,
            PlaceCategory.PORTAL
        )

        fun normalizeItemId(raw: String): String {
            val trimmed = raw.trim().lowercase()
            return if (trimmed.startsWith("minecraft:")) trimmed.removePrefix("minecraft:") else trimmed
        }
    }
}
