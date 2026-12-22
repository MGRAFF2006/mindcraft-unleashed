package org.mindcraftce.mindcraftUnleashed.client.tools

import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.*
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BasePlanTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.*
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.*
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSchemas

object ToolRegistry {
    private val tools = LinkedHashMap<String, Tool>()

    @Synchronized fun register(tool: Tool) { tools[tool.name] = tool }
    @Synchronized fun unregister(name: String) { tools.remove(name) }
    @Synchronized fun get(name: String): Tool? = tools[name]
    @Synchronized fun all(): Collection<Tool> = tools.values.toList()

    @Synchronized fun registerDefaults() {
        tools.clear()
        // no stats/inventory/entity query tools, every turn's snapshot already has that
        register(FindBlocksTool)
        register(PathStatusTool)
        register(ChatTool)
        register(SpeakTool)
        register(StopTool)
        register(TaskDoneTool)
        register(TaskBlockedTool)
        register(FindToolsTool)
        register(UseToolTool)
        register(ScriptApiTool)
        register(RequestToolsTool)
        register(RememberTool)
        register(RecallTool)
        register(ForgetTool)
        register(BasePlanTool)
        register(RecipeTool)
        register(ReportGapTool)
        register(KnowledgeTool)
        register(AskResearcherTool)
        register(BlockInfoTool)
        register(ScanAreaTool)
        register(InspectNetworkTool)
        register(ReadSignTool)
        register(ListTradesTool)
        // unregistered again in Agent.start() unless vision allows it
        register(CaptureViewTool)
        register(SetGoalTool)
        register(GoalCompleteTool)
        register(AddSubGoalTool)
        register(GoalProgressTool)
        register(PauseGoalTool)
        register(ResumeGoalTool)
        register(GoToBlockTool)
        register(GoToBlockTypeTool)
        register(GoToPlayerTool)
        register(GoToYLevelTool)
        register(GoToWaypointTool)
        register(FollowPlayerTool)
        register(ElytraFlyTool)
        register(ExploreTool)
        register(MineTool)
        register(ObtainTool)
        register(FarmTool)
        register(CollectTool)
        register(HuntEntityTool)
        register(FishTool)
        register(FleeTool)
        register(KiteTool)
        register(ThrowItemTool)
        register(PlaceBlockTool)
        register(ActivateBlockTool)
        register(UseItemOnBlockTool)
        register(CraftTool)
        register(SmeltTool)
        register(EnchantTool)
        register(EatTool)
        register(EquipTool)
        register(DropTool)
        register(ContainerTool)
        register(SleepTool)
        register(ShelterTool)
        register(UseItemTool)
        register(LookAtTool)
        register(RunScriptTool)
        register(SaveSkillTool)
        register(EnvironmentTool)
        register(HttpRequestTool)
        register(WebSearchTool)
        register(WorkspaceTool)
        register(InteractEntityTool)
        register(TradeTool)
        register(PiglinBarterTool)
        register(SmithNetheriteTool)
        register(TravelToDimensionTool)
        register(MoveVerticalTool)
        register(BridgeTool)
        register(FillAreaTool)
        register(BuildTool)
    }

    @Synchronized fun toSchemas(allowed: Set<String>? = null): List<ToolSchema> =
        schemasFor(tools.values.filter { allowed == null || it.name in allowed })

    fun schemasFor(list: Collection<Tool>): List<ToolSchema> = ToolSchemas.schemasFor(list)
    fun signatureLines(list: Collection<Tool>): String = ToolSchemas.signatureLines(list)

    fun nativeDocString(directiveMode: Boolean = false): String {
        val tail = if (directiveMode) {
            "- Never chat or narrate to players (the Brain owns chat and goals). For specialist, mod-pack,\n" +
                "  or saved-skill tools not in your core schema, call findTools(query) and invoke via useTool(name, args)."
        } else {
            "- To talk to players call chat(\"...\"). Plain prose with no tool call is also sent to chat."
        }
        return """
            |HOW TO ACT - you do everything in the world through the provided tools (native tool calls):
            |- Use ONLY the provided tools, with exactly the listed names and parameters. Never invent a
            |  tool or an argument, and never describe an action in prose instead of calling its tool.
            |- You may call several tools in one reply; they run in order and you get every result back
            |  before continuing. Chain prerequisites instead of stopping to wait.
            |- Block, item and entity names are snake_case with no "minecraft:" prefix
            |  (oak_log, diamond_ore, crafting_table, zombie).
            |$tail
        """.trimMargin()
    }

    @Synchronized fun toDocString(allowed: Set<String>? = null, directiveMode: Boolean = false): String {
        val list = signatureLines(tools.values.filter { allowed == null || it.name in allowed }.sortedBy { it.name })
        val chatRule = if (directiveMode) {
            "- Never chat or narrate to players (the Brain owns chat and goals). For specialist, mod-pack,\n" +
                "  or saved-skill tools not listed below, call !findTools(query=\"...\") and !useTool(name=\"...\", args='{...}')."
        } else {
            "- To talk to players use !chat(\"...\"). Plain text with no \"!\" is also sent to chat, but if\n" +
                "  your reply contains ANY tool call only the tools run that turn -- so to act AND talk in the\n" +
                "  same reply, include a !chat(\"...\") call."
        }
        val exampleChat = if (directiveMode) "" else "\n    !chat(\"On my way!\")"
        return """
            |HOW TO CALL TOOLS - this is how you do everything in the world:
            |Write each tool call on its own line, starting with "!", with arguments in parentheses in
            |the order listed. Numbers go bare; text goes in quotes. Examples:
            |    !mine("diamond_ore", 5)
            |    !goToBlockType("chest")
            |    !craft("stick", 4)$exampleChat
            |If you are unsure of the argument order, use name=value pairs instead:
            |    !mine(block="iron_ore", count=8)
            |Rules:
            |- Use ONLY the tools listed below, with exactly these names and parameters. Never invent a
            |  tool or an argument that is not listed.
            |- Arguments in [brackets] are optional; everything else is required.
            |- You may issue several calls in one reply (one per line); they run top-to-bottom and you
            |  get every result back before continuing. Chain prerequisites instead of stopping to wait.
            |- Block, item and entity names are snake_case with no "minecraft:" prefix
            |  (oak_log, diamond_ore, crafting_table, zombie).
            |$chatRule
            |
            |AVAILABLE TOOLS:
            |$list
        """.trimMargin()
    }
}
