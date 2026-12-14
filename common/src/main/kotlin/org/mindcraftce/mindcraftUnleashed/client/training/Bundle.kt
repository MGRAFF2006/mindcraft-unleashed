package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityLabel
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameComposer
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText

@Serializable
data class ShareOptions(
    val othersAgreed: Boolean = false,
    val includeImages: Boolean = true,
    val includeToolOutput: Boolean = true,
    val includeVoice: Boolean = false,
)

@Serializable
data class Consent(
    val adult: Boolean,
    val providerTerms: Boolean,
    val othersAgreed: Boolean,
    val warningVersion: Int = ProviderTerms.WARNING_VERSION,
    val at: String,
    val autoShare: Boolean = false,
)

data class BundleStats(val calls: Int, val events: Int, val images: Int, val imagesLeftOut: Int)

// builds a scrubbed shareable archive from a session dir without touching original trace files
class Bundle(private val sessionDir: Path, private val options: ShareOptions, scrubberFor: (NameMap?) -> Scrubber) {
    val manifest: TraceManifest = TraceJson.decodeFromString(TraceManifest.serializer(), sessionDir.resolve(TraceRecorder.MANIFEST).readText())
    private val names: NameMap? = if (options.othersAgreed) null else NameMap.build(manifest.players + manifest.botName)
    private val scrubber = scrubberFor(names)
    private val frames = mutableMapOf<String, TraceFrame?>()

    fun calls(): Sequence<TraceCall> = lines("calls.jsonl").mapNotNull { line ->
        runCatching { TraceJson.decodeFromString(TraceCall.serializer(), line) }.getOrNull()
    }.map(::shareCall)

    fun shareGpt(flavour: ShareGpt.Flavour = ShareGpt.Flavour.TOOLS, hasImage: (String) -> Boolean = { true }): Sequence<Pair<String, JsonObject>> =
        calls().filter { it.role in AGENTS }.mapNotNull { call ->
            val record = ShareGpt.record(call, call.system?.let(::blobText), call.tools?.let(::blobText),
                { id -> "blobs/$id.jpg".takeIf { hasImage(id) } }, flavour) ?: return@mapNotNull null
            val file = if (call.role == "task") "task." + fileSafe(call.model) else call.role
            file to record
        } + decisions().mapNotNull { d ->
            val record = ShareGpt.decision(d, { id -> "blobs/$id.jpg".takeIf { hasImage(id) } }, flavour) ?: return@mapNotNull null
            "decisions." + fileSafe(d.model) to record
        }

    fun decisions(): Sequence<TraceDecision> = lines("decisions.jsonl").mapNotNull { line ->
        runCatching { TraceJson.decodeFromString(TraceDecision.serializer(), line) }.getOrNull()
    }.map { d ->
        val shared = d.copy(image = d.image?.takeIf(::imageShared))
        TraceJson.decodeFromJsonElement(TraceDecision.serializer(), scrubber.json(TraceJson.encodeToJsonElement(TraceDecision.serializer(), shared)))
    }

    fun events(): Sequence<BrainEvent> = lines("events.jsonl").mapNotNull { line ->
        runCatching { TraceJson.decodeFromString(BrainEvent.serializer(), line) }.getOrNull()
    }.map(::shareEvent)

