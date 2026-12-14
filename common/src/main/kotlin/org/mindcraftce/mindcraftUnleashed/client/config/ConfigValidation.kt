package org.mindcraftce.mindcraftUnleashed.client.config

import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.HttpDecisionClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.voice.SpeechProviders
import java.nio.file.Files
import java.nio.file.Path

object ConfigValidation {

    private val LOOPBACK = setOf("127.0.0.1", "localhost", "::1", "0:0:0:0:0:0:0:1")

    fun warningsFor(
        config: MindcraftConfig,
        refWarnings: List<String> = emptyList(),
        env: (String) -> String? = System::getenv
    ): List<String> = buildList {
        addAll(refWarnings)
        addAll(unsafeWarnings(config.unsafe))
        addAll(endpointWarnings("llm", config.llm))
        config.taskLlm?.let { addAll(endpointWarnings("taskLlm", it)) }
        config.rpLlm?.let { addAll(endpointWarnings("rpLlm", it)) }

        val ms = config.modelSelection
        if (ms.enabled) {
            val enabled = ms.models.filter { it.enabled && it.id.isNotBlank() }
            if (enabled.isEmpty()) {
                add("modelSelection: enabled but no enabled models with non-blank ids; " +
                    "the Task falls back to the single configured endpoint")
            }
            val dupes = enabled.groupingBy { it.id.trim() }.eachCount().filterValues { it > 1 }.keys
            if (dupes.isNotEmpty()) {
                add("modelSelection: duplicate model ids ${dupes.joinToString()}; only the first of each is used")
            }
            val default = ms.defaultTaskModel.trim()
            if (default.isNotBlank() && enabled.none { it.id.trim() == default }) {
                add("modelSelection: defaultTaskModel '$default' is not an enabled model id; " +
                    "the first enabled model will be used instead")
            }
            for (choice in enabled) {
                addAll(endpointWarnings("modelSelection.models['${choice.id}']", choice.llm))
            }
        }

        // ApiServer checks again with real address resolution when it binds
        if (config.api.enabled && config.api.bindAddress !in LOOPBACK && config.api.authKey.isBlank()) {
            add("api: bound to '${config.api.bindAddress}' with no authKey; anyone on the " +
                "network can control the bot (set api.authKey or bind 127.0.0.1)")
        }

        val allEndpoints = listOfNotNull(config.llm, config.taskLlm, config.rpLlm) +
            config.modelSelection.models.filter { it.enabled }.map { it.llm }
        if (!config.api.enabled && allEndpoints.any { it.acpExposeTools }) {
            add("acpExposeTools is set but api.enabled=false; the MCP tool endpoint is served " +
                "by the API server, so the ACP agent would get no tools (set api.enabled=true)")
        }

        val voice = config.voice
        if (voice.enabled) {
            if (voice.listen !in setOf("all", "allow", "off")) add("voice: unknown listen '${voice.listen}' (use all, allow or off)")
            if (voice.reply !in setOf("nearby", "mirror", "voice", "chat", "both")) add("voice: unknown reply '${voice.reply}' (use nearby, mirror, voice, chat or both; nearby assumed)")
            if (voice.listen != "off") SpeechProviders.problem(voice.stt)?.let { add("voice.stt: $it (players are not transcribed)") }
            SpeechProviders.problem(voice.tts)?.let { add("voice.tts: $it (the bot cannot talk)") }
            if (voice.listen == "allow" && voice.allow.isEmpty()) add("voice: listen is 'allow' but the allow list is empty (nobody is transcribed)")
        }

        val v = config.vision
        if (v.enabled) {
            if (v.resolution !in setOf("360p", "480p", "720p")) {
                add("vision: unknown resolution '${v.resolution}' (use 360p, 480p, or 720p; 480p assumed)")
            }
            if (v.jpegQuality !in 1..100) {
                add("vision: jpegQuality ${v.jpegQuality} out of range (use 1..100)")
            }
            if (v.threads < 1) {
                add("vision: threads must be >= 1")
            }
            if (v.maxDistance < 16) {
                add("vision: maxDistance ${v.maxDistance} is below 16; frames will show almost nothing")
            }
            if (v.captureIntervalMs in 1..249) {
                add("vision: captureIntervalMs ${v.captureIntervalMs} is very aggressive; rendering " +
                    "may not keep up (use >= 250, or 0 for on-demand only)")
            }
            if (v.source !in setOf("auto", "raycast", "screenshot")) {
                add("vision: unknown source '${v.source}' (use auto, raycast, or screenshot)")
            }
            if (v.renderMode !in setOf("eco", "standard", "heavy")) {
                add("vision: unknown renderMode '${v.renderMode}' (use eco, standard, or heavy; eco assumed)")
            }
            if (v.llmAttach !in setOf("off", "tool", "auto")) {
                add("vision: unknown llmAttach '${v.llmAttach}' (use off, tool, or auto)")
            }
            val taskEndpoints = listOfNotNull(config.taskLlm ?: config.llm) +
                (if (config.modelSelection.enabled)
                    config.modelSelection.models.filter { it.enabled }.map { it.llm }
                else emptyList())
            if (v.llmAttach != "off" && taskEndpoints.none { it.supportsVision }) {
                add("vision: llmAttach='${v.llmAttach}' but no Task endpoint has supportsVision=true; " +
                    "no frame will ever reach a model (mark the vision-capable endpoint)")
            }
        }

        addAll(decisionWarnings(config, env))
    }

