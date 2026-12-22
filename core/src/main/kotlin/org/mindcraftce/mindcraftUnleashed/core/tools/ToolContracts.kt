package org.mindcraftce.mindcraftUnleashed.core.tools

import org.mindcraftce.mindcraftUnleashed.core.agent.EpisodicMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.KnowledgeCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.LoadoutPolicy
import org.mindcraftce.mindcraftUnleashed.core.agent.MemoryGrade
import org.mindcraftce.mindcraftUnleashed.core.agent.PlaceCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.RelocationPhase
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystyleState
import kotlin.math.roundToInt

open class ToolContract(
    override val name: String,
    override val description: String,
    override val parameters: List<ToolParameter> = emptyList(),
    override val isAction: Boolean = false
) : ToolSpec

object BrainToolContracts {
    val DIRECT_TASK = ToolContract("directTask",
        "Assign the Task agent one concrete objective to execute now, with a " +
            "short success check, constraints and optional extra tools. Replaces the current " +
            "directive; you do not need stopTask first. If the Task is mid-action and on track, " +
            "prefer wait() or injectNote() instead.",
        listOf(
            ToolParameter("objective", "string", "The concrete objective, like 'build a nether portal'"),
            ToolParameter("briefing", "string", "Success check and any known prerequisites. " +
                "Leave route and material choices to the worker unless specified.", required = false),
            ToolParameter("approach", "string", "Short approach/constraints guidance (optional)", required = false),
            ToolParameter("tools", "string", "Comma-separated tool names to pre-authorize in the Task's directive " +
                "(like trade, travelToDimension); the Task can also discover and call specialist/mod tools via findTools/useTool", required = false),
            ToolParameter("model", "string", "Optional Task model id from the configured model roster. " +
                "Omit it to use the default Task model.", required = false)
        ))

    val QUICK_ACTION_NAMES: List<String> = listOf(
        "goToPlayer", "goToWaypoint", "sleep", "eat", "equip", "drop"
    )

    val QUICK_ACTION = ToolContract("quickAction",
        "Run one short bounded atomic world action directly without spinning up a full Task turn. " +
            "Allowed actions and JSON args: goToPlayer({\"player\":\"...\"}), goToWaypoint({\"name\":\"...\"}), " +
            "sleep({}), eat({}), equip({\"item\":\"...\",\"slot\":\"...\"?}), drop({\"item\":\"...\",\"count\":N?}). " +
            "Preempts any currently running Task action. For continuous following (followPlayer), multi-step work, " +
            "crafting, mining, building, or anything else, use directTask instead.",
        listOf(
            ToolParameter(
                "action",
                "string",
                "Atomic action to execute immediately",
                enum = QUICK_ACTION_NAMES
            ),
            ToolParameter(
                "args",
                "string",
                "Optional JSON object string matching the action's parameters, like '{\"player\":\"Steve\"}', " +
                    "'{\"name\":\"home\"}', '{\"item\":\"oak_log\",\"count\":8}'",
                required = false
            )
        ))

    val INJECT_NOTE = ToolContract("injectNote",
        "Push a note/correction into the running Task's context so it adapts on " +
            "its next step, without stopping it.",
        listOf(ToolParameter("note", "string", "The note to inject into the Task's context")))

    val STOP_TASK = ToolContract("stopTask",
        "Stop the Task agent: abort its current action and clear its objective. " +
            "Use when it is stuck, or the work should be abandoned or replaced. Refused while the " +
            "current action is young or progressing, unless force=true.",
        listOf(ToolParameter("force", "boolean", "Bypass the young/progressing-action guard when you are " +
            "certain the action must be killed", required = false)))

    val SAY = ToolContract("say",
        "Speak to players in chat or voice. Write the exact line you want to say. " +
            "This is the only way you communicate with the world.",
        listOf(
            ToolParameter("message", "string", "What you want to convey"),
            ToolParameter("target", "string", "Player to address (optional; omit for general chat)", required = false),
            ToolParameter("voice", "boolean", "true: say it out loud on voice chat; false: type it in chat. Omit to answer " +
                "the way the player last talked to you (only matters when voice chat is available)", required = false)
        ))

