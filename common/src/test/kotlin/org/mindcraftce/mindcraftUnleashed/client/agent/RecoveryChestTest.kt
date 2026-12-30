package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryChest.Candidate

class RecoveryChestTest {
    private val chest = Candidate(Any(), 7, 7, ownsScreen = true, cursorEmpty = true)

    @Test fun stopBetweenClickAndOpenPacketClosesOnlyTheConfirmedChest() = runBlocking {
        val lock = Mutex()
        val sent = CompletableDeferred<Unit>()
        val packet = CompletableDeferred<Candidate<Any>>()
        var closed: Any? = null
        val job = launch {
            RecoveryChest.withConfirmedMenu(lock, open = {
                sent.complete(Unit)
                packet.await()
            }, closeLate = { error("Lost the open packet") }, close = {
                yield()
                closed = it
            }) { error("Withdrew after Stop") }
        }
        sent.await()
        job.cancel()
        packet.complete(chest)
        job.join()
        assertSame(chest.menu, closed)
        assertFalse(lock.isLocked)
    }

    @Test fun stopDuringServerVerificationCannotSkipClose() = runBlocking {
        val lock = Mutex()
        val verifying = CompletableDeferred<Unit>()
        var closed: Any? = null
        val job = launch {
            RecoveryChest.withConfirmedMenu(lock, open = { chest }, closeLate = { error("Already identified") }, close = {
                yield()
                closed = it
            }) {
                verifying.complete(Unit)
                awaitCancellation()
            }
        }
        verifying.await()
        job.cancelAndJoin()
        assertSame(chest.menu, closed)
        assertFalse(lock.isLocked)
    }

    @Test fun unconfirmedOrReplacedMenuIsNeverUsedOrClosed() = runBlocking {
        val lock = Mutex()
        for (foreign in listOf(chest.copy(serverId = null), chest.copy(clientId = 8),
            chest.copy(ownsScreen = false), chest.copy(cursorEmpty = false))) {
            val result = RecoveryChest.withConfirmedMenu(lock, open = { foreign },
                closeLate = { error("Must not look for a later menu") },
                close = { error("Closed a foreign screen") }) { error("Used a foreign inventory") }
            assertFalse(result)
            assertFalse(lock.isLocked)
        }
    }

    @Test fun takeExactDeficitAcrossStacksAndReturnRemainderToItsSource() {
        val stock = mapOf(1 to 2, 4 to 64)
        val slots = stock.toMutableMap()
        var cursor = 0
        for ((source, take) in RecoveryChest.plan(stock, 5)) {
            RecoveryChest.transfer(source, 27, stock.getValue(source), take, { cursor != 0 }) { slot, button ->
                if (cursor == 0) {
                    cursor = slots.getValue(slot)
                    slots[slot] = 0
                } else {
                    val put = if (button == 1) 1 else cursor
                    slots[slot] = slots.getOrDefault(slot, 0) + put
                    cursor -= put
                }
            }
            assertEquals(0, cursor)
        }
        assertEquals(mapOf(1 to 0, 4 to 61, 27 to 5), slots)
        assertEquals(emptyMap<Int, Int>(), RecoveryChest.plan(mapOf(4 to 2), 5))
    }

    @Test fun failedPartialClickStillPutsTheStackBack() {
        val clicks = mutableListOf<Int>()
        assertThrows(IllegalStateException::class.java) {
            RecoveryChest.transfer(3, 27, 64, 2, { true }) { slot, _ ->
                clicks += slot
                if (slot == 27) error("Interrupted click")
            }
        }
        assertEquals(listOf(3, 27, 3), clicks)
    }
}
