package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlin.math.hypot

internal object Threats {
    const val RADIUS = 10.0
    const val RANGED_RADIUS = 16.0
    const val CREEPER_BACK_OFF = 4.0

    data class Seen(
        val type: String,
        val distance: Double,
        val fusing: Boolean = false,
        val aggressive: Boolean = false,
        val baby: Boolean = false,
    )

    sealed interface Response {
        data class Fight(val target: Int) : Response
        data class Flee(val from: Int, val reason: String) : Response
        data object Ignore : Response
    }

    private val WEIGHTS = mapOf(
        "zombie" to 1.0, "husk" to 1.0, "drowned" to 1.2, "zombie_villager" to 1.0,
        "skeleton" to 1.5, "stray" to 1.5, "bogged" to 1.5, "spider" to 1.2, "cave_spider" to 1.5,
        "creeper" to 2.5, "witch" to 2.5, "slime" to 1.0, "magma_cube" to 1.2, "phantom" to 1.0,
        "pillager" to 1.5, "vindicator" to 2.5, "evoker" to 3.0, "vex" to 1.5, "ravager" to 6.0,
        "wither_skeleton" to 2.5, "blaze" to 2.0, "ghast" to 2.0, "piglin_brute" to 4.0, "hoglin" to 3.0,
        "zoglin" to 3.0, "guardian" to 2.0, "elder_guardian" to 6.0, "breeze" to 2.0, "silverfish" to 0.5,
        "endermite" to 0.5, "shulker" to 1.5, "enderman" to 3.0, "zombified_piglin" to 1.5, "piglin" to 1.5,
        "warden" to 100.0, "creaking" to 100.0,
    )

    private val NEUTRAL = setOf("enderman", "zombified_piglin", "piglin")

    private val RANGED = setOf("skeleton", "stray", "bogged", "pillager", "blaze", "ghast", "witch", "breeze", "shulker")

    private val UNBEATABLE = setOf("warden", "creaking", "ravager", "elder_guardian")

    private val BABY_FAST = setOf("zombie", "husk", "drowned", "zombie_villager", "zombified_piglin", "piglin")

    fun weight(type: String): Double = WEIGHTS[type] ?: 1.0

    fun weight(seen: Seen): Double =
        if (seen.baby && seen.type in BABY_FAST) weight(seen.type) * 1.8 else weight(seen.type)

    fun isRanged(type: String): Boolean = type in RANGED

    fun threatens(s: Seen): Boolean = s.type !in NEUTRAL || s.aggressive

    fun inRange(s: Seen): Boolean {
        val limit = if (s.aggressive && isRanged(s.type)) RANGED_RADIUS else RADIUS
        return s.distance <= limit
    }

    // A healthy helper can keep one ordinary zombie at arm's length before it has a tool.
    // Count the entire scan, including enemies outside the usual melee assessment radius.
    fun canCounterUnarmed(seen: List<Seen>, health: Float, food: Int, hard: Boolean): Boolean {
        val mob = seen.singleOrNull() ?: return false
        return mob.type == "zombie" && !mob.baby && mob.distance <= 8.0 &&
            !hard && health >= 16f && food >= FoodPolicy.REGEN_MIN
    }

