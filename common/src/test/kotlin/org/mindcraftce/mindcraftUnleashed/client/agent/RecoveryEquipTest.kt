package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.sync.Mutex
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.TravelKit.Stack

class RecoveryEquipTest {
    private val lock = Mutex()
    private val sword = Stack(3, "iron_sword")

    @Test fun delayedEquipRechecksUnderLockBeforeSelectionOrClicks() {
        for (stack in listOf(sword, sword.copy(slot = 15), Stack(8, "shield"), Stack(27, "iron_boots"))) {
            val slot = when (stack.item) {
                "shield" -> "offhand"
                "iron_boots" -> "feet"
                else -> "hand"
            }
            var checked = false
            val result = RecoveryEquip.equipNow(lock, stack.item, slot, 1, sequenceOf(stack), ready = {
                assertTrue(lock.isLocked)
                checked = true
                false
            }) { _, _ -> error("Mutated inventory after recovery lost ownership") }
            assertTrue(checked)
            assertFalse(result)
            assertFalse(lock.isLocked)
        }
    }

    @Test fun neverBorrowsAnotherActionsLockAndReleasesItsOwnOnFailure() {
        assertTrue(lock.tryLock())
        assertFalse(RecoveryEquip.equipNow(lock, sword.item, "hand", 1, sequenceOf(sword), { true }) { _, _ ->
            error("Selected a weapon during another inventory action")
        })
        assertTrue(lock.isLocked)
        lock.unlock()
        assertThrows(IllegalStateException::class.java) {
            RecoveryEquip.equipNow(lock, sword.item, "hand", 1, sequenceOf(sword), { true }) { _, _ ->
                error("Failed inventory action")
            }
        }
        assertFalse(lock.isLocked)
    }

    @Test fun skipNearlyBrokenDuplicatesAndNeverSourceWornEquipment() {
        val unusable = listOf(sword.copy(remaining = 1), sword.copy(slot = 40), Stack(9, "stone_sword"))
        assertFalse(RecoveryEquip.equipNow(lock, sword.item, "hand", 4, unusable.asSequence(), { true }) { _, _ ->
            error("Used a different, worn or nearly broken weapon")
        })
        val bag = unusable + sword.copy(slot = 14, remaining = 2)
        assertTrue(RecoveryEquip.equipNow(lock, sword.item, "hand", 4, bag.asSequence(), { true }) { source, target ->
            assertEquals(14, source)
            assertEquals(4, target)
            true
        })
    }

    @Test fun selectHotbarToolsAndWearProtectionInTheRequestedInventorySlot() {
        fun destination(item: String, slot: String): Int {
            var destination = -1
            assertTrue(RecoveryEquip.equipNow(lock, item, slot, 0, sequenceOf(Stack(6, item)), { true }) { source, target ->
                assertEquals(6, source)
                destination = target
                true
            })
            return destination
        }
        assertEquals(6, destination("stone_pickaxe", "hand"))
        assertEquals(40, destination("shield", "offhand"))
        assertEquals(39, destination("iron_helmet", "head"))
        assertEquals(38, destination("iron_chestplate", "chest"))
        assertEquals(37, destination("iron_leggings", "legs"))
        assertEquals(36, destination("iron_boots", "feet"))
    }
}
