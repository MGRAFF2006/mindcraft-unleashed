package org.mindcraftce.mindcraftUnleashed.client.platform

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.OperatorSession
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.hud.HudManager
import org.mindcraftce.mindcraftUnleashed.client.hud.HudMode
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.client.hud.displayGoal
import org.mindcraftce.mindcraftUnleashed.client.hud.singleLine
import org.mindcraftce.mindcraftUnleashed.client.hud.taskLabel

/** A private editor. No chat messages, commands or HTTP requests. */
internal class OperatorScreen private constructor(
    private val agent: Agent,
    private val scope: String,
) : Screen(Component.literal("Control Deck")) {
    companion object {
        // The last framebuffer can still contain a draft after closing the screen.
        @Volatile var privateFrame = false
            private set
        @Volatile var draftGeneration = 0L
            private set

        fun onHudFrame() {
            if (privateFrame && Minecraft.getInstance().currentScreen() !is OperatorScreen) privateFrame = false
        }

        fun open(client: Minecraft, agent: Agent?) {
            if (client.currentScreen() != null || client.player == null) return
            val scope = agent?.operator?.scope
            if (agent == null || scope == null) {
                client.gui.setOverlayMessage(Component.literal("Mindcraft is unavailable in this world."), false)
                return
            }
            client.showScreen(OperatorScreen(agent, scope))
        }
    }

    private val panelWidth get() = minOf(width - 16, 404)
    private val panelHeight get() = minOf(height - 16, 248)
    private val left get() = (width - panelWidth) / 2 + 10
    private val top get() = (height - panelHeight) / 2
    private val innerWidth get() = panelWidth - 20
    private val bottom get() = top + panelHeight

    private var showHabits = false
    private var showFairPlay = false
    private lateinit var editor: MultiLineEditBox
    private lateinit var review: Button
    private lateinit var run: Button
    private var draft = ""
    private var reviewed: String? = null
    private var feedback: String? = null

    override fun isPauseScreen() = false
    override fun setInitialFocus() = setInitialFocus(editor)

    override fun init() {
        editor = addRenderableWidget(MultiLineEditBox.builder()
            .setX(left).setY(top + 84)
            .setPlaceholder(Component.literal("Describe the goal…"))
            .setShowDecorations(false)
            .build(font, innerWidth, panelHeight - 164, Component.literal("Private goal")))
        editor.setCharacterLimit(OperatorSession.MAX_GOAL_LENGTH)
        editor.value = draft

        val half = (innerWidth - 4) / 2
        review = button("Review goal", left, bottom - 55, half) {
            reviewed = draft.trim()
            feedback = "Run goal replaces the current task. Edit to revise."
            updateButtons()
        }
        run = button("Run goal", left + half + 4, bottom - 55, half) {
            val goal = reviewed ?: return@button
            if (goal != draft.trim() || goal.length !in 1..OperatorSession.MAX_GOAL_LENGTH) return@button
            val error = agent.operator.goalError(scope)
            if (error != null) {
                feedback = error
                return@button
            }
            agent.operator.runGoal(goal)
            editor.value = ""
            feedback = "Goal sent."
        }
        editor.setValueListener {
            draft = it
            reviewed = null
            feedback = null
            updateButtons()
        }
        updateButtons()

        showFairPlay = agent.fairPlay || agent.inventoryOps.privateSurvivalHelper()
        showHabits = agent.privateAssists()
        val narrow = showFairPlay && innerWidth < 340
        val hudWidth = if (narrow) 86 else 104
        val habitsWidth = if (narrow) 92 else 124
        if (showFairPlay) {
            val width = innerWidth - hudWidth - 4 - if (showHabits) habitsWidth + 4 else 0
            val toggle = CycleButton.builder<Boolean>({ Component.literal(if (it) "On" else "Off") }, agent.fairPlay)
                .withValues(listOf(false, true))
                .create(left, top + 8, minOf(122, width), 20, Component.literal("Fair play")) { control, enabled ->
                    val refusal = if (agent !== ClientHooks.agent || agent.operator.scope != scope) "World changed."
                        else agent.selectFairPlay(enabled)
                    if (refusal != null) control.setValue(agent.fairPlay)
                    feedback = refusal ?: if (enabled) "Search by sight for this session." else "Standard searches restored."
                }
            toggle.setTooltip(Tooltip.create(Component.literal(
                "Find resources by sight and mine short tunnels. Switch between tasks. Movement and safety still use terrain."
            )))
            addRenderableWidget(toggle)
        }

        addRenderableWidget(CycleButton.builder<HudMode>({ Component.literal(it.label) }, HudManager.display.mode)
            .withValues(HudMode.entries)
            .create(left + innerWidth - hudWidth, top + 8, hudWidth, 20, Component.literal("HUD")) { _, mode ->
                HudManager.display.mode = mode
            })

        if (showHabits) {
            val habits = agent.playerHabits
            val toggle = CycleButton.builder<Boolean>({ Component.literal(if (it) "On" else "Off") }, habits.enabled)
                .withValues(listOf(true, false))
                .create(left + innerWidth - hudWidth - 4 - habitsWidth, top + 8, habitsWidth, 20, Component.literal(if (narrow) "Habits" else "Player habits")) { control, enabled ->
                    if (agent === ClientHooks.agent && agent.operator.scope == scope && agent.privateAssists()) {
                        habits.enabled = enabled
                    } else {
                        control.setValue(habits.enabled)
                        control.active = false
                        feedback = "Session changed. Reopen Mindcraft."
                    }
                }
            val behavior = agent.config.behavior
            val lighting = when {
                !behavior.torchPlace -> "Torch placing is off in Behavior."
                !behavior.baritoneAllowPlace -> "Block placement is disabled."
                else -> "Light dark paths with carried torches."
            }
            toggle.setTooltip(Tooltip.create(Component.literal(
                "$lighting Toggle travel setup and refills for this session. Eating and defense stay independent."
            )))
            addRenderableWidget(toggle)
        }

        val side = innerWidth / 4
        button("Refresh worker", left, bottom - 30, innerWidth - 2 * side - 8) {
            feedback = if (agent.taskLoop.requestContextRefresh()) "Worker refresh queued." else "No active worker."
        }
        button("Stop", left + innerWidth - 2 * side - 4, bottom - 30, side) {
            agent.operator.stop()
            feedback = "Stopped. Goal progress saved."
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done")) { onClose() }
            .bounds(left + innerWidth - side, bottom - 30, side, 20).build())
    }

    private fun updateButtons() {
        review.active = reviewed == null && draft.isNotBlank()
        run.active = reviewed != null
    }

    private fun button(label: String, x: Int, y: Int, w: Int, action: () -> Unit): Button =
        addRenderableWidget(Button.builder(Component.literal(label)) {
            if (agent !== ClientHooks.agent || agent.operator.scope != scope) {
                feedback = "World changed. Reopen the Control Deck."
                return@builder
            }
            action()
        }.bounds(x, y, w, 20).build())

    override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        privateFrame = true
        draftGeneration++
        val p = Painter(ctx, font, System.currentTimeMillis())
        val right = left + innerWidth
        p.fill(left - 10, top, right + 10, bottom, 0xFA151917.toInt())
        if (!showFairPlay && !showHabits) p.text("Mindcraft", left, top + 14, HudTheme.FG0)

        fun row(label: String, value: String, y: Int) {
            p.text(label, left, y, HudTheme.FG1)
            val text = p.singleLine(value, innerWidth - 44)
            p.text(text, left + 44, y, HudTheme.FG0)
            if (text != value && mouseX in left + 44 until right && mouseY in y until y + p.lineH) {
                val lines = p.wrapLines(value, innerWidth - 20)
                ctx.setTooltipForNextFrame(lines.take((height - 24) / p.lineH), mouseX, mouseY)
            }
        }
        val goal = displayGoal(agent)
        row("Goal", goal ?: "No active goal", top + 36)
        val objective = agent.currentObjective
        if (!objective.isNullOrBlank() && objective != goal && agent.currentAction == null) {
            row("Task", taskLabel(objective, BrainEventBus.isPaused.get()), top + 49)
        } else row("Action", HudManager.actionText(agent), top + 49)

        p.text(if (reviewed == null) "New goal (private)" else "Review before running", left, top + 70, 0xFFB9E6BF.toInt())
        if (draft.isNotEmpty()) p.textRight("${draft.length} / ${OperatorSession.MAX_GOAL_LENGTH}", right, top + 70, HudTheme.FG1)
        feedback?.let { message ->
            p.wrapLines(message, innerWidth).take(2).forEachIndexed { i, line ->
                p.ordered(line, left, bottom - 77 + i * p.lineH, HudTheme.FG0)
            }
        }
        super.extractRenderState(ctx, mouseX, mouseY, partialTick)
    }
}
