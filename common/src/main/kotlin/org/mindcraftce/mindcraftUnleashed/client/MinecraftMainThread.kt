package org.mindcraftce.mindcraftUnleashed.client

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun awaitUntil(
    timeoutMs: Long,
    intervalMs: Long = 25,
    condition: suspend () -> Boolean,
): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        delay(intervalMs)
    }
    return condition()
}

const val CLEANUP_TIMEOUT_MS = 2_000L

// non-cancellable with a timeout so main-thread tasks dropped on disconnect can't hang
suspend fun cleanup(timeoutMs: Long = CLEANUP_TIMEOUT_MS, block: suspend () -> Unit) {
    withContext(NonCancellable) {
        if (withTimeoutOrNull(timeoutMs) { block() } == null) {
            cleanupLogger.warn("Cleanup did not finish within {}ms, skipping remaining steps", timeoutMs)
        }
    }
}

private val cleanupLogger = LoggerFactory.getLogger("MindcraftCleanup")

suspend fun <T> onMainThread(block: () -> T): T {
    val client = Minecraft.getInstance()
    if (client.isSameThread) return block()
    return suspendCancellableCoroutine { cont ->
        client.execute {
            try {
                cont.resume(block())
            } catch (e: Throwable) {
                cont.resumeWithException(e)
            }
        }
    }
}