    fun write(out: OutputStream, contributor: String, consent: Consent): BundleStats {
        var calls = 0
        var events = 0
        val images = linkedSetOf<String>()
        val texts = linkedSetOf<String>()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("calls.jsonl"))
            for (call in calls()) {
                call.system?.let(texts::add)
                call.tools?.let(texts::add)
                call.messages.forEach { m -> m.images?.let(images::addAll) }
                zip.write((TraceJson.encodeToString(TraceCall.serializer(), call) + "\n").toByteArray())
                calls++
            }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("decisions.jsonl"))
            for (d in decisions()) {
                d.image?.let(images::add)
                zip.write((TraceJson.encodeToString(TraceDecision.serializer(), d) + "\n").toByteArray())
            }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("events.jsonl"))
            for (ev in events()) {
                zip.write((TraceJson.encodeToString(BrainEvent.serializer(), ev) + "\n").toByteArray())
                events++
            }
            zip.closeEntry()
            for (id in texts) {
                val file = blobFile(id, "txt") ?: blobFile(id, "json") ?: continue
                zip.putNextEntry(ZipEntry("blobs/${file.name}"))
                zip.write(blobText(id)!!.toByteArray())
                zip.closeEntry()
            }
            val written = mutableSetOf<String>()
            for (id in images) {
                val jpeg = image(id) ?: continue
                zip.putNextEntry(ZipEntry("blobs/$id.jpg"))
                zip.write(jpeg)
                zip.closeEntry()
                written += id
            }
            for (flavour in ShareGpt.Flavour.entries) writeShareGpt(zip, flavour) { it in written }
            zip.putNextEntry(ZipEntry(TraceRecorder.MANIFEST))
            zip.write(sharedManifest(contributor, consent).toString().toByteArray())
            zip.closeEntry()
        }
        return BundleStats(calls, events, images.size, leftOut.size)
    }

    // stage in temp files because ZipOutputStream writes one entry at a time
    private fun writeShareGpt(zip: ZipOutputStream, flavour: ShareGpt.Flavour, hasImage: (String) -> Boolean) {
        val tmp = Files.createTempDirectory("mindcraft-sharegpt-")
        try {
            val files = linkedMapOf<String, BufferedWriter>()
            try {
                for ((file, record) in shareGpt(flavour, hasImage)) {
                    val writer = files.getOrPut(file) { Files.newBufferedWriter(tmp.resolve("$file.jsonl")) }
                    writer.write(record.toString())
                    writer.write("\n")
                }
            } finally {
                files.values.forEach { it.close() }
            }
            for (file in files.keys) {
                zip.putNextEntry(ZipEntry("sharegpt/${flavour.dir}/$file.jsonl"))
                Files.copy(tmp.resolve("$file.jsonl"), zip)
                zip.closeEntry()
            }
        } finally {
            tmp.toFile().deleteRecursively()
        }
    }

    private fun fileSafe(model: String) = model.replace(UNSAFE_FILE_CHARS, "_").ifEmpty { "unknown" }

    private val leftOut = mutableSetOf<String>()
    private val textCache = mutableMapOf<String, String?>()

    private fun blobText(id: String): String? = textCache.getOrPut(id) {
        (blobFile(id, "txt") ?: blobFile(id, "json"))?.let { scrubber.text(it.readText()) }
    }

    fun sharedManifest(contributor: String, consent: Consent): JsonObject {
        val base = TraceJson.encodeToJsonElement(TraceManifest.serializer(), manifest.copy(players = emptyList(), botName = ""))
        return JsonObject(scrubber.json(base).jsonObject + mapOf(
            "contributor" to JsonPrimitive(contributor),
            "consent" to TraceJson.encodeToJsonElement(Consent.serializer(), consent),
            "options" to TraceJson.encodeToJsonElement(ShareOptions.serializer(), options),
        ))
    }

    private fun shareCall(call: TraceCall): TraceCall {
        val unsafe = (call.messages.flatMap { it.toolCalls.orEmpty() } + call.reply.toolCalls.orEmpty())
            .filter { it.function.name in UNSAFE_TOOLS }.map { it.id }.toSet()
        val messages = call.messages.map { m ->
            val content = when {
                !options.includeToolOutput && m.role == "tool" && m.toolCallId in unsafe -> TOOL_OUTPUT_LEFT_OUT
                !options.includeVoice -> m.content?.let(::maskVoice)
                else -> m.content
            }
            m.copy(content = content, images = m.images?.filter(::imageShared)?.ifEmpty { null })
        }
        val scrubbed = scrubber.json(TraceJson.encodeToJsonElement(TraceCall.serializer(), call.copy(messages = messages)))
        return TraceJson.decodeFromJsonElement(TraceCall.serializer(), scrubbed)
    }

    private fun shareEvent(ev: BrainEvent): BrainEvent {
        val d = ev.data.toMutableMap()
        if (!options.includeVoice && ev.type in VOICE_EVENTS) d["text"] = VOICE_LEFT_OUT
        if (!options.includeToolOutput && ev.type in setOf("tool_result", "brain_tool_result") && d["tool_name"] in UNSAFE_TOOLS) {
            d["result"] = TOOL_OUTPUT_LEFT_OUT
        }
        if (!options.includeVoice) d["content"]?.let { d["content"] = maskVoice(it) }
        return ev.copy(data = d.mapValues { scrubber.text(it.value) })
    }

    private fun maskVoice(text: String) = VOICE_LINE.replace(text) { it.groupValues[1] + VOICE_LEFT_OUT }

    private fun imageShared(id: String): Boolean {
        if (!options.includeImages) return false
        if (options.othersAgreed) return blobFile(id, "jpg") != null
        // without other players' consent only keep raycast frames whose name tags can be redrawn
        val ok = frame(id)?.let { it.source == "raycast" && it.base != null && blobFile(it.base, "jpg") != null } == true
        if (!ok) leftOut += id
        return ok
    }

    private fun image(id: String): ByteArray? {
        if (options.othersAgreed) return blobFile(id, "jpg")?.let(Files::readAllBytes)
        val f = frame(id) ?: return null
        val base = f.base?.let { blobFile(it, "jpg") } ?: return null
        val img = ImageIO.read(ByteArrayInputStream(Files.readAllBytes(base))) ?: return null
        val labels = f.labels.map { EntityLabel(names?.apply(it.text) ?: it.text, it.x, it.y, it.color) }
        return FrameComposer.encodeJpeg(FrameComposer.withLabels(img, labels), 85)
    }

    private fun frame(id: String): TraceFrame? = frames.getOrPut(id) {
        sessionDir.resolve("blobs/$id.frame.json").takeIf { it.exists() }?.let { f ->
            runCatching { TraceJson.decodeFromString(TraceFrame.serializer(), f.readText()) }.getOrNull()
        }
    }

    private fun blobFile(id: String, ext: String): Path? =
        sessionDir.resolve("blobs/$id.$ext").takeIf { it.exists() && ID.matches(id) }

    private fun lines(name: String): Sequence<String> {
        val file = sessionDir.resolve(name)
        if (!file.exists()) return emptySequence()
        return Files.readAllLines(file).asSequence().filter { it.isNotBlank() }
    }

    companion object {
        val UNSAFE_TOOLS = setOf("httpRequest", "webSearch", "workspace")
        // roles exported to sharegpt (summary calls stay in calls.jsonl)
        val AGENTS = setOf("brain", "rp", "task")
        private val UNSAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
        const val TOOL_OUTPUT_LEFT_OUT = "[tool output not shared]"
        const val VOICE_LEFT_OUT = "[player voice]"
        private val VOICE_EVENTS = setOf("voice_transcript", "voice_dropped")
        private val VOICE_LINE = Regex("""(\(voice\) )[^\n]*""")
        private val ID = Regex("[0-9a-f]{64}")

        fun summary(m: TraceManifest): JsonObject = buildJsonObject {
            put("id", m.sessionId)
            put("startedAt", m.startedAt)
            m.endedAt?.let { put("endedAt", it) }
            put("calls", m.calls)
            put("decisions", m.decisions)
            put("bytes", m.bytes)
            put("shareable", m.shareable)
            m.notShareableReason?.let { put("notShareableReason", it) }
            put("truncated", m.truncated)
            put("endpoints", TraceJson.encodeToJsonElement(ListSerializer(TraceEndpoint.serializer()), m.endpoints))
        }
    }
}
