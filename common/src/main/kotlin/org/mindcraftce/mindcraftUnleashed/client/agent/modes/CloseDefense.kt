package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats

internal object CloseDefense {
    private val melee = setOf("zombie", "husk", "drowned", "zombie_villager", "spider", "slime")
    private val archers = setOf("skeleton", "stray", "bogged")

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
                return Threats.Response.Fight(closest)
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
