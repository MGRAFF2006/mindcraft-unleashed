package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.llm.LlmProvider
import org.mindcraftce.mindcraftUnleashed.client.llm.LlmTranscripts
import org.mindcraftce.mindcraftUnleashed.client.training.TrainingService
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetGuard
import org.mindcraftce.mindcraftUnleashed.core.agent.ModelDemand
import org.mindcraftce.mindcraftUnleashed.core.agent.ModelRouter
import org.mindcraftce.mindcraftUnleashed.core.agent.RoleModelRouter
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.CallerTaggedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmTuning
import java.util.UUID

internal class LlmRoster(
    private val config: MindcraftConfig,
    private val botName: String,
    private val budget: BudgetGuard,
    private val training: TrainingService,
    private val withProfile: (LlmConfig) -> LlmConfig,
    private val frameSource: (ByteArray) -> String?,
) {
    val session = UUID.randomUUID().toString()

    private fun tuning(loop: String) = LlmTuning(promptCacheKey = LlmTuning.cacheKey(botName, loop), loop = loop)
    private fun metered(c: LlmClient): LlmClient = BudgetedLlmClient(c, budget)
    private fun tagged(c: LlmClient, role: String): LlmClient = CallerTaggedLlmClient(c, LlmCaller(role, botName, session, frameSource))
    private fun forRole(base: LlmClient, role: String, cfg: LlmConfig) =
        tagged(metered(training.wrap(LlmTranscripts.forRole(base, config.llm, role), role) { cfg }), role)

    class Llms(
        val brainConfig: LlmConfig, val taskConfig: LlmConfig, val rpConfig: LlmConfig,
        val brainBase: LlmClient, val taskBase: LlmClient, val rpBase: LlmClient,
        val socialBase: LlmClient, val reflectorBase: LlmClient,
        val brain: LlmClient, val task: LlmClient, val rp: LlmClient,
        val social: LlmClient, val reflector: LlmClient, val summary: LlmClient,
        val router: ModelRouter,
        val brainRouter: RoleModelRouter,
        val rpRouter: RoleModelRouter,
        val socialRouter: RoleModelRouter,
        val reflectorRouter: RoleModelRouter
    )

    fun build(prev: Llms?): Llms {
        val brainCfg = withProfile(config.llm)
        val taskCfg = config.taskLlm?.let(withProfile) ?: brainCfg
        val rpCfg = config.rpLlm?.let(withProfile) ?: brainCfg
        fun base(cfg: LlmConfig, prevCfg: LlmConfig?, prevBase: LlmClient?, loop: String) =
            prevBase?.takeIf { prevCfg == cfg } ?: LlmProvider.create(cfg, tuning(loop))
        val brainBase = base(brainCfg, prev?.brainConfig, prev?.brainBase, "brain")
        fun own(cfg: LlmConfig, prevCfg: LlmConfig?, prevBase: LlmClient?, loop: String) =
            base(cfg, prevCfg, prevBase?.takeIf { it !== prev?.brainBase }, loop)
        val taskBase = if (config.taskLlm != null || LlmProvider.usesTuning(brainCfg))
            own(taskCfg, prev?.taskConfig, prev?.taskBase, "task") else brainBase
        val rpBase = if (config.rpLlm != null || LlmProvider.usesTuning(brainCfg))
            own(rpCfg, prev?.rpConfig, prev?.rpBase, "rp") else brainBase
        val socialBase = if (config.rpLlm != null || LlmProvider.usesTuning(brainCfg))
            own(rpCfg, prev?.rpConfig, prev?.socialBase, "social") else brainBase
        val reflectorBase = if (config.rpLlm != null || LlmProvider.usesTuning(brainCfg))
            own(rpCfg, prev?.rpConfig, prev?.reflectorBase, "reflector") else brainBase
        val brain = forRole(brainBase, "brain", brainCfg)
        val task = forRole(taskBase, "task", taskCfg)
        val rp = forRole(rpBase, "rp", rpCfg)
        val social = forRole(socialBase, "social", rpCfg)
        val reflector = forRole(reflectorBase, "reflector", rpCfg)
        val router = ModelRouter(config.modelSelection, taskCfg, task) { choice ->
            tagged(metered(training.wrap(LlmProvider.create(choice, tuning("task")), "task") { choice }), "task")
        }
        val brainRouter = RoleModelRouter(config.brainModelSelection, brainCfg, brain) { choice ->
            forRole(LlmProvider.create(choice, tuning("brain")), "brain", choice)
        }
        val rpRouter = RoleModelRouter(config.rpModelSelection, rpCfg, rp) { choice ->
            forRole(LlmProvider.create(choice, tuning("rp")), "rp", choice)
        }
        val socialRouter = RoleModelRouter(config.rpModelSelection, rpCfg, social) { choice ->
            forRole(LlmProvider.create(choice, tuning("social")), "social", choice)
        }
        val reflectorRouter = RoleModelRouter(config.rpModelSelection, rpCfg, reflector) { choice ->
            forRole(LlmProvider.create(choice, tuning("reflector")), "reflector", choice)
        }
        val summaryFallback = forRole(taskBase, "summary", taskCfg)
        val summary = when {
            config.modelSelection.enabled && config.modelSelection.models.any { it.enabled } -> {
                val lightRouter = RoleModelRouter(config.modelSelection, taskCfg, summaryFallback) { choice ->
                    forRole(LlmProvider.create(choice, tuning("summary")), "summary", choice)
                }
                lightRouter.clientFor(ModelDemand.LIGHT)
            }
            brainRouter.active() -> {
                val lightBrainSummary = RoleModelRouter(config.brainModelSelection, brainCfg, summaryFallback) { choice ->
                    forRole(LlmProvider.create(choice, tuning("summary")), "summary", choice)
                }
                lightBrainSummary.clientFor(ModelDemand.LIGHT)
            }
            else -> summaryFallback
        }
        return Llms(
            brainCfg, taskCfg, rpCfg, brainBase, taskBase, rpBase, socialBase, reflectorBase,
            brain, task, rp, social, reflector, summary,
            router, brainRouter, rpRouter, socialRouter, reflectorRouter
        )
    }
}