    val ADJUST_TRUST = ToolContract("adjustTrust",
        "Change how much you trust a player (0-100, everyone starts at 50). This " +
            "updates your disposition toward them (hostile/rival/acquaintance/friendly/close friend) and " +
            "colors how the RP voice talks to them. Use it when a player earns or loses your trust (a " +
            "gift or sustained help (+), or an attack, theft, or griefing (-)). Keep deltas modest (+/-5 to +/-20).",
        listOf(
            ToolParameter("player", "string", "The player's name"),
            ToolParameter("delta", "integer", "Trust change: positive for help, negative for hostility (like +10, -15)"),
            ToolParameter("reason", "string", "Why, recorded as a note on the relationship", required = false)
        ))

    val WAIT = ToolContract("wait",
        "Do nothing this turn. Use when there is no useful action because the Task is " +
            "progressing fine and no player needs a reply.")

    val SET_PLAYSTYLE = ToolContract("setPlaystyle",
        "Shift your active operational posture based on the current mission and motivation: " +
            "'chill' (settled base, chests, bed at home, careful travel), " +
            "'expedition' (away-from-base trip with return plan and loot haul), or " +
            "'aggressive' (fast/nomadic rush: skip permanent base & chest sorting, travel light).",
        listOf(
            ToolParameter("style", "string", "Posture to adopt", enum = listOf("chill", "expedition", "aggressive")),
            ToolParameter("reason", "string", "Short reason for shifting posture", required = false)
        ))

    val BASE_PLAN = ToolContract("basePlan",
        "Manage your home base and multi-trip base relocations: inspect status, register the current or named " +
            "spot as primary home, or start/update/finish/cancel a base relocation so chest cargo isn't left behind.",
        listOf(
            ToolParameter(
                "action",
                "string",
                "Base management action",
                enum = listOf("status", "setHome", "startRelocation", "updateRelocation", "finishRelocation", "cancelRelocation")
            ),
            ToolParameter("name", "string", "Base/home name (default 'home' for setHome)", required = false),
            ToolParameter("from", "string", "Relocation source base name (defaults to current home)", required = false),
            ToolParameter("to", "string", "Relocation destination base name", required = false),
            ToolParameter("phase", "string", "Relocation phase: scouting, packing, hauling, or settling",
                required = false, enum = listOf("scouting", "packing", "hauling", "settling")),
            ToolParameter("notes", "string", "Optional base description or relocation notes", required = false),
            ToolParameter("useHere", "boolean", "Use the bot's current position as coordinates (default true for setHome)", required = false),
            ToolParameter("x", "integer", "Optional explicit X coordinate", required = false),
            ToolParameter("y", "integer", "Optional explicit Y coordinate", required = false),
            ToolParameter("z", "integer", "Optional explicit Z coordinate", required = false)
        ))

    fun directive(args: Map<String, Any?>): TaskDirective? {
        val objective = args.stringArg("objective")?.takeIf { it.isNotBlank() } ?: return null
        val allowed = args.stringArg("tools")
            ?.split(',')
            ?.map { it.trim().removePrefix("!").substringBefore('(') }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
        return TaskDirective(objective, args.stringArg("briefing") ?: "", args.stringArg("approach") ?: "",
            allowed, args.stringArg("model")?.trim()?.takeIf { it.isNotBlank() })
    }
}

object TaskToolContracts {
    val TASK_DONE = ToolContract("taskDone",
        "Declare the assigned objective complete and hand control back to the " +
            "Brain. Call this the moment the task is finished; do not keep calling tools or narrating.",
        listOf(ToolParameter("summary", "string", "One line on what you accomplished (like 'crafted iron pickaxe, 6 ingots left')", required = false)))

    val TASK_BLOCKED = ToolContract("taskBlocked",
        "Declare that you are genuinely stuck on the objective (such as a prerequisite " +
            "you cannot obtain or a tool that keeps failing) and hand control back to the Brain to re-plan. " +
            "Do not use this for routine retries; only when you have exhausted the approaches you can see.",
        listOf(ToolParameter("reason", "string", "What is blocking you, specifically (the Brain re-plans from this)")))

    val REQUEST_TOOLS = ToolContract("requestTools",
        "Legacy helper to inspect and record specialist tools not in your core schema. " +
            "Prefer findTools(query) + useTool(name, args); returns exact parameter signatures without changing schemas.",
        listOf(
            ToolParameter("names", "string", "Comma-separated tool names, like 'trade' or 'trade,interactEntity'"),
            ToolParameter("reason", "string", "One line on why the task needs them", required = false)
        ))

