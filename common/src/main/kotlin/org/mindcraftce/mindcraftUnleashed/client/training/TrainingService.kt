package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionProvider
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionRequest
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionResult
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.core.vision.sha256Hex
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant
import java.util.HexFormat
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class TrainingState(
    val contributor: String = "",
    val secret: String = "",
    val autoShare: AutoShare? = null,
    val uploads: List<UploadRecord> = emptyList(),
)

// auto-share only stays on while active endpoints match the fingerprint
@Serializable
data class AutoShare(val consent: Consent, val options: ShareOptions, val fingerprint: String)

@Serializable
data class UploadRecord(val sessionId: String, val bundleId: String, val at: String, val bytes: Long)

class TrainingService(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftTraining")
    private val cfg get() = agent.config.training
    private val dir: Path get() = agent.dataDir.resolve("training")
    private val tracesDir: Path get() = agent.dataDir.resolve("traces")
    private val outbox: Path get() = dir.resolve("outbox")
    private val stateFile: Path get() = dir.resolve("state.json")
    private val stateLock = Any()
    private var playerPollTicks = 0

    val recorder = TraceRecorder(tracesDir, { cfg }, { agent.vision.partsOf(it) })

    fun wrap(client: LlmClient, role: String, config: () -> LlmConfig): LlmClient = recorder.wrap(client, role, config)

    fun start() {
        if (cfg.capture) startCapture()
        agent.scope.launch(Dispatchers.IO) { flushOutbox() }
    }

    private fun startCapture() {
        recorder.start {
            copy(
                modVersion = modVersion("mindcraft"), minecraftVersion = modVersion("minecraft"),
                loader = runCatching { Platform.INSTANCE.loaderName }.getOrDefault(""),
                botName = agent.profile.name,
                editedPrompts = runCatching { agent.promptFiles.editedNames() }.getOrDefault(emptyList()),
                packs = runCatching { agent.packs.status().map { it.id } }.getOrDefault(emptyList()),
            )
        }
        settingsChanged()
    }

    fun tick() {
        if (!recorder.active || ++playerPollTicks < 100) return
        playerPollTicks = 0
        val names = runCatching { agent.client.connection?.onlinePlayers?.map { it.profile.name() } }.getOrNull() ?: return
        recorder.notePlayers(names)
    }

    fun settingsChanged() {
        val endpoints = endpoints()
        if (recorder.dir != null) {
            blockedReason(endpoints.map { it.second })?.let(recorder::block)
            recorder.setEndpoints(endpoints.map { (role, c) -> traceEndpoint(role, c) } +
                listOfNotNull(decisionTerms()?.let { TraceEndpoint(it.role, it.provider, it.model, it.host) }))
        }
        val auto = state().autoShare ?: return
        if (auto.fingerprint != fingerprint(endpoints)) {
            updateState { copy(autoShare = null) }
            logger.info("Auto-share turned off: the LLM endpoints changed since it was confirmed")
            BrainEventBus.emit("training_autoshare_off", mapOf("reason" to "endpoints changed"))
        }
    }

    fun setCapture(on: Boolean) {
        agent.config.training = cfg.copy(capture = on)
        agent.saveConfig()
        if (on) startCapture()
    }

    fun shutdown() {
        if (recorder.dir == null) return
        recorder.close(runCatching { agent.sessionLogger.totalsJson() }.getOrNull())
        val auto = state().autoShare ?: return
        val id = recorder.dir?.fileName?.toString() ?: return
        // queue zip locally on shutdown, upload next start so exit isn't slow
        runCatching { queue(id, auto.options, auto.consent.copy(at = Instant.now().toString())) }
            .onFailure { logger.warn("Auto-share: could not queue session {}: {}", id, it.toString()) }
    }

    fun status(): JsonObject = buildJsonObject {
        val endpoints = endpoints()
        put("capture", cfg.capture)
        put("recording", recorder.active)
        blockedReason(endpoints.map { it.second })?.let { put("blockedReason", it) }
        put("uploadConfigured", cfg.uploadUrl.isNotBlank())
        put("warning", ProviderTerms.WARNING)
        put("warningVersion", ProviderTerms.WARNING_VERSION)
        putJsonArray("endpoints") {
            for ((role, c) in endpoints) add(termsJson(ProviderTerms.of(role, c)))
            decisionTerms()?.let { add(termsJson(it)) }
        }
        putJsonObject("defaults") {
            put("includeImages", cfg.includeImages)
            put("includeToolOutput", cfg.includeToolOutput)
            put("includeVoice", cfg.includeVoice)
        }
        val st = state()
        put("contributor", st.contributor.ifBlank { null })
        put("autoShare", st.autoShare != null)
        put("current", recorder.dir?.fileName?.toString())
        put("pendingUploads", outboxIds().size)
        put("uploads", TraceJson.encodeToJsonElement(ListSerializer(UploadRecord.serializer()), st.uploads))
        put("sessions", JsonArray(sessions().map { Bundle.summary(it) }))
    }

    fun preview(sessionId: String, options: ShareOptions, limit: Int = 20): JsonObject {
        val bundle = bundle(sessionId, options)
        val calls = bundle.calls().toList()
        return buildJsonObject {
            put("session", Bundle.summary(bundle.manifest))
            put("callCount", calls.size)
            put("calls", JsonArray(calls.take(limit).map { TraceJson.encodeToJsonElement(TraceCall.serializer(), it) }))
            putJsonObject("sharegpt") {
                for (flavour in ShareGpt.Flavour.entries) {
                    put(flavour.dir, JsonArray(bundle.shareGpt(flavour).take(2).map { (file, r) -> JsonObject(r + ("file" to JsonPrimitive(file))) }.toList()))
                }
            }
            put("names", if (options.othersAgreed) "kept" else "replaced")
        }
    }

    fun export(sessionId: String, options: ShareOptions): Path {
        val file = Files.createTempFile("mindcraft-trace-", ".zip")
        Files.newOutputStream(file).use {
            bundle(sessionId, options).write(it, contributor(), Consent(false, false, options.othersAgreed, at = Instant.now().toString()))
        }
        return file
    }

    fun share(sessionIds: List<String>, options: ShareOptions, consent: Consent): JsonObject {
        requireConsent(consent)
        if (cfg.uploadUrl.isBlank()) throw IllegalStateException("No upload server is set (training.uploadUrl); export the session to a file instead")
        for (id in sessionIds) queue(id, options, consent)
        return flushOutbox()
    }

    fun enableAutoShare(options: ShareOptions, consent: Consent, understandsAll: Boolean) {
        requireConsent(consent)
        require(understandsAll) { "Confirm that all future sessions will be shared" }
        updateState { copy(autoShare = AutoShare(consent.copy(autoShare = true), options, fingerprint(endpoints()))) }
        if (!cfg.capture) setCapture(true)
        BrainEventBus.emit("training_autoshare_on", emptyMap())
    }

    fun disableAutoShare() {
        updateState { copy(autoShare = null) }
        BrainEventBus.emit("training_autoshare_off", mapOf("reason" to "turned off"))
    }

    fun deleteAll() {
        val st = state()
        if (st.contributor.isBlank()) return
        if (cfg.uploadUrl.isBlank()) throw IllegalStateException("No upload server is set (training.uploadUrl)")
        Uploader(cfg.uploadUrl).deleteAll(st.contributor, st.secret)
        updateState { copy(uploads = emptyList(), autoShare = null) }
        outboxIds().forEach { id -> listOf("zip", "json").forEach { Files.deleteIfExists(outbox.resolve("$id.$it")) } }
    }

    fun label(target: String, rating: String, note: String) {
        BrainEventBus.emit("training_label", mapOf("target" to target, "rating" to rating, "note" to note.take(500)))
    }

    private fun requireConsent(c: Consent) {
        require(c.adult) { "Sharing is for people 18 or older" }
        require(c.providerTerms) { "Confirm that your providers' training data rules allow this" }
    }

    private fun bundle(sessionId: String, options: ShareOptions): Bundle {
        val d = sessionDir(sessionId)
        val m = TraceJson.decodeFromString(TraceManifest.serializer(), d.resolve(TraceRecorder.MANIFEST).readText())
        require(m.shareable) { "This session can't be shared: ${m.notShareableReason ?: "not shareable"}" }
        return Bundle(d, options) { names -> scrubber(names) }
    }

    private fun scrubber(names: NameMap?) = Scrubber(
        secrets = secretsOf(agent.config),
        homeDirs = listOfNotNull(System.getProperty("user.home"), agent.gameDir.toAbsolutePath().toString()),
        serverHosts = listOf(agent.config.server.address).filter { it != "localhost" },
        names = names,
    )

    private fun queue(sessionId: String, options: ShareOptions, consent: Consent) {
        Files.createDirectories(outbox)
        val zip = outbox.resolve("$sessionId.zip")
        val bundle = bundle(sessionId, options)
        Files.newOutputStream(zip).use { bundle.write(it, contributor(), consent) }
        outbox.resolve("$sessionId.json").writeText(bundle.sharedManifest(contributor(), consent).toString())
    }

    @Synchronized
    private fun flushOutbox(): JsonObject = buildJsonObject {
        if (cfg.uploadUrl.isBlank()) return@buildJsonObject
        val uploader = Uploader(cfg.uploadUrl)
        for (id in outboxIds()) {
            val zip = outbox.resolve("$id.zip")
            try {
                val manifest = FileJson.parseToJsonElement(outbox.resolve("$id.json").readText()) as JsonObject
                val st = state()
                val bundleId = uploader.upload(zip, id, manifest, st.contributor, st.secret)
                val bytes = zip.toFile().length()
                updateState { copy(uploads = uploads + UploadRecord(id, bundleId, Instant.now().toString(), bytes)) }
                Files.deleteIfExists(zip)
                Files.deleteIfExists(outbox.resolve("$id.json"))
                put(id, "uploaded")
                logger.info("Training data: session {} uploaded ({} KB)", id, bytes / 1024)
            } catch (e: Exception) {
                put(id, "queued: ${e.message ?: e.toString()}")
                logger.warn("Training data: upload of {} failed, kept for the next try: {}", id, e.toString())
            }
        }
    }

    private fun outboxIds(): List<String> =
        if (!outbox.isDirectory()) emptyList()
        else outbox.listDirectoryEntries("*.zip").map { it.fileName.toString().removeSuffix(".zip") }
            .filter { outbox.resolve("$it.json").exists() }.sorted()

    private fun sessions(): List<TraceManifest> {
        if (!tracesDir.isDirectory()) return emptyList()
        return tracesDir.listDirectoryEntries().filter { it.isDirectory() }.mapNotNull { d ->
            runCatching { TraceJson.decodeFromString(TraceManifest.serializer(), d.resolve(TraceRecorder.MANIFEST).readText()) }.getOrNull()
        }.sortedByDescending { it.startedAt }
    }

    private fun sessionDir(id: String): Path {
        require(SESSION_ID.matches(id)) { "Unknown session '$id'" }
        return tracesDir.resolve(id).also { require(it.resolve(TraceRecorder.MANIFEST).exists()) { "Unknown session '$id'" } }
    }

    private fun endpoints(): List<Pair<String, LlmConfig>> = buildList {
        add("brain" to agent.llmConfig)
        add("task" to agent.taskLlmConfig)
        add("rp" to agent.rpLlmConfig)
        val sel = agent.config.modelSelection
        if (sel.enabled) sel.models.filter { it.enabled }.forEach { add("task:${it.id}" to it.llm) }
    }

    fun recordDecision(purpose: String, request: DecisionRequest, result: DecisionResult, latencyMs: Long) {
        val d = agent.config.decisions
        val provider = DecisionProvider.find(d.provider)
        recorder.recordDecision(d.provider, result.model ?: d.model.ifBlank { provider?.defaultModel.orEmpty() }, purpose, request, result, latencyMs)
    }

    private fun decisionTerms(): ProviderTerms.RoleTerms? {
        val d = agent.config.decisions.takeIf { it.enabled } ?: return null
        val provider = DecisionProvider.find(d.provider)
        return ProviderTerms.of("decisions", d.provider, d.model.ifBlank { provider?.defaultModel.orEmpty() }, d.url.ifBlank { provider?.url.orEmpty() })
    }

    private fun traceEndpoint(role: String, c: LlmConfig): TraceEndpoint {
        val t = ProviderTerms.of(role, c)
        return TraceEndpoint(role, t.provider, t.model, t.host)
    }

    private fun fingerprint(endpoints: List<Pair<String, LlmConfig>>): String =
        sha256Hex((endpoints.map { (role, c) -> "$role|${c.provider}|${c.model}|${LlmProviders.resolveBaseUrl(c)}" } +
            listOfNotNull(agent.config.decisions.takeIf { it.enabled }?.let { "decisions|${it.provider}|${it.model}|${it.url}" }))
            .joinToString("\n").toByteArray())

    private fun termsJson(t: ProviderTerms.RoleTerms) = buildJsonObject {
        put("role", t.role)
        put("provider", t.provider)
        put("model", t.model)
        put("host", t.host)
        put("restricted", t.restricted)
        t.vendor?.let { put("vendor", it) }
        t.termsUrl?.let { put("termsUrl", it) }
    }

    private fun contributor(): String {
        state().contributor.takeIf { it.isNotBlank() }?.let { return it }
        updateState { if (contributor.isNotBlank()) this else copy(contributor = randomHex(16), secret = randomHex(32)) }
        return state().contributor
    }

    private fun state(): TrainingState = synchronized(stateLock) {
        if (!stateFile.exists()) return TrainingState()
        runCatching { FileJson.decodeFromString(TrainingState.serializer(), stateFile.readText()) }.getOrElse {
            logger.warn("Training state unreadable, starting fresh: {}", it.toString())
            TrainingState()
        }
    }

    private fun updateState(change: TrainingState.() -> TrainingState) = synchronized(stateLock) {
        Files.createDirectories(dir)
        stateFile.writeText(FileJson.encodeToString(TrainingState.serializer(), state().change()))
    }

    private fun modVersion(idPrefix: String): String = runCatching {
        Platform.INSTANCE.loadedMods().firstOrNull { it.id == idPrefix || it.id.startsWith("$idPrefix-") || it.id.startsWith("${idPrefix}_") }?.version
    }.getOrNull() ?: ""

    companion object {
        private val SESSION_ID = Regex("""\d{8}-\d{6}-[0-9a-f]{4}""")

        fun blockedReason(configs: List<LlmConfig>): String? = when {
            configs.any { LlmProviders.kindOf(it.provider) == LlmProviders.Kind.ACP } ->
                "ACP agents (Claude Code, Codex, ...) can't be shared"
            configs.any { LlmProviders.kindOf(it.provider) == LlmProviders.Kind.REPLAY } -> "replayed sessions aren't shared"
            else -> null
        }

        fun secretsOf(config: MindcraftConfig): Set<String> {
            val out = mutableSetOf<String>()
            fun walk(e: JsonElement, path: String) {
                when (e) {
                    is JsonObject -> e.forEach { (k, v) -> walk(v, if (path.isEmpty()) k else "$path.$k") }
                    is JsonArray -> e.forEachIndexed { i, v -> walk(v, "$path[$i]") }
                    is JsonPrimitive -> if (e.isString && ConfigRefs.isSecret(path) && e.content.isNotBlank()) out += e.content
                }
            }
            walk(FileJson.encodeToJsonElement(MindcraftConfig.serializer(), config), "")
            return out
        }

        private fun randomHex(bytes: Int): String = HexFormat.of().formatHex(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    }
}
