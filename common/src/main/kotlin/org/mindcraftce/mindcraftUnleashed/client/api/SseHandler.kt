package org.mindcraftce.mindcraftUnleashed.client.api

import com.sun.net.httpserver.HttpServer
import org.mindcraftce.mindcraftUnleashed.core.WireJson
import org.slf4j.LoggerFactory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

object SseHandler {
    private val logger = LoggerFactory.getLogger("MindcraftSSE")
    private const val QUEUE_LIMIT = 2_000
    private const val KEEPALIVE_SECONDS = 30L

    fun register(server: HttpServer, authKey: String) {
        server.createContext("/events") { ex ->
            if (!ApiRoutes.checkAuth(ex, authKey)) return@createContext
            if (ex.requestMethod != "GET") return@createContext ApiRoutes.sendError(ex, 405, "Method not allowed")

            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.responseHeaders.add("Cache-Control", "no-cache")
            ex.responseHeaders.add("Connection", "keep-alive")
            ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
            ex.sendResponseHeaders(200, 0)
            logger.info("SSE client connected")

            val queue = LinkedBlockingQueue<BrainEvent>(QUEUE_LIMIT)
            val callback: (BrainEvent) -> Unit = { queue.offer(it) }
            BrainEventBus.subscribe(callback)
            val out = ex.responseBody
            try {
                // Flush headers immediately even when there are no events yet.
                out.write(": connected\n\n".toByteArray())
                out.flush()
                while (true) {
                    val event = queue.poll(KEEPALIVE_SECONDS, TimeUnit.SECONDS)
                    val frame = if (event == null) ": keepalive\n\n"
                    else "id: ${event.id}\nevent: brain\ndata: ${WireJson.encodeToString(BrainEvent.serializer(), event)}\n\n"
                    out.write(frame.toByteArray())
                    out.flush()
                }
            } catch (_: Exception) {
                logger.info("SSE client disconnected")
            } finally {
                BrainEventBus.unsubscribe(callback)
                runCatching { out.close() }
            }
        }
    }
}