    private fun decisionWarnings(config: MindcraftConfig, env: (String) -> String?): List<String> = buildList {
        val d = config.decisions
        if (!d.enabled) return@buildList
        HttpDecisionClient.create(d, env = env).second?.let { add("decisions: $it (decisions stay off)") }
        if (d.attachVision && !config.vision.enabled) add("decisions: attachVision needs vision.enabled=true")
        if (d.minProbability !in 0.5..1.0) add("decisions: minProbability ${d.minProbability} should be within 0.5..1.0")
        if (d.minConfidence !in 0.0..1.0) add("decisions: minConfidence ${d.minConfidence} should be within 0..1")
    }

    fun unsafeWarnings(u: UnsafeConfig): List<String> = buildList {
        if (u.http.enabled) {
            add("UNSAFE: unsafe.http is on: the bot fetches URLs on its own (${u.http.methods.joinToString()}" +
                (if (u.http.allowHosts.isEmpty()) ", any public host" else ", hosts ${u.http.allowHosts.joinToString()}") +
                (if (u.http.allowPrivateNetwork) ", INCLUDING this computer and the local network" else "") + ")")
            val bad = u.http.methods.map { it.trim().uppercase() } - setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
            if (bad.isNotEmpty()) add("unsafe.http.methods: ${bad.joinToString()} are not HTTP methods it sends")
        }
        if (u.webSearch.enabled) {
            add("UNSAFE: unsafe.webSearch is on: the bot searches the web with ${u.webSearch.provider}")
            when (u.webSearch.provider.trim().lowercase()) {
                "searxng" -> if (u.webSearch.url.isBlank()) add("unsafe.webSearch: searxng needs url (your instance, with the json format enabled)")
                "brave" -> if (u.webSearch.apiKey.isBlank()) add("unsafe.webSearch: brave needs apiKey")
                "openrouter" -> {}
                else -> add("unsafe.webSearch.provider '${u.webSearch.provider}' is not searxng, brave or openrouter")
            }
        }
        if (u.workspace.enabled) add("UNSAFE: unsafe.workspace is on: the bot writes files in " +
            u.workspace.dir.ifBlank { "<gameDir>/mindcraft/workspace" } + (if (u.workspace.allowRun) " and runs its scripts from there" else ""))
    }

    private fun endpointWarnings(path: String, llm: LlmConfig): List<String> = buildList {
        val provider = LlmProviders.find(llm.provider)
        if (llm.provider.trim().lowercase() in setOf("gemini-cli", "geminicli", "gemini_cli")) {
            add("$path: the gemini-cli preset was removed; use provider \"antigravity\" (Google's ACP agent) or \"gemini\" (the API)")
        }
        if (provider?.kind == LlmProviders.Kind.REPLAY) {
            if (llm.replay.isBlank()) add("$path: provider 'replay' needs replay (a recorded transcript file)")
            else if (!Files.isRegularFile(Path.of(llm.replay))) add("$path: replay transcript '${llm.replay}' not found")
            return@buildList
        }
        if (provider?.kind == LlmProviders.Kind.ACP) {
            if (LlmProviders.resolveAcpCommand(llm).isBlank()) {
                add("$path: ACP provider '${provider.id}' has no launch command; set acpCommand " +
                    "(like \"claude-agent-acp\") or use a preset (claude-code, codex, antigravity)")
            }
            if (llm.nativeToolCalls && !llm.acpExposeTools) {
                add("$path: ACP agents return plain text, not native tool calls; set " +
                    "nativeToolCalls=false (inline tools) or acpExposeTools=true (MCP bridge), " +
                    "or no tool will ever be invoked")
            }
            if (llm.acpExposeTools && !llm.nativeToolCalls) {
                add("$path: acpExposeTools=true needs nativeToolCalls=true; otherwise the " +
                    "prompt still teaches !tool() prose, and calls would run twice (once live " +
                    "via MCP, once re-parsed from the reply)")
            }
            return@buildList
        }
        if (provider?.kind == LlmProviders.Kind.MINDCRAFT && llm.baseUrl.isBlank()) {
            add("$path: provider 'mindcraft' has no default server; set baseUrl to your endpoint's root URL")
        }
        if (provider == null && llm.baseUrl.isBlank()) {
            add("$path: unknown provider '${llm.provider}' with no baseUrl; every request will " +
                "fail (use a known provider id like ollama, lmstudio, openrouter, claude, or set baseUrl)")
        }
        if (llm.model.isBlank() && provider?.kind != LlmProviders.Kind.MINDCRAFT) {
            add("$path: model is blank; most endpoints reject requests without one")
        }
        if (provider != null && provider.requiresApiKey && llm.apiKey.isBlank()) {
            add("$path: provider '${provider.id}' requires an apiKey and none is set")
        }
    }
}