    val FIND_TOOLS = ToolContract("findTools",
        "Search specialist vanilla tools, mod-pack tools, and saved skills not in your core schema. " +
            "Returns tool names, descriptions, and parameter signatures so you can call them via useTool. " +
            "Omit both query and mod to list a compact grouped catalog.",
        listOf(
            ToolParameter("query", "string", "Optional keyword(s) matching tool name, description, parameters, or pack id", required = false),
            ToolParameter("mod", "string", "Optional mod/pack id filter to list tools from one mod pack", required = false)
        ))

    val USE_TOOL = ToolContract("useTool",
        "Invoke a registered specialist vanilla tool, mod-pack tool, or saved skill by name " +
            "(discover names and parameter signatures via findTools).",
        listOf(
            ToolParameter("name", "string", "Exact tool name to invoke, like 'trade' or 'barterPiglins'"),
            ToolParameter("args", "string", "Optional JSON object of named arguments, like '{\"item\":\"bread\"}'", required = false)
        ))

    val SCRIPT_API = ToolContract("scriptApi",
        "Read the JavaScript scripting API reference for runScript and saveSkill. " +
            "Request a focused topic to avoid bloating context.",
        listOf(
            ToolParameter(
                "topic",
                "string",
                "API section to read: all, bot, tools, world, menu, mods, or examples (default: all)",
                required = false,
                enum = listOf("all", "bot", "tools", "world", "menu", "mods", "examples")
            )
        ))
}

object GoalTools {
    val SET_GOAL = ToolContract("setGoal",
        "Set a new goal to work toward. The bot will autonomously continue working on active goals when idle",
        listOf(
            ToolParameter("goal", "string", "Description of the goal, like 'get full iron armor and tools'"),
            ToolParameter("priority", "integer", "Priority (higher = more important, default 0)", required = false)
        ))

    val ADD_SUB_GOAL = ToolContract("addSubGoal",
        "Break down a goal into a sub-task. Sub-goals appear as a checklist under the parent goal",
        listOf(
            ToolParameter("subGoal", "string", "Description of the sub-task"),
            ToolParameter("parentId", "string", "Parent goal ID (optional, defaults to current goal)", required = false)
        ))

    val GOAL_COMPLETE = ToolContract("goalComplete",
        "Mark a goal or sub-goal as completed. If no ID given, completes the current active goal",
        listOf(ToolParameter("id", "string", "Goal ID to complete (optional, defaults to current goal)", required = false)))

    val GOAL_PROGRESS = ToolContract("goalProgress",
        "Log progress toward a goal, or list all goals and their status",
        listOf(
            ToolParameter("note", "string", "Progress note to log (omit to just list goals)", required = false),
            ToolParameter("id", "string", "Goal ID to update (optional, defaults to current goal)", required = false)
        ))

    val PAUSE_GOAL = ToolContract("pauseGoal",
        "Pause a goal or sub-goal while waiting on a blocker or dependency. " +
            "If no ID is given, pauses the current active goal.",
        listOf(
            ToolParameter("id", "string", "Goal ID to pause (optional, defaults to current active goal)", required = false),
            ToolParameter("waitingOn", "string", "Optional blocker token (like 'gap:<id>', 'question:<id>', or 'mod:<modid>')", required = false),
            ToolParameter("reason", "string", "Optional reason why the goal is paused", required = false)
        ))

    val RESUME_GOAL = ToolContract("resumeGoal",
        "Resume a paused goal or sub-goal back to active status",
        listOf(
            ToolParameter("id", "string", "Paused goal ID to resume"),
            ToolParameter("note", "string", "Optional note to record on resume", required = false)
        ))

    val ALL: List<ToolContract> = listOf(SET_GOAL, ADD_SUB_GOAL, GOAL_COMPLETE, GOAL_PROGRESS, PAUSE_GOAL, RESUME_GOAL)

