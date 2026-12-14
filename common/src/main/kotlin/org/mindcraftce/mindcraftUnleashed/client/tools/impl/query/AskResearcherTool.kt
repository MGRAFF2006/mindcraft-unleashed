package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.KnowledgeIndex
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchQuestions
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchStatus
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object AskResearcherTool : Tool {
    override val name = "askResearcher"
    override val description = "Ask the research bot, which tries mods' blocks in a private world, about a modded item, block or " +
        "system (only while a research bot runs). Name the item when there is one: it researches that next. Returns what it " +
        "already observed, or queues the question; the answer arrives as a note within a minute or two, so carry on meanwhile. " +
        "Try knowledge(query) first"
    override val parameters = listOf(
        ToolParameter("question", "string", "What you want to know, in one sentence"),
        ToolParameter("item", "string", "The item or block it is about (id or display name)", required = false),
        ToolParameter("mod", "string", "The mod it is about (its id)", required = false),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val question = args.stringArg("question")?.trim()?.takeIf { it.isNotEmpty() } ?: return "askResearcher needs a question"
        val researcher = ResearchStatus.active() ?: return "No research bot is running (it is added with `mindcraft research add`). Use knowledge(query) or webSearch."
        if (agent.config.research.enabled) return "You are the research bot; look it up with knowledge(query)."
        val item = args.stringArg("item")?.let { ItemNames.resolve(it) ?: return "No item named '$it'" }?.toString()
        val mod = args.stringArg("mod")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: item?.substringBefore(':')
        if (item != null) {
            val card = agent.knowledge.cards().firstOrNull { it.id == item }
            if (card != null && card.confidence != "facts") return "The research bot already tried it:\n" + agent.knowledge.format(KnowledgeIndex.cardDoc(card))
        }
        val q = ResearchQuestions.ask(agent.profile.name, question, item, mod)
            ?: return "You already have five open questions for the research bot; wait for its answers."
        val where = researcher.current?.let { " (it is trying $it now)" }.orEmpty()
        return "Asked ${researcher.bot}$where, question ${q.id}. Its answer arrives as a note, usually within a minute or two; " +
            "carry on meanwhile, or call pauseGoal(waitingOn=\"${q.id}\") to park a blocked goal until it answers."
    }
}
