package org.mindcraftce.bench

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

internal val BenchJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    explicitNulls = false
    encodeDefaults = true
}
internal val CompactJson = Json { explicitNulls = false }

class ModApi(private val port: Int, private val token: String) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val base = "http://127.0.0.1:$port"

    private fun request(path: String, timeout: Duration = Duration.ofSeconds(15)) =
        HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout).header("Authorization", "Bearer $token")

    private fun get(path: String): String? = try {
        val r = http.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() == 200) r.body() else null
    } catch (_: IOException) { null }

    private fun post(path: String, body: JsonObject, timeout: Duration = Duration.ofSeconds(15)): String {
        val r = http.send(request(path, timeout).POST(HttpRequest.BodyPublishers.ofString(body.toString())).header("Content-Type", "application/json").build(),
            HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() == 404 && path == "/api/reset") throw IOException("this mod build has no /api/reset; rebuild it or pass --restart-client")
        if (r.statusCode() != 200) throw IOException("POST $path: HTTP ${r.statusCode()} ${r.body().take(200)}")
        return r.body()
    }

    fun status(): JsonObject? = get("/api/status")?.let { runCatching { BenchJson.parseToJsonElement(it).jsonObject }.getOrNull() }

    fun chat(sender: String, message: String) = post("/api/chat", buildJsonObject {
        put("sender", sender)
        put("message", message)
    })
    fun goal(goal: String) = post("/api/goal", buildJsonObject { put("goal", goal) })
    fun stop() = runCatching { post("/api/stop", buildJsonObject {}) }

    data class Reset(val eventId: Long, val settled: Boolean)

    // server waits up to 10s for a running task to stop before it replies
    fun reset(): Reset {
        val body = BenchJson.parseToJsonElement(post("/api/reset", buildJsonObject {}, Duration.ofSeconds(30))).jsonObject
        val id = (body["event_id"] as? JsonPrimitive)?.longOrNull ?: throw IOException("/api/reset answered without an event id: $body")
        return Reset(id, (body["settled"] as? JsonPrimitive)?.content != "false")
    }

    fun reloadScripts(): String {
        val body = BenchJson.parseToJsonElement(post("/api/scripts/reload", buildJsonObject {}, Duration.ofSeconds(30))).jsonObject
        return (body["summary"] as? JsonPrimitive)?.content ?: body.toString()
    }

    fun sessionTotals(): JsonObject? = get("/api/session?format=json")?.let { runCatching { BenchJson.parseToJsonElement(it).jsonObject }.getOrNull() }
    fun sessionText(): String? = get("/api/session")

    fun history(since: Long = 0): List<BotEvent> = get("/api/brain/history?since=$since")?.let { body ->
        runCatching { (BenchJson.parseToJsonElement(body) as JsonArray).mapNotNull { SseParser.toEvent(it.jsonObject) } }.getOrNull()
    }.orEmpty()

    fun openEvents(onEvent: (BotEvent) -> Unit): EventStream = EventStream(this, onEvent).also { it.start() }

    class EventStream internal constructor(private val api: ModApi, private val onEvent: (BotEvent) -> Unit) : AutoCloseable {
        @Volatile private var closed = false
        private val streams = CopyOnWriteArrayList<InputStream>()
        private val thread = Thread({ loop() }, "bench-sse").apply { isDaemon = true }

        internal fun start() = thread.start()

        private fun loop() {
            while (!closed) {
                try {
                    val req = api.request("/events", Duration.ofDays(1)).GET().build()
                    val response = api.http.send(req, HttpResponse.BodyHandlers.ofInputStream())
                    if (response.statusCode() != 200) throw IOException("HTTP ${response.statusCode()}")
                    val body = response.body().also(streams::add)
                    val parser = SseParser()
                    body.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (closed) break
                            parser.feed(line)?.let(onEvent)
                        }
                    }
                } catch (_: Exception) {
                    if (!closed) Thread.sleep(1_000)
                }
            }
        }

        override fun close() {
            closed = true
            streams.forEach { runCatching { it.close() } }
            thread.interrupt()
        }
    }
}

class SseParser {
    private val data = StringBuilder()

    fun feed(line: String): BotEvent? {
        when {
            line.isEmpty() -> {
                if (data.isEmpty()) return null
                val text = data.toString()
                data.clear()
                return runCatching { toEvent(BenchJson.parseToJsonElement(text).jsonObject) }.getOrNull()
            }
            line.startsWith(":") -> {}
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
        }
        return null
    }

    companion object {
        fun toEvent(obj: JsonObject): BotEvent? {
            val id = (obj["id"] as? JsonPrimitive)?.longOrNull ?: return null
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: return null
            val ts = (obj["timestamp"] as? JsonPrimitive)?.longOrNull ?: 0L
            val data = (obj["data"] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: it.value.toString() }.orEmpty()
            return BotEvent(id, ts, type, data)
        }
    }
}
