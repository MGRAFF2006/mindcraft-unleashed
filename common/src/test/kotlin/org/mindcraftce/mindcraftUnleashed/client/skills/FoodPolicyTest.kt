package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy.Food

class FoodPolicyTest {
    @Test
    fun lastResortFoodOnlyWhenStarving() {
        val inv = listOf(Food(3, "chicken", 2), Food(4, "rotten_flesh", 4))
        assertNull(FoodPolicy.choose(inv, foodLevel = 12))
        assertEquals(4, FoodPolicy.choose(inv, foodLevel = 5))
    }

    @Test
    fun cookedBeforeRawBeforeGoldenApple() {
        val inv = listOf(Food(0, "beef", 3), Food(1, "cooked_chicken", 6), Food(2, "bread", 5), Food(3, "golden_apple", 4))
        assertEquals(1, FoodPolicy.choose(inv, 10))
        assertEquals(0, FoodPolicy.choose(inv.filter { it.slot != 1 && it.slot != 2 }, 10))
        assertEquals(3, FoodPolicy.choose(listOf(Food(3, "golden_apple", 4)), 10))
    }

    @Test
    fun goldenApplePromotedAtCriticalHealth() {
        val inv = listOf(Food(1, "cooked_beef", 8), Food(3, "golden_apple", 4))
        assertEquals(3, FoodPolicy.choose(inv, foodLevel = 16, health = 5f))
        assertEquals(3, FoodPolicy.choose(inv, foodLevel = 20, health = 5f))
        assertNull(FoodPolicy.choose(inv, foodLevel = 20, health = 16f))
    }

    @Test
    fun eatsBetween14And19WhenInjured() {
        assertTrue(FoodPolicy.shouldEat(foodLevel = 16, health = 12f, maxHealth = 20f, hostileClose = false))
        assertFalse(FoodPolicy.shouldEat(foodLevel = 16, health = 20f, maxHealth = 20f, hostileClose = false))
        assertFalse(FoodPolicy.shouldEat(foodLevel = 12, health = 12f, maxHealth = 20f, hostileClose = true))
        assertTrue(FoodPolicy.shouldEat(foodLevel = 20, health = 5f, maxHealth = 20f, hostileClose = true, hasGoldenApple = true))
        assertTrue(FoodPolicy.needsMoreBites(foodLevel = 18, health = 14f, maxHealth = 20f))
        assertFalse(FoodPolicy.needsMoreBites(foodLevel = 18, health = 20f, maxHealth = 20f))
    }

    @Test
    fun harmfulFoodNeverPicked() {
        val inv = listOf(Food(0, "pufferfish", 1), Food(1, "spider_eye", 2), Food(2, "poisonous_potato", 2), Food(3, "chorus_fruit", 4))
        assertNull(FoodPolicy.choose(inv, 1))
    }
}
