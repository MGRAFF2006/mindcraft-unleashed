package org.mindcraftce.mindcraftUnleashed.client.platform

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.OperatorSession
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter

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
    private val panelHeight get() = minOf(height - 16, 282)
    private val left get() = (width - panelWidth) / 2 + 10
    private val top get() = (height - panelHeight) / 2
    private val innerWidth get() = panelWidth - 20
    private val bottom get() = top + panelHeight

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
            .setX(left).setY(top + 74)
            .setPlaceholder(Component.literal("What should the agent do?"))
            .setShowDecorations(false)
            .build(font, innerWidth, panelHeight - 174, Component.literal("Private goal")))
        editor.setCharacterLimit(OperatorSession.MAX_GOAL_LENGTH)
        editor.value = draft

        val half = (innerWidth - 4) / 2
        review = button("Review goal", left, bottom - 94, half) {
            reviewed = draft.trim()
            feedback = "Run goal will replace the current task. Edit to revise."
            updateButtons()
        }
        run = button("Run goal", left + half + 4, bottom - 94, half) {
            val goal = reviewed ?: return@button
            if (goal != draft.trim() || goal.length !in 1..OperatorSession.MAX_GOAL_LENGTH) return@button
            val error = agent.operator.goalError(scope)
            if (error != null) {
                feedback = error
                return@button
            }
            agent.operator.runGoal(goal)
            editor.value = ""
            feedback = "Goal sent to the agent."
        }
        editor.setValueListener {
            draft = it
            reviewed = null
            feedback = null
            updateButtons()
        }
        updateButtons()

        val side = innerWidth / 4
        button("Refresh worker", left, bottom - 54, innerWidth - 2 * side - 8) {
            feedback = if (agent.taskLoop.requestContextRefresh()) "Worker refresh queued." else "No active worker."
        }
        button("Stop", left + innerWidth - 2 * side - 4, bottom - 54, side) {
            agent.operator.stop()
            feedback = "Stopped. Goal progress saved."
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done")) { onClose() }
            .bounds(left + innerWidth - side, bottom - 54, side, 20).build())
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
        p.panel(left - 10, top, panelWidth, panelHeight, HudTheme.SYS)
        p.text("Control Deck", left, top + 10, HudTheme.SYS)
        p.textRight("Private input", left + innerWidth, top + 10, HudTheme.FG1)
        p.fill(left, top + 24, left + innerWidth, top + 25, HudTheme.LINE2)

        fun row(label: String, value: String, y: Int) {
            p.text(label, left, y, HudTheme.FG1)
            val text = value.replace('\n', ' ')
            val available = innerWidth - 44
            val visible = if (font.width(text) <= available) text else font.plainSubstrByWidth(text, available - 8) + "…"
            p.text(visible, left + 44, y, HudTheme.FG0)
        }
        row("Goal", agent.goalManager.getActiveGoal()?.description ?: "No active goal", top + 31)
        row("Action", agent.currentAction ?: agent.currentObjective ?: if (agent.isProcessing) "Thinking" else "Idle", top + 44)

        p.text(if (reviewed == null) "New goal" else "Review before running", left, top + 61, HudTheme.TASK)
        p.textRight("${draft.length} / ${OperatorSession.MAX_GOAL_LENGTH}", left + innerWidth, top + 61, HudTheme.FG1)
        p.text(feedback ?: "Only Run goal sends your draft to the agent.", left, bottom - 68, HudTheme.FG0)
        p.text("Defaults   E  Inventory    J  JourneyMap    F6  HUD", left, bottom - 26, HudTheme.FG1)
        p.text("Discuss plans in the browser dashboard.", left, bottom - 14, HudTheme.FG1)
        super.extractRenderState(ctx, mouseX, mouseY, partialTick)
    }
}
