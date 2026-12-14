package org.mindcraftce.mindcraftUnleashed.core.runtime

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.OpenAiClient
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import java.net.URI

@Serializable
data class ModelEntry(
    val id: String,
    val displayName: String,
    val model: String,
    val baseUrl: String,
    val apiKey: String = "",
    val nativeToolCalls: Boolean = true,
    val maxTokens: Int = 2048,
    val supportsVision: Boolean = false
) {
    fun validate() {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,40}"))) { "Invalid model ID" }
        require(displayName.isNotBlank() && displayName.length <= 100) { "Enter a display name" }
        require(model.isNotBlank() && model.length <= 200) { "Enter a model slug" }
        val uri = runCatching { URI(baseUrl) }.getOrNull()
        require(uri != null && uri.scheme in setOf("http", "https") && uri.host != null &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && baseUrl.length <= 1000) {
            "Enter an HTTP(S) base URL without credentials, query, or fragment"
        }
        require(apiKey.length <= 4096 && apiKey.none(Char::isISOControl)) { "Invalid API key" }
        require(maxTokens in 128..32768) { "Max tokens must be between 128 and 32768" }
    }

    fun llmConfig() = LlmConfig(provider = "compatible", baseUrl = baseUrl.trimEnd('/'), model = model,
        apiKey = apiKey, nativeToolCalls = nativeToolCalls, supportsVision = supportsVision, maxTokens = maxTokens, temperature = 0.2,
        timeoutSeconds = 90, maxRetries = 1)

    fun redacted() = copy(apiKey = if (apiKey.isEmpty()) "" else "***")
}

class ModelPool(
    entries: List<ModelEntry>,
    maxConcurrentRequests: Int,
    private val meter: SpendMeter? = null,
    private val onChange: (List<ModelEntry>) -> Unit = {},
    private val create: (LlmConfig) -> LlmClient = ::OpenAiClient
) {
    private val permits = Semaphore(maxConcurrentRequests)
    private val lock = Any()
    private var models: Map<String, ModelEntry>
    private var clients: Map<String, LlmClient>

    init {
        entries.forEach(ModelEntry::validate)
        require(entries.distinctBy { it.id }.size == entries.size) { "Model IDs must be unique" }
        models = entries.associateBy(ModelEntry::id)
        clients = models.mapValues { (_, entry) -> client(entry) }
    }

    fun entries(): List<ModelEntry> = synchronized(lock) { models.values.toList() }

    operator fun contains(id: String) = synchronized(lock) { id in models }

    fun save(entry: ModelEntry, preserveKey: Boolean = false): ModelEntry = synchronized(lock) {
        val saved = if (preserveKey) entry.copy(apiKey = models[entry.id]?.apiKey.orEmpty()) else entry
        saved.validate()
        val next = models + (saved.id to saved)
        onChange(next.values.toList())
        models = next
        clients = clients + (saved.id to client(saved))
        saved
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (id !in models) return false
        val next = models - id
        onChange(next.values.toList())
        models = next
        clients = clients - id
        true
    }

    fun model(id: String): Pair<ModelEntry, LlmClient> = synchronized(lock) {
        (models[id] ?: throw IllegalArgumentException("Unknown model '$id'")) to clients.getValue(id)
    }

    private fun client(entry: ModelEntry): LlmClient {
        val delegate = create(entry.llmConfig())
        val limited = object : LlmClient {
            override val providerName = delegate.providerName
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse = permits.withPermit {
                val input = if (entry.supportsVision) messages
                    else messages.map { if (it.images.isNullOrEmpty()) it else it.copy(images = null) }
                delegate.chatCompletion(input, tools, temperature, maxTokens, onToken)
            }
        }
        return meter?.let { BudgetedLlmClient(limited, it) } ?: limited
    }
}
