package org.mindcraftce.mindcraftUnleashed.client.hud

import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

class HudFeed {
    private val lock = Any()

    private val streamBuf = StringBuilder()
    @Volatile var streamTail: String = ""
        private set
    @Volatile var lastTokenAt: Long = 0L
        private set
    @Volatile var taskThought: String = ""
        private set
    @Volatile var taskLastTool: String = ""
        private set

    @Volatile var brainBusy: Boolean = false
        private set
    @Volatile var brainReason: String = ""
        private set
    @Volatile var brainThought: String = ""
        private set
    @Volatile var brainLastTool: String = ""
        private set

    @Volatile var lastRpAt: Long = 0L
        private set

    data class FeedEntry(val time: Long, val label: String, val text: String, val color: Int)
    data class Alert(val time: Long, val title: String, val text: String, val color: Int, val routine: Boolean = false)

    private val activity = ArrayDeque<FeedEntry>()
    private val alerts = ArrayDeque<Alert>()

    fun subscribe() = BrainEventBus.subscribe(::onEvent)
    fun unsubscribe() = BrainEventBus.unsubscribe(::onEvent)

    fun activitySnapshot(): List<FeedEntry> = synchronized(lock) { activity.toList() }
    fun alertsSnapshot(includeRoutine: Boolean = true): List<Alert> = synchronized(lock) {
        if (includeRoutine) alerts.toList() else alerts.filterNot { it.routine }
    }

    private fun pushActivity(label: String, text: String, color: Int) = synchronized(lock) {
        activity.addLast(FeedEntry(System.currentTimeMillis(), label, text.replace('\n', ' ').trim(), color))
        while (activity.size > 40) activity.removeFirst()
    }

    private fun pushAlert(title: String, text: String, color: Int, routine: Boolean = false) = synchronized(lock) {
        alerts.addLast(Alert(System.currentTimeMillis(), title, text.replace('\n', ' ').trim(), color, routine))
        while (alerts.size > 8) alerts.removeFirst()
    }

    private fun onEvent(e: BrainEvent) {
        val d = e.data
        val nowMs = System.currentTimeMillis()
        when (e.type) {
            "llm_request", "turn_start" -> synchronized(lock) {
                streamBuf.setLength(0)
                streamTail = ""
            }
            "llm_token" -> {
                val t = d["text"] ?: return
                synchronized(lock) {
                    streamBuf.append(t)
                    if (streamBuf.length > 4000) streamBuf.delete(0, streamBuf.length - 4000)
                    streamTail = streamBuf.takeLast(260).toString()
                }
                lastTokenAt = nowMs
            }
            "thinking", "response_text" -> d["content"]?.takeIf { it.isNotBlank() }?.let { taskThought = it.trim() }
            "tool_call" -> {
                val name = d["tool_name"] ?: return
                taskLastTool = name
                pushActivity(name, argPreview(d["arguments"]), HudTheme.SYS)
            }
            "tool_result" -> {
                val name = d["tool_name"] ?: "tool"
                val res = d["result"] ?: ""
                val bad = d["status"] in setOf("failed", "blocked") || res.contains("failed", true)
                pushActivity(name, firstLine(res), if (bad) HudTheme.RED else HudTheme.RP)
            }
            "action_error" -> {
                val name = d["action_name"] ?: "action"
                pushActivity(name, d["error"] ?: "error", HudTheme.RED)
            }
            "chat_sent" -> d["message"]?.let { pushActivity("speak", it, HudTheme.RP) }
            "self_prompt" -> pushActivity("self-prompt", d["goal"] ?: "", HudTheme.VIOLET)

            "brain_turn_start" -> {
                brainBusy = true
                brainReason = d["reason"] ?: ""
            }
            "brain_thinking" -> d["content"]?.takeIf { it.isNotBlank() }?.let { brainThought = it.trim() }
            "brain_tool_call" -> d["tool_name"]?.let {
                brainLastTool = it
                pushActivity("brain:$it", "", HudTheme.BRAIN)
            }
            "brain_turn_end", "brain_cooldown" -> brainBusy = false
            "brain_error" -> {
                brainBusy = false
                d["message"]?.let { pushAlert("BRAIN ERROR", it, HudTheme.RED) }
            }

            "rp_transform" -> lastRpAt = nowMs

            "death" -> pushAlert("DEATH", d["cause"] ?: "you died", HudTheme.RED)
            "mode_triggered" -> d["mode_name"]?.let {
                val routine = it == "equipGear" || it == "autoEat" || it == "torchPlace" || it == "autoCollect"
                pushAlert(it, "mode engaged", HudTheme.VIOLET, routine)
            }
            "error" -> d["message"]?.let { pushAlert("ERROR", it, HudTheme.RED) }
            "paused" -> pushAlert("PAUSED", "awaiting intervention", HudTheme.GOLD)
        }
    }

    private fun firstLine(s: String): String = s.lineSequence().firstOrNull()?.trim().orEmpty().take(120)

    private fun argPreview(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "{}") return ""
        return raw.removePrefix("{").removeSuffix("}").replace("\"", "").take(60)
    }
}
