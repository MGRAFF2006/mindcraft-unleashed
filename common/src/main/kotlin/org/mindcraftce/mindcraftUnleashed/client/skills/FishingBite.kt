package org.mindcraftce.mindcraftUnleashed.client.skills

// detects bites from bobber y velocity (FishingHook kicks dy to -0.24..-0.4)
// waits settleMs in water first to ignore the landing splash
internal class FishingBite(private val settleMs: Long = SETTLE_MS, private val biteDy: Double = BITE_DY) {
    private var wetSince: Long? = null

    var landed = false
        private set

    fun sample(atMs: Long, inWater: Boolean, dy: Double): Boolean {
        if (!inWater) {
            wetSince = null
            return false
        }
        landed = true
        val since = wetSince ?: atMs
        if (wetSince == null) wetSince = since
        return atMs - since >= settleMs && dy <= biteDy
    }

    companion object {
        const val SETTLE_MS = 1_000L
        const val BITE_DY = -0.15
    }
}
