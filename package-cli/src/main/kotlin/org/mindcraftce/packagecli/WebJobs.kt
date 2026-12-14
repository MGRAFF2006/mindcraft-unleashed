package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class WebJob(val id: String, val kind: String, val title: String, val keys: Set<String>) {
    private val lines = ArrayList<String>()
    @Volatile var state = "running"
        internal set
    @Volatile var error: String? = null
        internal set
    @Volatile var loginUrl: String? = null
        private set
    @Volatile var loginCode: String? = null
        private set
    @Volatile var process: Process? = null
    @Volatile var cancelled = false
        private set
    val started: Instant = Instant.now()
    @Volatile var ended: Instant? = null
        internal set

    val running get() = state == "running"

    fun line(text: String) {
        val clean = Secrets.scrub(plain(text))
        synchronized(lines) { if (lines.size < MAX_LINES) lines += clean }
        if (kind == "login") parseLogin(clean)
    }

    private fun parseLogin(line: String) {
        URL.findAll(line).map { it.value.trimEnd('.', ',', ')', ';') }
            .firstOrNull { "microsoft" in it || "live.com" in it }?.let { loginUrl = it }
        (CODE.find(line)?.groupValues?.get(1) ?: OTC.find(line)?.groupValues?.get(1))?.let { loginCode = it }
    }

    fun setLogin(url: String, code: String) {
        loginUrl = url
        loginCode = code
    }

    fun cancel() {
        cancelled = true
        process?.let { p ->
            p.descendants().forEach { it.destroy() }
            p.destroy()
        }
    }

    fun json(since: Int = 0): JsonObject {
        val (out, total) = synchronized(lines) { lines.drop(since.coerceIn(0, lines.size)) to lines.size }
        return buildJsonObject {
            put("id", id)
            put("kind", kind)
            put("title", title)
            put("state", state)
            put("keys", buildJsonArray { keys.forEach { add(JsonPrimitive(it)) } })
            put("error", error)
            put("started", started.toString())
            put("ended", ended?.toString())
            put("next", total)
            put("lines", buildJsonArray { out.forEach { add(JsonPrimitive(it)) } })
            if (kind == "login" || kind == "andy-login") {
                put("loginUrl", loginUrl)
                put("loginCode", loginCode)
            }
        }
    }

    companion object {
        private const val MAX_LINES = 20_000
        private val URL = Regex("https?://[^\\s\"'<>]+")
        private val CODE = Regex("(?:[Cc]ode|CODE)\\b[^A-Za-z0-9]{0,12}([A-Z0-9]{6,12})\\b")
        private val OTC = Regex("[?&]otc=([A-Za-z0-9]+)")
    }
}

private val ANSI = Regex("\u001b\\[[0-9;?]*[A-Za-z]")

// strips ansi codes and keeps only the last carriage return redraw
fun plain(line: String): String = ANSI.replace(line.trimEnd('\r').substringAfterLast('\r'), "")

class JobConflict(message: String) : Exception(message)

// jobs run one at a time per lock key (bot:<name>, server, state, login or * for global)
class WebJobs {
    private val jobs = LinkedHashMap<String, WebJob>()
    private val ids = AtomicInteger()

    fun submit(kind: String, title: String, keys: Set<String>, body: (WebJob) -> Unit): WebJob {
        val job = synchronized(this) {
            jobs.values.firstOrNull { it.running && ("*" in it.keys || "*" in keys || it.keys.any(keys::contains)) }?.let {
                throw JobConflict("wait for \"${it.title}\" to finish")
            }
            WebJob("j${ids.incrementAndGet()}", kind, title, keys).also {
                jobs[it.id] = it
                val done = jobs.values.filter { j -> !j.running }
                if (done.size > KEEP) done.take(done.size - KEEP).forEach { j -> jobs.remove(j.id) }
            }
        }
        Thread({
            try {
                body(job)
                job.state = if (job.cancelled) "cancelled" else "done"
            } catch (e: Throwable) {
                job.error = if (e is PackageException || e is UsageException) e.message else e.toString()
                job.state = if (job.cancelled) "cancelled" else "failed"
            } finally {
                job.ended = Instant.now()
            }
        }, "web-job-${job.id}").apply {
            isDaemon = true
            start()
        }
        return job
    }

    fun get(id: String): WebJob? = synchronized(this) { jobs[id] }

    fun list(): List<WebJob> = synchronized(this) { jobs.values.toList() }

    fun cancelAll() = list().filter { it.running }.forEach { it.cancel() }

    private companion object {
        const val KEEP = 30
    }
}
