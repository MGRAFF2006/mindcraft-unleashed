package org.mindcraftce.mindcraftUnleashed.client.persistence

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.DoubleAdder
import org.mindcraftce.mindcraftUnleashed.core.persistence.LoopUsage
import org.mindcraftce.mindcraftUnleashed.core.persistence.UsageFormat

class SessionLogger(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftSession")

    private val dir: Path
        get() = agent.dataDir.resolve("sessions")

    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    private val fileStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())

    @Volatile
    var file: Path? = null
        private set

    private var writer: BufferedWriter? = null
    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val writeFailureLogged = AtomicBoolean(false)
    private val callback: (BrainEvent) -> Unit = { onEvent(it) }

    // footer counters, updated from task, brain and mc tick threads
    private val taskTurns = AtomicInteger()
    private val taskUsage = LoopUsage()
    private val brainWakes = AtomicInteger()
    private val gatedWakes = AtomicInteger()
    private val brainUsage = LoopUsage()
    private val summaryUsage = LoopUsage()
    private val socialUsage = LoopUsage()
    private val reflectorUsage = LoopUsage()
    private val wakesByReason = ConcurrentHashMap<String, AtomicInteger>()
    private val actionsStarted = AtomicInteger()
    private val actionsCompleted = AtomicInteger()
    private val actionsInterrupted = AtomicInteger()
    private val actionsTimedOut = AtomicInteger()
    private val directivesIssued = AtomicInteger()
    private val goalsCompleted = AtomicInteger()
    private val decisionCalls = AtomicInteger()
    private val decisionCost = DoubleAdder()

    fun start() {
        // start() runs on every join including reconnects, only open and subscribe once
        if (!started.compareAndSet(false, true)) {
            raw("\n---- reconnected ${stamp.format(Instant.now())} ----")
            return
        }
        try {
            Files.createDirectories(dir)
            val f = dir.resolve("session-${fileStamp.format(Instant.now())}.log")
            file = f
            writer = Files.newBufferedWriter(f, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            raw("============================================================")
            raw("SESSION ${stamp.format(Instant.now())}")
            raw("bot=${agent.profile.name}   llm=${agent.config.llm.provider}/${agent.config.llm.model}")
            raw("server=${agent.config.server.address}:${agent.config.server.port}")
            raw("============================================================")
            BrainEventBus.subscribe(callback)
            logger.info("Session log: ${f.fileName}")
        } catch (e: Exception) {
            logger.error("Failed to start session log", e)
        }
    }

    fun close() {
        BrainEventBus.unsubscribe(callback)
        synchronized(lock) {
            try {
                writer?.apply {
                    write("\n" + footer())
                    write("---- session ended ${stamp.format(Instant.now())} ----\n")
                    flush()
                    close()
                }
            } catch (_: Exception) {
            }
            writer = null
        }
    }

    private fun footer(): String = buildString {
        appendLine("---- session summary ----")
        appendLine("task : ${taskUsage.summary()}, ${taskTurns.get()} turns")
        val wakes = wakesByReason.entries
            .sortedByDescending { it.value.get() }
            .joinToString(" ") { "${it.key}=${it.value.get()}" }
        appendLine("brain: ${brainUsage.summary()}, ${brainWakes.get()} wakes${if (wakes.isNotBlank()) " ($wakes)" else ""}" +
            if (gatedWakes.get() > 0) ", ${gatedWakes.get()} routine wakes passed by the decision gate" else "")
        if (summaryUsage.calls > 0) appendLine("history summaries: ${summaryUsage.summary()}")
        if (socialUsage.calls > 0) appendLine("social: ${socialUsage.summary()}")
        if (reflectorUsage.calls > 0) appendLine("reflector: ${reflectorUsage.summary()}")
        appendLine("actions: ${actionsStarted.get()} started, ${actionsCompleted.get()} completed, " +
            "${actionsInterrupted.get()} interrupted, ${actionsTimedOut.get()} timed out")
        appendLine("directives issued: ${directivesIssued.get()}   goals completed: ${goalsCompleted.get()}")
        if (decisionCalls.get() > 0) appendLine("decisions: ${decisionCalls.get()} calls, \$${decisionCost.sum().fixed(5)}")
    }

    // usage totals for /api/session?format=json
    fun totalsJson(): JsonObject = buildJsonObject {
        put("task", taskUsage.toJson())
        put("brain", brainUsage.toJson())
        put("summary", summaryUsage.toJson())
        put("social", socialUsage.toJson())
        put("reflector", reflectorUsage.toJson())
        putJsonObject("decisions") {
            put("calls", decisionCalls.get())
            put("cost_usd", decisionCost.sum())
        }
        val costs = listOfNotNull(
            taskUsage.knownCostUsd(),
            brainUsage.knownCostUsd(),
            summaryUsage.knownCostUsd(),
            socialUsage.knownCostUsd(),
            reflectorUsage.knownCostUsd(),
            decisionCost.sum().takeIf { it > 0 }
        )
        put("cost_usd", if (costs.isEmpty()) null else costs.sum())
        put("task_turns", taskTurns.get())
        put("brain_wakes", brainWakes.get())
        put("brain_gated", gatedWakes.get())
    }

    // counts every event type, including ones omitted from the text log
    private fun tally(ev: BrainEvent) {
        val d = ev.data
        when (ev.type) {
            "turn_start" -> taskTurns.incrementAndGet()
            "llm_response" -> taskUsage.record(d)
            "llm_summary" -> summaryUsage.record(d)
            "social_reply", "social_silent", "social_escalate" -> socialUsage.record(d)
            "reflection_done" -> reflectorUsage.record(d)
            "brain_turn_start" -> {
                brainWakes.incrementAndGet()
                wakesByReason.computeIfAbsent(d["reason"] ?: "?") { AtomicInteger() }.incrementAndGet()
            }
            "brain_turn_end" -> brainUsage.record(d, calls = d["llm_calls"]?.toIntOrNull() ?: 0)
            "brain_gated" -> if (d["brain_call"] == "false") gatedWakes.incrementAndGet()
            "action_start" -> actionsStarted.incrementAndGet()
            "action_complete" -> actionsCompleted.incrementAndGet()
            "action_error" ->
                if (d["error"]?.contains("timed out") == true) actionsTimedOut.incrementAndGet()
                else actionsInterrupted.incrementAndGet()
            "brain_tool_call" -> when (d["tool_name"]) {
                "directTask" -> directivesIssued.incrementAndGet()
                "goalComplete" -> goalsCompleted.incrementAndGet()
            }
            "tool_call" -> if (d["tool_name"] == "goalComplete") goalsCompleted.incrementAndGet()
            "decision" -> {
                decisionCalls.incrementAndGet()
                d["cost_usd"]?.toDoubleOrNull()?.let { decisionCost.add(it) }
            }
        }
    }

    fun readText(): String = file?.let { runCatching { Files.readString(it) }.getOrNull() } ?: ""

    private fun onEvent(ev: BrainEvent) {
        tally(ev)
        val d = ev.data
        val body: String = when (ev.type) {
            "turn_start" -> buildString {
                append("+-- turn  <${d["sender"] ?: "?"}>")
                d["budget"]?.takeIf { it.isNotBlank() }?.let { append("  budget=$it") }
                d["goal"]?.takeIf { it.isNotBlank() }?.let { append("  goal=\"${flat(it, 60)}\"") }
                d["message"]?.takeIf { it.isNotBlank() && it != "(system event)" }
                    ?.let { append("  msg=\"${flat(it, 80)}\"") }
            }
            "turn_end" -> buildString {
                append("+-- end (${d["commands_run"] ?: "?"}")
                d["budget"]?.takeIf { it.isNotBlank() }?.let { append("/$it") }
                append(" cmds)")
                d["goal_in_progress"]?.takeIf { it.isNotBlank() }?.let { append("  goal-> \"${flat(it, 60)}\"") }
            }
            "message_received" -> "  msg  ${d["sender"] ?: "?"}> ${flat(d["content"] ?: "", 220)}"
            "thinking" -> block(if (d["is_parsed_think"] == "false") "think" else "reasoning", d["content"] ?: "")
            "response_text" -> block("say", d["content"] ?: "")
            "chat_sent" -> "  chat>  ${flat(d["message"] ?: "", 220)}"
            "voice_transcript" -> "  voice ${d["speaker"] ?: "?"}> ${flat(d["text"] ?: "", 220)}" +
                (d["consumedBy"]?.let { "  (taken by pack $it)" } ?: "") + (d["levels"]?.let { "  [$it]" } ?: "")
            "acp_tool" -> if (d["phase"] == "start") return else
                "  agent[${d["lane"]}] ${d["title"]} ${d["phase"]} (${d["seconds"]}s)" + (d["result"]?.takeIf { it.isNotEmpty() }?.let { ": " + flat(it, 160) } ?: "")
            "acp_turn" -> "  agent[${d["lane"]}] turn ${d["error"] ?: d["stop"]} ${d["seconds"]}s, ${d["tools"]} tool calls, session ${d["session"]} (+${d["messages"]} messages)"
            "voice_dropped" -> "  voice [dropped] ${d["speaker"] ?: "?"}> ${flat(d["text"] ?: "", 160)}  (${d["reason"] ?: "noise"}" +
                (d["levels"]?.let { "; $it" } ?: "") + ")"
            "voice_speak" -> "  voice>  ${flat(d["text"] ?: "(clip)", 220)}"
            "voice_speech_done" -> d["error"]?.let { "  voice [error] not spoken: $it" } ?: if (d["interrupted"] == "true") "  voice [cut off]" else return
            "tool_call" -> "  -> ${d["tool_name"] ?: "?"}(${flat(d["arguments"] ?: "", 200)})"
            "tool_result" -> "  <- ${d["tool_name"] ?: "?"}: ${flat(d["result"] ?: "", 400)}"
            "llm_response" -> buildString {
                append("  llm  ${UsageFormat.line(d)}")
                d["model"]?.takeIf { it.isNotBlank() }?.let { append("  model=$it") }
                d["finish_reason"]?.takeIf { it.isNotBlank() }?.let { append("  [$it]") }
            }
            "llm_summary" -> "  summary llm ${UsageFormat.line(d)} (Task history folded)"
            "brain_turn_end" -> buildString {
                append("  brain llm ${UsageFormat.line(d)}")
                append(" (${d["reason"] ?: "?"}")
                d["tools"]?.takeIf { it.isNotBlank() }?.let { append(": $it") }
                append(")")
            }
            "brain_gated" -> "  gate ${d["reason"] ?: "?"}: ${d["status"] ?: "?"}" + if (d["brain_call"] == "false") " (no Brain call)" else " -> Brain"
            "brain_tool_call" -> "  B-> ${d["tool_name"] ?: "?"}(${flat(d["arguments"] ?: "", 200)})"
            "brain_tool_result" -> "  B<- ${d["tool_name"] ?: "?"}: ${flat(d["result"] ?: "", 300)}"
            "brain_thinking" -> block("brain-think", d["content"] ?: "")
            "brain_error" -> "  BRAIN ERROR: ${flat(d["message"] ?: "", 300)}"
            "brain_cooldown" -> "  brain cooldown ${d["seconds"] ?: "?"}s (re-task loop guard)"
            "self_prompt" -> "  self-prompt: ${flat(d["goal"] ?: "", 120)}"
            "night_cover" -> "  night cover: ${flat(d["state"] ?: "?", 160)}"
            "flee" -> "  retreat: ${flat(d["from"] ?: "?", 48)} (${flat(d["reason"] ?: "?", 120)})"
            "mode_triggered" -> "  mode: ${d["mode_name"] ?: "?"}"
            "counterattack" -> if (d["critical_attempt"] == "true") "  critical attempt: ${d["target"] ?: "?"}" else return
            "death" -> "  death: ${flat(d.values.joinToString(" "), 140)}"
            "paused" -> "  paused before ${d["pending_tool"] ?: "?"}(${flat(d["pending_args"] ?: "", 120)})"
            "resumed" -> "  resumed: ${d["action"] ?: "?"}"
            "error" -> "  ERROR: ${flat(d["message"] ?: "", 300)}"
            "decision" -> "  decision ${d["purpose"] ?: "?"}: ${d["answers"] ?: ""}  [${d["latency_ms"] ?: "?"}ms]"
            "decision_error" -> "  decision ${d["purpose"] ?: "?"} failed: ${flat(d["message"] ?: "", 200)}"
            "budget_warning" -> "  \$ budget: ${d["limit"]} at 80% (${d["used"]} of ${d["max"]})"
            "budget_paused" -> "  \$ budget: ${d["limit"]} used up (${d["used"]} of ${d["max"]}); Brain and Task paused"
            "budget_resumed" -> "  \$ budget: calls resume"
            "reset" -> "  reset (goals, memory, relationships, history and directives cleared)"
            "replay_exhausted" -> "  replay transcript has no more ${d["role"] ?: "?"} replies"
            "chat_ignored" -> "  ignored ${d["sender"] ?: "?"}> ${flat(d["content"] ?: "", 160)}"
            "social_reply" -> "  social> ${d["sender"] ?: "?"}: ${flat(d["reply"] ?: "", 200)}  ${UsageFormat.line(d)}"
            "social_silent" -> "  social [silent] ${d["sender"] ?: "?"}> ${flat(d["message"] ?: "", 160)}  ${UsageFormat.line(d)}"
            "social_escalate" -> "  social -> Brain (${d["sender"] ?: "?"})  ${UsageFormat.line(d)}"
            "reflection_done" -> "  reflect [${d["trigger"] ?: "?"}]: ${flat(d["episode"]?.ifBlank { "(no episode)" } ?: "(no episode)", 200)}  ${UsageFormat.line(d)}"
            "rp_suppressed" -> if (d["by"] == "decision") "  not worth saying: ${flat(d["intended"] ?: "", 160)}" else return
            // counted but not written: llm_token, llm_request, status_update, action_*, rp_transform, brain_turn_start
            else -> return
        }
        if (body.isBlank()) return
        raw("${clock.format(Instant.ofEpochMilli(ev.timestamp))}  $body")
    }

    private fun flat(s: String, max: Int): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length > max) one.take((max - 3).coerceAtLeast(0)) + "..." else one
    }

    private fun block(label: String, content: String, cap: Int = 8000): String {
        val text = content.trim().let { if (it.length > cap) it.take((cap - 3).coerceAtLeast(0)) + "..." else it }
        if (text.isEmpty()) return ""
        val indented = text.lines().joinToString("\n") { "        $it" }
        return "  $label\n$indented"
    }

    private fun raw(text: String) {
        val w = writer ?: return
        synchronized(lock) {
            try {
                w.write(text)
                w.write("\n")
                w.flush()
            } catch (e: Exception) {
                if (writeFailureLogged.compareAndSet(false, true)) {
                    logger.warn("Session transcript writes are failing ({}); transcript will be incomplete", e.toString())
                }
            }
        }
    }
}