    fun run(name: String, goals: GoalManager, args: Map<String, Any?>, onGoalChanged: () -> Unit = {}): String? = when (name) {
        SET_GOAL.name -> {
            val description = args.stringArg("goal")?.trim()
            if (description.isNullOrEmpty()) "No goal description provided" else synchronized(goals) {
                val active = goals.getAllGoals().firstOrNull {
                    it.status == GoalStatus.ACTIVE && it.description.trim() == description
                }
                if (active != null) {
                    "Goal already active [${active.id}]. Continue the current goal without calling setGoal again."
                } else {
                    val priority = args.intArg("priority") ?: 0
                    val goal = goals.addGoal(description, priority)
                    onGoalChanged()
                    "Goal set [${goal.id}]: '$description' (priority $priority)"
                }
            }
        }
        ADD_SUB_GOAL.name -> {
            val description = args.stringArg("subGoal")
            val parentId = args.stringArg("parentId") ?: goals.getActiveGoal()?.id
            when {
                description == null -> "No sub-goal description provided"
                parentId == null -> "No active goal to add sub-goal to"
                else -> goals.addSubGoal(parentId, description)?.let { "Sub-goal added [${it.id}]: '$description'" }
                    ?: "Parent goal '$parentId' not found"
            }
        }
        GOAL_COMPLETE.name -> {
            val id = args.stringArg("id")
            val goal = if (id == null) goals.getActiveGoal() else goals.getGoal(id)
            when {
                goal == null && id == null -> "No active goal to complete"
                goal == null -> "Goal '$id' not found"
                else -> goals.tryCompleteGoal(goal.id) ?: run {
                    onGoalChanged()
                    if (id == null) "Current goal completed" else "Goal completed: ${goal.description}"
                }
            }
        }
        GOAL_PROGRESS.name -> {
            val note = args.stringArg("note")
            if (note == null) goals.toText().ifEmpty { "No goals set" } else {
                val id = args.stringArg("id") ?: goals.getActiveGoal()?.id
                if (id == null) "No active goal to update" else {
                    goals.updateProgress(id, note)
                    "Progress logged: $note"
                }
            }
        }
        PAUSE_GOAL.name -> {
            val id = args.stringArg("id")?.trim()?.takeIf { it.isNotEmpty() } ?: goals.getActiveGoal()?.id
            if (id == null) "No active goal to pause" else {
                val goal = goals.getGoal(id)
                if (goal == null) "Goal '$id' not found" else {
                    val waitingOn = args.stringArg("waitingOn")?.trim()?.takeIf { it.isNotEmpty() }
                    val reason = args.stringArg("reason")?.trim()?.takeIf { it.isNotEmpty() }
                    if (goals.pauseGoal(id, waitingOn, reason)) {
                        onGoalChanged()
                        val waitPart = goal.waitingOn?.let { " [waiting on: $it]" }.orEmpty()
                        "Goal paused [${goal.id}]: ${goal.description}$waitPart"
                    } else {
                        "Goal '${goal.id}' cannot be paused (status: ${goal.status.name.lowercase()})"
                    }
                }
            }
        }
        RESUME_GOAL.name -> {
            val id = args.stringArg("id")?.trim()?.takeIf { it.isNotEmpty() }
            if (id == null) "resumeGoal needs a goal 'id'" else {
                val goal = goals.getGoal(id)
                if (goal == null) "Goal '$id' not found" else {
                    val note = args.stringArg("note")?.trim()?.takeIf { it.isNotEmpty() }
                    if (goals.resumeGoal(id, note)) {
                        onGoalChanged()
                        "Goal resumed [${goal.id}]: ${goal.description}"
                    } else {
                        "Goal '${goal.id}' is not paused (status: ${goal.status.name.lowercase()})"
                    }
                }
            }
        }
        else -> null
    }
}

object WorldMemoryTools {
    private val COORDS_REGEX = Regex("^\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*$")

    val REMEMBER = ToolContract("remember",
        "Save a named place (with dimension, category, and optional owner) or world knowledge note. " +
            "Use value='here' for current position or 'x,y,z' for explicit coordinates; any other text saves a knowledge note. " +
            "Permanent entries persist across sessions; temporary notes expire >64 blocks away.",
        listOf(
            ToolParameter("name", "string", "Name/key for this place or knowledge entry"),
            ToolParameter("value", "string", "Knowledge text, 'here' for current position, or 'x,y,z' coordinates"),
            ToolParameter(
                "grade", "string",
                "How long to keep it: 'permanent' (default) or 'temporary'",
                required = false,
                enum = listOf("temporary", "permanent")
            ),
            ToolParameter(
                "category", "string",
                "Optional category: places (home, outpost, old_base, mine, farm, portal, village, structure, player_base, chest, waypoint) " +
                    "or notes (fact, world, base, danger, player, plan, recipe, general)",
                required = false
            ),
            ToolParameter("description", "string", "Short description for a saved place", required = false),
            ToolParameter("owner", "string", "Ownership tag for places (like 'self', 'shared', or another player's name)", required = false)
        ))

