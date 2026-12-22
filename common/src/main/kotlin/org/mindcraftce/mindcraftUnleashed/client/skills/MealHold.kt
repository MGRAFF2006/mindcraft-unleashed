package org.mindcraftce.mindcraftUnleashed.client.skills

/** Client-thread ownership of the use key, only while a direct food action is running. */
internal class MealHold(private val press: (Boolean) -> Unit) {
    private var usingFood: (() -> Boolean)? = null

    fun start(using: () -> Boolean) {
        if (!using()) return
        usingFood = using
        press(true)
    }

    fun tick() {
        if (usingFood?.invoke() == false) release()
    }

    fun release() {
        if (usingFood == null) return
        usingFood = null
        press(false)
    }
}
