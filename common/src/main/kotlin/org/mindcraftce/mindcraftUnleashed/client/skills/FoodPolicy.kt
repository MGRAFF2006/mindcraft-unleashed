package org.mindcraftce.mindcraftUnleashed.client.skills

// food tiers: normal/cooked -> raw -> last resort (starving only) -> golden apples (critical hp)
object FoodPolicy {
    data class Food(val slot: Int, val item: String, val nutrition: Int)

    const val STARVING = 6
    const val HUNGRY = 14
    const val REGEN_MIN = 18
    const val FULL_FOOD = 20
    const val CRITICAL_HEALTH = 6f

    private val NEVER = setOf("pufferfish", "poisonous_potato", "spider_eye", "chorus_fruit", "suspicious_stew")
    private val LAST_RESORT = setOf("chicken", "rotten_flesh")
    private val PRECIOUS = setOf("golden_apple", "enchanted_golden_apple")
    private val RAW = setOf("beef", "porkchop", "mutton", "rabbit", "cod", "salmon", "potato")

    fun isPrecious(item: String): Boolean = item in PRECIOUS

    fun choose(
        foods: List<Food>,
        foodLevel: Int,
        health: Float = 20f,
        maxHealth: Float = 20f,
    ): Int? {
        val critical = health <= CRITICAL_HEALTH
        if (foodLevel >= FULL_FOOD) {
            return if (critical) foods.firstOrNull { it.item in PRECIOUS }?.slot else null
        }
        val starving = foodLevel <= STARVING
        return foods
            .filter { it.item !in NEVER && (starving || it.item !in LAST_RESORT) }
            .minWithOrNull(compareBy<Food> { tier(it.item, critical) }.thenByDescending { it.nutrition })
            ?.slot
    }

    // MC stops natural regen under 18 food, fast healing needs 20 + saturation
    fun shouldEat(
        foodLevel: Int,
        health: Float,
        maxHealth: Float,
        hostileClose: Boolean,
        hasGoldenApple: Boolean = false,
    ): Boolean {
        if (health <= CRITICAL_HEALTH && hasGoldenApple) return true
        if (hostileClose) return false
        if (foodLevel < HUNGRY) return true
        return health < maxHealth - 1.5f && foodLevel < FULL_FOOD
    }

    fun needsMoreBites(foodLevel: Int, health: Float, maxHealth: Float): Boolean =
        if (health < maxHealth - 1.5f) foodLevel < FULL_FOOD else foodLevel < REGEN_MIN

    private fun tier(item: String, critical: Boolean) = when (item) {
        in PRECIOUS -> if (critical) -1 else 3
        in LAST_RESORT -> 2
        in RAW -> 1
        else -> 0
    }
}