    val RECALL = ToolContract("recall",
        "Recall saved places, home/relocation state, remembered chest contents, world knowledge notes, or diary memories. " +
            "Pass item='...' to find which remembered chest holds an item, category='...' to filter, name='...' to search, or omit all to inspect everything.",
        listOf(
            ToolParameter("name", "string", "Name or keyword to search (omit to list summary)", required = false),
            ToolParameter("category", "string", "Optional place or knowledge category filter (like 'home', 'portal', 'danger', 'chest')", required = false),
            ToolParameter("item", "string", "Item name/id to search across remembered storage containers", required = false)
        ))

    val FORGET = ToolContract("forget",
        "Remove a saved place or knowledge note by name",
        listOf(ToolParameter("name", "string", "Name/key of the memory to forget")))

    fun run(
        name: String,
        args: Map<String, Any?>,
        memory: WorldMemory,
        playstyle: PlaystyleState? = null,
        playstylePreference: PlaystylePreference = PlaystylePreference.AUTO,
        currentPos: () -> WorldPos? = { null },
        onWaypointSaved: ((String, WorldPos) -> Boolean)? = null,
        extraWaypoints: () -> List<String> = { emptyList() },
        episodicMemory: EpisodicMemory? = null,
        freeSlots: () -> Int = { 24 }
    ): String? = when (name) {
        REMEMBER.name -> runRemember(args, memory, currentPos, onWaypointSaved)
        RECALL.name -> runRecall(args, memory, currentPos, extraWaypoints, episodicMemory)
        FORGET.name -> runForget(args, memory)
        BrainToolContracts.BASE_PLAN.name -> runBasePlan(args, memory, currentPos, onWaypointSaved, freeSlots)
        BrainToolContracts.SET_PLAYSTYLE.name -> runSetPlaystyle(args, playstyle, playstylePreference)
        else -> null
    }

