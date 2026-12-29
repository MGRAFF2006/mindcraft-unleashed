package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats

internal object CloseDefense {
    private val melee = setOf("zombie", "husk", "drowned", "zombie_villager", "spider", "slime")
    private val archers = setOf("skeleton", "stray", "bogged")

    // An equipped helper can finish the immediate threat while slower melee backup is distant.
    // Always count ranged attackers, creepers and fast babies, and keep the full unarmed scan.
    fun relevant(mob: Threats.Seen, weapon: Int, armor: Int, health: Float): Boolean {
        if (!Threats.threatens(mob)) return false
        if (weapon < 200 || mob.baby || mob.type == "creeper" || Threats.isRanged(mob.type)) return true
        if (!Threats.inRange(mob)) return false
        val equipped = weapon >= 204
        return !equipped || armor < 8 || health < 16f || mob.distance <= 6.0 ||
            mob.type !in setOf("zombie", "husk", "zombie_villager")
    }

    // A close counter never grants permission to follow a mob or to start a hunt.
    fun decide(
        seen: List<Threats.Seen>, health: Float, food: Int, weapon: Int, hard: Boolean,
        safe: Boolean, armoredOrArmed: Boolean, inReach: Boolean, paused: Boolean,
    ): Threats.Response {
        val closest = seen.indices.minByOrNull { seen[it].distance } ?: return Threats.Response.Ignore
        val mob = seen[closest]
        fun flee(reason: String) = Threats.Response.Flee(closest, reason)
        if (seen.size != 1) return flee("multiple hostiles nearby")
        if (paused) return flee("automatic attacks paused")
        if (!safe || mob.baby || health < 12f || food <= FoodPolicy.STARVING) return flee("unsafe close fight")
        if (weapon < 200) {
            if (!armoredOrArmed && Threats.canCounterUnarmed(seen, health, food, hard))
                return if (mob.distance <= 4.5) Threats.Response.Fight(closest) else Threats.Response.Ignore
            return flee("no suitable weapon against ${mob.type}")
        }
        if (hard && health < 16f) return flee("low health on hard difficulty")
        if (mob.type in archers) {
            if (!inReach) return flee("archer outside melee reach")
        } else if (mob.type !in melee || armoredOrArmed) {
            return flee("dangerous ${mob.type}")
        }
        if (!inReach && mob.distance > 4.5) return Threats.Response.Ignore
        return Threats.Response.Fight(closest)
    }
}