    fun assess(
        seen: List<Seen>,
        health: Float,
        armed: Boolean,
        weaponScore: Int = if (armed) 304 else 0,
        armor: Int = 0,
        hasShield: Boolean = false,
    ): Response {
        val threats = seen.withIndex().filter { inRange(it.value) && threatens(it.value) }
        if (threats.isEmpty()) return Response.Ignore
        val nearest = threats.minBy { it.value.distance }
        threats.firstOrNull { it.value.type in UNBEATABLE }
            ?.let { return Response.Flee(it.index, "a ${it.value.type} is too strong to fight") }
        threats.firstOrNull { it.value.type == "creeper" && (it.value.fusing || it.value.distance <= CREEPER_BACK_OFF) }
            ?.let { return Response.Flee(it.index, "a creeper is within ${CREEPER_BACK_OFF.toInt()} blocks") }
        if (health <= 6f) return Response.Flee(nearest.index, "health is low (${health.toInt()})")

        val effectiveWeapon = if (armed) maxOf(weaponScore, 201) else weaponScore
        val baseWeapon = when {
            effectiveWeapon >= 304 || effectiveWeapon in 204..299 -> 4.2
            effectiveWeapon >= 303 || effectiveWeapon in 203..299 -> 3.5
            effectiveWeapon >= 100 -> 2.5
            effectiveWeapon > 0 -> 1.3
            else -> 0.85
        }
        val armorFactor = 1.0 + (armor.coerceIn(0, 20) / 20.0) * 1.25
        val shieldBonus = if (hasShield) 0.6 else 0.0
        val capacity = (baseWeapon * armorFactor + shieldBonus) * (health / 20f).coerceIn(0f, 1f)
        val score = threats.sumOf { weight(it.value) }

        if (effectiveWeapon == 0 && score > capacity) {
            val noun = if (threats.size == 1) "hostile" else "hostiles"
            return Response.Flee(nearest.index, "unarmed against ${threats.size} $noun")
        }
        if (score > capacity && threats.size > 1) return Response.Flee(nearest.index, "${threats.size} hostiles at once")
        if (score > capacity && health <= 10f) return Response.Flee(nearest.index, "health is low (${health.toInt()})")
        if (score > capacity * 1.35) return Response.Flee(nearest.index, "outmatched by ${nearest.value.type}")

        val target = threats.minBy { it.value.distance - if (it.value.baby && it.value.distance <= 4.0) 1.5 else 0.0 }
        return Response.Fight(target.index)
    }

    // unit vector away from all hostiles, closer ones count more
    fun fleeVector(offsets: List<Pair<Double, Double>>): Pair<Double, Double>? {
        if (offsets.isEmpty()) return null
        var fx = 0.0
        var fz = 0.0
        for ((dx, dz) in offsets) {
            val distSq = (dx * dx + dz * dz).coerceAtLeast(0.25)
            val inv = 1.0 / distSq
            fx -= dx * inv
            fz -= dz * inv
        }
        val len = hypot(fx, fz)
        if (len < 1e-4) {
            val (dx, dz) = offsets.minBy { it.first * it.first + it.second * it.second }
            val fallbackLen = hypot(dx, dz)
            if (fallbackLen < 1e-4) return null
            return (-dx / fallbackLen) to (-dz / fallbackLen)
        }
        return (fx / len) to (fz / len)
    }

    // false if running to the safe spot would take us into the mobs
    fun safeSpotAligned(spotDx: Double, spotDz: Double, fleeDx: Double, fleeDz: Double): Boolean {
        val spotLen = hypot(spotDx, spotDz)
        val fleeLen = hypot(fleeDx, fleeDz)
        if (spotLen < 1e-4 || fleeLen < 1e-4) return false
        val dot = (spotDx * fleeDx + spotDz * fleeDz) / (spotLen * fleeLen)
        return dot >= -0.2
    }

    private val TIERS = mapOf("netherite" to 6, "diamond" to 5, "iron" to 4, "copper" to 3, "stone" to 3, "golden" to 2, "wooden" to 1)

    fun weaponScore(itemPath: String): Int {
        val tier = TIERS[itemPath.substringBefore('_')] ?: 1
        return when {
            itemPath.endsWith("_sword") -> 300 + tier
            itemPath.endsWith("_axe") -> 200 + tier
            itemPath == "trident" || itemPath == "mace" || itemPath.endsWith("_spear") -> 100 + tier
            itemPath.endsWith("_pickaxe") -> 50 + tier
            itemPath.endsWith("_shovel") -> 40 + tier
            else -> 0
        }
    }
}