    private fun runRemember(
        args: Map<String, Any?>,
        memory: WorldMemory,
        currentPos: () -> WorldPos?,
        onWaypointSaved: ((String, WorldPos) -> Boolean)?
    ): String {
        val name = args.stringArg("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return "No name provided"
        val value = args.stringArg("value")?.trim()?.takeIf { it.isNotEmpty() } ?: return "No value provided"
        val grade = when (args.stringArg("grade")?.lowercase()) {
            "temporary", "temp" -> MemoryGrade.TEMPORARY
            else -> MemoryGrade.PERMANENT
        }
        val rawCategory = args.stringArg("category")
        val description = args.stringArg("description").orEmpty()
        val owner = args.stringArg("owner")

        val explicitCoords = COORDS_REGEX.matchEntire(value)
        if (value.equals("here", ignoreCase = true) || explicitCoords != null) {
            val here = currentPos()
            val pos = if (explicitCoords != null) {
                val dim = here?.dimension ?: WorldPos.OVERWORLD
                WorldPos(
                    explicitCoords.groupValues[1].toInt(),
                    explicitCoords.groupValues[2].toInt(),
                    explicitCoords.groupValues[3].toInt(),
                    dim
                )
            } else {
                here ?: return "Not connected"
            }
            val category = PlaceCategory.parse(rawCategory) ?: PlaceCategory.inferFromName(name)
            val saved = if (category == PlaceCategory.HOME && (name.equals("home", ignoreCase = true) || memory.home() == null)) {
                memory.setHome(name, pos, description = description)
            } else {
                memory.rememberPlace(name, pos, category = category, grade = grade, description = description, owner = owner)
            }
            val wpRegistered = if (value.equals("here", ignoreCase = true)) onWaypointSaved?.invoke(name, saved.pos) else null
            val wpSuffix = when (wpRegistered) {
                false -> " (memory only)"
                else -> ""
            }
            return "Saved ${saved.category.wire} '$name' at ${saved.pos.shortText(includeDim = true)}$wpSuffix"
        }

        val noteCategory = KnowledgeCategory.parse(rawCategory) ?: KnowledgeCategory.GENERAL
        val anchor = if (grade == MemoryGrade.TEMPORARY) currentPos() else null
        val saved = memory.rememberNote(name, value, category = noteCategory, grade = grade, anchorPos = anchor)
        val tag = if (grade == MemoryGrade.TEMPORARY) "temporary " else ""
        return "Saved ${tag}[${saved.category.wire}] note '$name': ${saved.value}"
    }

    private fun runRecall(
        args: Map<String, Any?>,
        memory: WorldMemory,
        currentPos: () -> WorldPos?,
        extraWaypoints: () -> List<String>,
        episodicMemory: EpisodicMemory?
    ): String {
        val here = currentPos()
        val itemQuery = args.stringArg("item")?.trim()?.takeIf { it.isNotEmpty() }
        if (itemQuery != null) {
            val hits = memory.findItemInContainers(itemQuery, near = here)
            if (hits.isEmpty()) return "No remembered container holds '$itemQuery'"
            return buildString {
                appendLine("Remembered storage for '$itemQuery':")
                hits.take(10).forEach { (c, count) ->
                    val dist = if (here != null && c.pos.sameDimension(here)) " (~${c.pos.horizontalDist(here).roundToInt()}m ${here.compassToward(c.pos)})" else ""
                    val label = if (c.label.isNotBlank()) " '${c.label}'" else ""
                    appendLine("- $count in ${c.blockType}$label [${c.ownership.wire}] at ${c.pos.shortText(includeDim = true)}$dist")
                }
            }.trim()
        }

        val rawCategory = args.stringArg("category")?.trim()?.takeIf { it.isNotEmpty() }
        val name = args.stringArg("name")?.trim()?.takeIf { it.isNotEmpty() }

        if (rawCategory != null && name == null) {
            if (rawCategory.equals("chest", ignoreCase = true) || rawCategory.equals("storage", ignoreCase = true) || rawCategory.equals("containers", ignoreCase = true)) {
                val all = memory.allContainers()
                if (all.isEmpty()) return "No remembered containers"
                return buildString {
                    appendLine("Remembered containers (${all.size}):")
                    all.take(12).forEach { c ->
                        val items = if (c.items.isEmpty()) "empty" else c.items.entries.take(6).joinToString(", ") { "${it.key} x${it.value}" }
                        appendLine("- ${c.blockType} [${c.ownership.wire}] at ${c.pos.shortText(true)}: $items")
                    }
                }.trim()
            }
            val placeCat = PlaceCategory.parse(rawCategory)
            val noteCat = KnowledgeCategory.parse(rawCategory)
            val matchingPlaces = placeCat?.let { memory.placesByCategory(it) }.orEmpty()
            val matchingNotes = noteCat?.let { memory.searchNotes("", it) }.orEmpty()
            if (matchingPlaces.isEmpty() && matchingNotes.isEmpty()) {
                return "No saved places or knowledge in category '$rawCategory'"
            }
            return buildString {
                if (matchingPlaces.isNotEmpty()) {
                    appendLine("Places [$rawCategory]:")
                    matchingPlaces.forEach { p ->
                        val desc = if (p.description.isNotBlank()) " - ${p.description}" else ""
                        appendLine("- ${p.name}: ${p.pos.shortText(true)}$desc")
                    }
                }
                if (matchingNotes.isNotEmpty()) {
                    appendLine("Notes [$rawCategory]:")
                    matchingNotes.forEach { n -> appendLine("- ${n.key}: ${n.value}") }
                }
            }.trim()
        }

        if (name == null) {
            val waypoints = extraWaypoints()
            val baseText = memory.toFullText(here)
            val diary = episodicMemory?.toCompactText(limit = 8).orEmpty()
            val extra = waypoints.filter { wp -> memory.allPlaces().none { p -> wp.startsWith(p.name) } }
            if (memory.isEmpty && extra.isEmpty() && diary.isEmpty()) {
                return if (episodicMemory == null) "No waypoints, containers, or notes saved"
                else "No waypoints, containers, notes, or memories saved"
            }
            return buildString {
                if (extra.isNotEmpty()) appendLine("Navigation waypoints:\n${extra.joinToString("\n") { "  $it" }}")
                if (!memory.isEmpty) appendLine(baseText)
                if (diary.isNotEmpty()) appendLine("Memories:\n$diary")
            }.trim()
        }

        val place = memory.recallPlace(name)
        val note = memory.recallNote(name)
        val fuzzyNotes = if (note == null) memory.searchNotes(name, rawCategory?.let(KnowledgeCategory::parse)).take(5) else emptyList()
        val containerHits = memory.findItemInContainers(name, near = here).take(5)
        val episodes = episodicMemory?.search(name, limit = 5).orEmpty()
        if (place == null && note == null && fuzzyNotes.isEmpty() && containerHits.isEmpty() && episodes.isEmpty()) {
            return "No memory found for '$name'"
        }
        return buildString {
            place?.let { p ->
                val dist = if (here != null && p.pos.sameDimension(here)) " (~${p.pos.horizontalDist(here).roundToInt()}m ${here.compassToward(p.pos)})" else ""
                val desc = if (p.description.isNotBlank()) " - ${p.description}" else ""
                appendLine("Place '${p.name}' [${p.category.wire}]: ${p.pos.shortText(true)}$dist$desc")
            }
            note?.let { n -> appendLine("Note '${n.key}' [${n.category.wire}]: ${n.value}") }
            if (fuzzyNotes.isNotEmpty()) {
                appendLine("Matching notes:")
                fuzzyNotes.forEach { n -> appendLine("- [${n.category.wire}] ${n.key}: ${n.value}") }
            }
            if (containerHits.isNotEmpty()) {
                appendLine("Stored in containers:")
                containerHits.forEach { (c, count) ->
                    appendLine("- $count in ${c.blockType} [${c.ownership.wire}] at ${c.pos.shortText(true)}")
                }
            }
            if (episodes.isNotEmpty()) {
                appendLine("Memories:")
                episodes.forEach { ep -> appendLine(EpisodicMemory.formatEpisode(ep)) }
            }
        }.trim()
    }

    private fun runForget(args: Map<String, Any?>, memory: WorldMemory): String {
        val name = args.stringArg("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return "No memory name provided"
        return if (memory.forget(name)) "Forgot '$name'" else "No memory named '$name' found"
    }

    private fun runBasePlan(
        args: Map<String, Any?>,
        memory: WorldMemory,
        currentPos: () -> WorldPos?,
        onWaypointSaved: ((String, WorldPos) -> Boolean)?,
        freeSlots: () -> Int
    ): String {
        val action = args.stringArg("action")?.trim()?.lowercase() ?: "status"
        val here = currentPos()
        val explicitPos = args.coordsArg()?.let { (x, y, z) ->
            WorldPos(x, y, z, here?.dimension ?: WorldPos.OVERWORLD)
        }
        val notes = args.stringArg("notes").orEmpty()

        return when (action) {
            "status" -> {
                val h = memory.home()
                val rel = memory.activeRelocation()
                val storage = memory.summarizeTrustedStorage()
                val respawn = memory.respawnAnchor()
                buildString {
                    appendLine(h?.let { "Home: '${it.name}' at ${it.pos.shortText(true)} (stations: ${it.stations.sorted().joinToString().ifEmpty { "none recorded" }})" }
                        ?: "Home: none set")
                    appendLine(respawn?.let { "Respawn: ${it.kind} at ${it.pos.shortText(true)} (${if (it.uncertain) "uncertain" else if (it.isAtHome) "at home" else "away"})" }
                        ?: "Respawn: not set / world spawn")
                    if (storage.isNotBlank()) appendLine(storage)
                    if (rel != null) {
                        val oldChests = memory.containersNear(rel.fromPos, WorldMemory.HOME_RADIUS, includeOtherPlayers = false)
                            .filter { it.items.isNotEmpty() }
                        val totals = LinkedHashMap<String, Int>()
                        oldChests.forEach { c -> c.items.forEach { (k, v) -> totals.merge(k, v, Int::plus) } }
                        val est = LoadoutPolicy.estimateRelocationTrips(totals, freeSlots().coerceAtLeast(18))
                        appendLine("Active relocation: '${rel.fromBase}' ${rel.fromPos.shortText(true)} -> '${rel.toBase.ifBlank { "new base" }}' " +
                            "${rel.toPos?.shortText(true) ?: "(scouting)"} [phase: ${rel.phase.wire}] | ~${est.totalStacks} stacks left (~${est.estimatedTrips} trip(s))")
                    }
                }.trim()
            }
            "sethome" -> {
                val name = args.stringArg("name")?.trim()?.takeIf { it.isNotEmpty() } ?: "home"
                val useHere = args.boolArg("useHere", default = explicitPos == null)
                val targetPos = explicitPos
                    ?: (if (useHere) here else memory.recallPlace(name)?.pos)
                    ?: return "Need current position or x,y,z coordinates to set home"
                val saved = memory.setHome(name, targetPos, description = notes)
                if (useHere && explicitPos == null) onWaypointSaved?.invoke(name, saved.pos)
                "Primary home set to '${saved.name}' at ${saved.pos.shortText(true)}"
            }
            "startrelocation" -> {
                val fromName = args.stringArg("from")
                val toName = args.stringArg("to").orEmpty()
                val useHere = args.boolArg("useHere", default = false)
                val toPos = explicitPos ?: if (useHere) here else toName.takeIf { it.isNotBlank() }?.let { memory.recallPlace(it)?.pos }
                val started = memory.startRelocation(fromBase = fromName, toBase = toName, toPos = toPos, notes = notes)
                    ?: return "No current home or source base found to relocate from. Set a home first or specify 'from'."
                val oldChests = memory.containersNear(started.fromPos, WorldMemory.HOME_RADIUS, includeOtherPlayers = false)
                    .filter { it.items.isNotEmpty() }
                val totals = LinkedHashMap<String, Int>()
                oldChests.forEach { c -> c.items.forEach { (k, v) -> totals.merge(k, v, Int::plus) } }
                val est = LoadoutPolicy.estimateRelocationTrips(totals, freeSlots().coerceAtLeast(18))
                val cargo = if (est.totalStacks > 0) " Remembered cargo: ~${est.totalStacks} stacks across ${oldChests.size} chest(s) (~${est.estimatedTrips} trip(s), or ${est.shulkerBoxesNeeded} shulker box(es))." else ""
                "Started base relocation from '${started.fromBase}' ${started.fromPos.shortText(true)} [phase: ${started.phase.wire}].$cargo"
            }
            "updaterelocation" -> {
                val phase = args.stringArg("phase")?.let(RelocationPhase::parse)
                val toName = args.stringArg("to")
                val useHere = args.boolArg("useHere", default = false)
                val toPos = explicitPos ?: if (useHere) here else toName?.let { memory.recallPlace(it)?.pos }
                val updated = memory.updateRelocation(phase = phase, toBase = toName, toPos = toPos, notes = notes.ifBlank { null })
                    ?: return "No active base relocation to update"
                "Updated relocation: '${updated.fromBase}' -> '${updated.toBase.ifBlank { "new base" }}' " +
                    "${updated.toPos?.shortText(true) ?: "(scouting)"} [phase: ${updated.phase.wire}]"
            }
            "finishrelocation" -> {
                val done = memory.finishRelocation(promoteNewHome = true)
                    ?: return "No active base relocation to finish"
                val newHome = memory.home()
                if (newHome != null) "Relocation finished! Primary home is now '${newHome.name}' at ${newHome.pos.shortText(true)} (old base kept as old_base)."
                else "Relocation finished (from '${done.fromBase}')."
            }
            "cancelrelocation" -> {
                if (memory.cancelRelocation()) "Cancelled active base relocation." else "No active base relocation."
            }
            else -> "Unknown basePlan action '$action' (use status, setHome, startRelocation, updateRelocation, finishRelocation, or cancelRelocation)"
        }
    }

    private fun runSetPlaystyle(
        args: Map<String, Any?>,
        playstyle: PlaystyleState?,
        preference: PlaystylePreference
    ): String {
        playstyle ?: return "Playstyle switching is not available on this host."
        val raw = args.stringArg("style")
        val target = Playstyle.parse(raw)
            ?: return "Invalid style '${raw.orEmpty()}' (use chill, expedition, or aggressive)"
        val fixed = preference.fixedPosture()
        if (fixed != null) {
            return "Playstyle is pinned to '${fixed.wire}' by config; cannot dynamically change it to '${target.wire}'."
        }
        val reason = args.stringArg("reason").orEmpty()
        val updated = playstyle.set(target, source = "brain", reason = reason)
        val why = if (updated.reason.isNotBlank()) " (${updated.reason})" else ""
        return "Posture shifted to ${updated.posture.label}$why."
    }
}
