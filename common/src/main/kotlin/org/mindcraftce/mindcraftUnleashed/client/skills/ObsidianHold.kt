package org.mindcraftce.mindcraftUnleashed.client.skills

// Client thread only. Allow the crosshair to settle once, then never reacquire a lost target.
internal class ObsidianHold(
    private val ready: () -> Boolean,
    private val aimed: () -> Boolean,
    private val begin: () -> Boolean,
) {
    private var primed = false
    var acquired = false
        private set

    fun start(): Boolean {
        if (active != null || !ready()) return false
        active = this
        return true
    }

    fun release() {
        if (active === this) active = null
    }

    fun running(): Boolean {
        if (active === this && !ready()) release()
        return active === this
    }

    companion object {
        private var active: ObsidianHold? = null

        @JvmStatic fun attack(manual: Boolean): Boolean {
            val hold = active ?: return manual
            if (manual) {
                hold.release()
                return true
            }
            if (!hold.running()) return false
            // After GUI use vanilla needs a released tick to clear its attack delay.
            if (!hold.primed) {
                hold.primed = true
                return false
            }
            if (!hold.aimed()) {
                if (hold.acquired) hold.release()
                return false
            }
            if (!hold.acquired && !hold.begin()) {
                hold.release()
                return false
            }
            hold.acquired = true
            return true
        }
    }
}
