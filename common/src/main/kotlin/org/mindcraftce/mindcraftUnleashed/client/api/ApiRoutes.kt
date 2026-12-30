package org.mindcraftce.mindcraftUnleashed.client.api

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.config.ConfigValidation
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.config.SettingsUpdate
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.InboxItem
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.LayerExport
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.PackDevBudget
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchQuestion
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchQuestions
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchState
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchStatus
import org.mindcraftce.mindcraftUnleashed.client.llm.EndpointProbe
import org.mindcraftce.mindcraftUnleashed.client.agent.OperatorSession
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.platform.BuildInfo
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.scripting.LayerChange
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackDiscovery
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.CaptureViewTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ModSourceTool
import org.mindcraftce.mindcraftUnleashed.client.training.Consent
import org.mindcraftce.mindcraftUnleashed.client.training.ShareOptions
import org.mindcraftce.mindcraftUnleashed.client.voice.VoiceProbe
import org.mindcraftce.mindcraftUnleashed.core.WireJson
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionAction
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionResult
import org.mindcraftce.mindcraftUnleashed.core.api.PlanningService
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.bool
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.LlmBudget
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.double
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAuth
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAuthException
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.long
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.roundTo
import org.mindcraftce.mindcraftUnleashed.core.str
import org.mindcraftce.mindcraftUnleashed.core.tools.toPrimitiveArg
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceTransports
import org.slf4j.LoggerFactory
import java.net.URLDecoder
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant

object ApiRoutes {
    private val logger = LoggerFactory.getLogger("MindcraftAPI")

    private class BadRequest(message: String) : Exception(message)

    private val PACKDEV_STATUS_ORDER = listOf(Gap.WORKING, Gap.OPEN, Gap.PARKED, Gap.FIXED, Gap.WONTFIX)

    private fun HttpServer.route(path: String, authKey: String, vararg methods: String, handler: (HttpExchange) -> Unit) {
        createContext(path) { ex ->
            if (!checkAuth(ex, authKey)) return@createContext
            if (methods.isNotEmpty() && ex.requestMethod !in methods) return@createContext sendError(ex, 405, "Method not allowed")
            try {
                handler(ex)
            } catch (e: BadRequest) {
                sendError(ex, 400, e.message ?: "Bad request")
            } catch (e: SerializationException) {
                sendError(ex, 400, "Invalid JSON body")
            } catch (e: Exception) {
                logger.warn("API {} failed", path, e)
                runCatching { sendError(ex, 500, e.message ?: "Internal error") }
            }
        }
    }

    private fun HttpExchange.jsonBody(): JsonObject =
        WireJson.parseToJsonElement(requestBody.bufferedReader().readText()) as? JsonObject ?: throw BadRequest("Expected a JSON object")

    private fun JsonObject.required(key: String): String = str(key) ?: throw BadRequest("Missing '$key' field")

    private fun HttpExchange.query(name: String): String? = requestURI.rawQuery?.split("&")
        ?.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }

    private fun goalsJson(agent: Agent, goals: List<Goal>) = buildJsonArray {
        for (goal in goals) addJsonObject {
            put("id", goal.id)
            put("description", goal.description)
            put("priority", goal.priority)
            put("status", goal.status.name)
            if (goal.status == GoalStatus.ACTIVE) agent.inventoryProgress(goal.id)?.let { put("inventoryProgress", it) }
            goal.waitingOn?.let { put("waitingOn", it) }
            putJsonArray("subGoals") {
                for (sub in agent.goalManager.summarySteps(goal)) addJsonObject {
                    put("id", sub.id)
                    put("description", sub.description)
                    put("status", sub.status.name)
                    sub.waitingOn?.let { put("waitingOn", it) }
                }
            }
            goal.progressLog.lastOrNull()?.let { put("lastProgress", it) }
            if (goal.status == GoalStatus.ACTIVE) putJsonArray("recentProgress") {
                goal.progressLog.takeLast(4).forEach { add(it) }
            }
        }
    }

    fun register(server: HttpServer, agent: Agent, authKey: String) = with(server) {
        val config = agent.config

        route("/api/status", authKey, "GET") { ex ->
            val player = agent.client.player
            sendJson(ex, 200, buildJsonObject {
                put("name", agent.profile.name)
                put("version", BuildInfo.version)
                put("commit", BuildInfo.commit)
                put("connected", player != null)
                runBlocking {
                    onMainThread {
                        val client = agent.client
                        put("dimension", client.level?.dimension()?.identifier()?.toString() ?: "unknown")
                        agent.operator.scope?.let { scope ->
                            put("operatorScope", scope)
                            put("journeyMap", JourneyMapTiles.source(client) != null)
                            put("multiplayer", client.currentServer != null && !client.hasSingleplayerServer())
                            BlueMap.mapId(client)?.let { id ->
                                putJsonObject("blueMap") {
                                    put("id", id)
                                    put("player", client.player?.uuid?.toString())
                                }
                            }
                        }
                    }
                }
                put("planning", agent.brain.isThinking)
                put("paused", BrainEventBus.isPaused.get())
                BrainEventBus.pendingIntervention?.let { request ->
                    putJsonObject("intervention") {
                        put("id", request.id)
                        put("tool", request.tool)
                        put("args", request.args)
                    }
                }
                put("health", player?.health ?: 0f)
                put("max_health", player?.maxHealth ?: 20f)
                put("food", player?.foodData?.foodLevel ?: 0)
                player?.position()?.let { pos ->
                    putJsonObject("position") {
                        put("x", pos.x)
                        put("y", pos.y)
                        put("z", pos.z)
                    }
                }
                put("action", agent.actionManager.currentAction ?: "idle")
                val openGoals = agent.goalManager.getAllGoals().filter {
                    it.status == GoalStatus.ACTIVE || it.status == GoalStatus.PAUSED
                }
                put("goal", openGoals.firstOrNull { it.status == GoalStatus.ACTIVE }?.description ?: "")
                put("openGoals", goalsJson(agent, openGoals))
                agent.goalManager.failedDelivery()?.let { put("failedDelivery", it.description) }
                put("objective", agent.currentDirective?.objective ?: "")
                put("taskModel", agent.taskModelLabelFor(agent.currentDirective))
                put("brain_enabled", config.behavior.brainEnabled)
                put("biome", agent.worldReader.getBiome())
                put("time", agent.worldReader.getTimeOfDayName())
                put("weather", agent.worldReader.getWeather())
                put("baritone_available", agent.navigation.isAvailable)
                put("is_pathing", agent.navigation.isPathing)
                put("is_processing", agent.isProcessing || agent.actionManager.isBusy)
                put("proactiveness", config.behavior.proactiveness.wire)
                put("playstyle", agent.activePlaystyle().wire)
                put("playstyle_preference", config.behavior.playstyle.wire)
                agent.memoryBank.world.home()?.let { h ->
                    put("home", "${h.name} ${h.pos.shortText(true)}")
                }
            })
        }

        route("/api/world/tile", authKey, "GET") { ex ->
            val scope = ex.requestHeaders.getFirst("X-Operator-Scope") ?: throw BadRequest("Missing world scope")
            val dimension = ex.query("dimension") ?: throw BadRequest("Missing dimension")
            fun region(key: String) = ex.query(key)?.toIntOrNull()?.takeIf { it in -58594..58593 }
                ?: throw BadRequest("Invalid region coordinate")
            val x = region("x")
            val z = region("z")
            fun matches() = scope == agent.operator.scope && dimension == agent.client.level?.dimension()?.identifier()?.toString()
            val source = runBlocking { onMainThread { if (matches()) JourneyMapTiles.source(agent.client) else null } }
            val tile = source?.let { JourneyMapTiles.tile(it, x, z) }
            ex.responseHeaders.set("Cache-Control", "no-store")
            if (tile == null || !matches()) return@route sendError(ex, 404, "Surface tile unavailable")
            ex.responseHeaders.set("Content-Type", "image/png")
            ex.sendResponseHeaders(200, tile.size.toLong())
            ex.responseBody.use { it.write(tile) }
        }

        route("/api/inventory", authKey, "GET") { ex -> sendText(ex, 200, agent.botState.getInventoryText()) }

        route("/api/inventory.json", authKey, "GET") { ex ->
            sendJson(ex, 200, buildJsonArray {
                for (it in agent.botState.getInventoryItems()) addJsonObject {
                    put("slot", it.slot)
                    put("id", it.id)
                    put("name", it.name)
                    put("count", it.count)
                    it.durability?.let { d -> put("durability", d) }
                    it.maxDurability?.let { d -> put("maxDurability", d) }
                }
            })
        }

        route("/api/icon", authKey, "GET") { ex ->
            val itemId = ex.query("item")?.takeIf { it.isNotBlank() } ?: throw BadRequest("Missing 'item'")
            ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
            val png = ItemIcons.pngFor(agent.client, itemId) ?: return@route ex.sendResponseHeaders(404, -1).also { ex.responseBody.close() }
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.responseHeaders.add("Cache-Control", "public, max-age=86400")
            ex.sendResponseHeaders(200, png.size.toLong())
            ex.responseBody.use { it.write(png) }
        }

        route("/api/history", authKey, "GET") { ex ->
            sendJson(ex, 200, buildJsonArray {
                for (msg in agent.history.getMessages()) addJsonObject {
                    put("role", msg.role)
                    put("content", msg.content ?: "")
                    msg.name?.let { put("name", it) }
                }
            })
        }

        val planner = agent.planner
        route("/api/plan", authKey, "POST") { ex ->
            val type = ex.requestHeaders.getFirst("Content-Type")?.substringBefore(';')?.trim()
            if (!type.equals("application/json", ignoreCase = true)) {
                return@route sendError(ex, 415, "Planning requires a JSON request.")
            }
            val body = ex.requestBody.readNBytes(PlanningService.MAX_BYTES + 1)
            val requestId = ex.requestHeaders.getFirst("X-Plan-Request")
            val scope = ex.requestHeaders.getFirst("X-Operator-Scope")
            val snapshot = if (scope == null) null else {
                runBlocking { onMainThread { if (agent.operator.scope == scope) agent.operator.snapshot() else null } }
                    ?: return@route sendError(ex, 409, "World changed. Review your draft before sending.")
            }
            val result = runBlocking { planner.plan(agent.llmConfig, body, requestId, snapshot) }
            sendJson(ex, result.status, result.body)
        }

        route("/api/plan/cancel", authKey, "POST") { ex ->
            val requestId = ex.requestHeaders.getFirst("X-Plan-Request") ?: throw BadRequest("Missing request ID")
            sendJson(ex, 200, buildJsonObject { put("cancelled", planner.cancel(requestId)) })
        }

        route("/api/operator", authKey, "POST") { ex ->
            val scope = ex.requestHeaders.getFirst("X-Operator-Scope") ?: throw BadRequest("Missing world scope")
            val message = ex.jsonBody().required("message").trim()
            if (message.isEmpty() || message.length > OperatorSession.MAX_GOAL_LENGTH)
                throw BadRequest("Enter a goal of 1 to ${OperatorSession.MAX_GOAL_LENGTH} characters.")
            val error = runBlocking {
                onMainThread {
                    val error = agent.operator.goalError(scope)
                    if (error == null) agent.operator.runGoal(message)
                    error
                }
            }
            if (error != null) return@route sendError(ex, 409, error)
            sendJson(ex, 202, buildJsonObject { put("status", "accepted"); put("goal", message) })
        }

        route("/api/worker/refresh", authKey, "POST") { ex ->
            val scope = ex.requestHeaders.getFirst("X-Operator-Scope") ?: throw BadRequest("Missing world scope")
            val scheduled = runBlocking {
                onMainThread { scope == agent.operator.scope && agent.taskLoop.requestContextRefresh() }
            }
            if (!scheduled) return@route sendError(ex, 409, "No active worker in this world.")
            sendJson(ex, 202, """{"status":"scheduled"}""")
        }

        route("/api/chat", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            agent.onChatMessage(body.str("sender") ?: "api", body.required("message"))
            sendJson(ex, 200, """{"status":"sent"}""")
        }

        route("/api/goal", authKey, "POST") { ex ->
            val goal = ex.jsonBody().required("goal")
            runBlocking { onMainThread {
                if (agent.disconnected) throw BadRequest("Disconnected")
                if (config.behavior.brainEnabled) agent.operator.runGoal(goal)
                else {
                    agent.maybeInferPlaystyle(goal)
                    agent.selfPrompter.start(goal)
                }
            } }
            sendJson(ex, 200, """{"status":"goal set"}""")
        }

        route("/api/brain/directive", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            val tools = body.str("tools")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() }?.toSet()?.ifEmpty { null }
            val directive = TaskDirective(
                objective = body.required("objective"),
                briefing = body.str("briefing") ?: "",
                directive = body.str("approach") ?: "",
                allowedTools = tools,
                modelId = body.str("model")?.trim()?.ifBlank { null }
            )
            runBlocking { onMainThread {
                if (agent.disconnected) throw BadRequest("Disconnected")
                agent.brain.preempt()
                agent.planner.cancelBrief()
                agent.submitDirective(directive)
            } }
            BrainEventBus.emit("dashboard_directive", mapOf("objective" to body.required("objective")))
            sendJson(ex, 200, """{"status":"directive submitted"}""")
        }

        route("/api/goals", authKey, "GET") { ex ->
            sendJson(ex, 200, goalsJson(agent, agent.goalManager.getAllGoals()))
        }

        route("/api/stop", authKey) { ex ->
            runBlocking { onMainThread { agent.operator.stop() } }
            sendJson(ex, 200, """{"status":"stopped"}""")
        }

        route("/api/reset", authKey, "POST") { ex ->
            val (eventId, settled) = runBlocking { agent.reset() }
            sendJson(ex, 200, buildJsonObject {
                put("status", "reset")
                put("event_id", eventId)
                put("settled", settled)
            })
        }

        route("/api/scripts", authKey, "GET") { ex ->
            sendJson(ex, 200, buildJsonObject {
                put("scripting", agent.scriptEngine.available)
                put("root", agent.packs.root.toString())
                put("summary", agent.packs.summary())
                putJsonArray("packs") {
                    agent.packs.status().forEach { s -> addJsonObject {
                        put("id", s.id)
                        put("scripts", s.scripts)
                        put("eventHandlers", s.eventHandlers)
                        put("knowledge", s.knowledge)
                        putJsonArray("machines") { s.machines.forEach { add(it) } }
                        putJsonArray("tools") { s.tools.forEach { add(it) } }
                        putJsonArray("actions") { s.actions.forEach { add(it) } }
                        putJsonArray("providers") { s.providers.forEach { add(it) } }
                        putJsonArray("recipeTypes") { s.recipeTypes.forEach { add(it) } }
                        putJsonArray("errors") { s.errors.forEach { add(it) } }
                        putJsonArray("javaAccessRequested") { s.javaAccessRequested.forEach { add(it) } }
                        putJsonArray("javaAccessGranted") { s.javaAccessGranted.forEach { add(it) } }
                        putJsonArray("voiceRequested") { s.voiceRequested.forEach { add(it) } }
                        putJsonArray("voiceGranted") { s.voiceGranted.forEach { add(it) } }
                        put("defaultTools", s.defaultTools)
                        put("layer", if (s.auto) "auto" else "human")
                    } }
                }
                putJsonArray("disabled") { agent.packs.disabledPacks().forEach { add(it) } }
            })
        }
        // dashboard-only approval for javaAccess and voice, never exposed to bot tools
        route("/api/scripts/trust", authKey, "POST") { ex ->
            val pack = ex.query("pack") ?: return@route sendJson(ex, 400, buildJsonObject { put("error", "pack=<id> required") })
            val status = if (ex.query("layer") == "auto") agent.packs.approveAuto(pack, ex.query("prefix")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() })
                else agent.packs.approve(pack)
            sendJson(ex, 200, buildJsonObject {
                put("status", status)
                put("summary", agent.packs.summary())
            })
        }
        route("/api/scripts/reload", authKey, "POST") { ex ->
            val summary = agent.packs.reload()
            sendJson(ex, 200, buildJsonObject {
                put("status", "reloaded")
                put("summary", summary)
            })
        }
        route("/api/modsource", authKey, "GET") { ex ->
            val args = listOf("action", "mod", "query", "name", "member", "offset", "from").mapNotNull { k -> ex.query(k)?.let { k to it } }.toMap()
            sendText(ex, 200, ModSourceTool.run(args))
        }
        route("/api/packdev", authKey, "GET") { ex ->
            val cfg = config.packDev
            val today = PackDevBudget.today()
            val gaps = Gaps.all().sortedWith(compareBy<Gap>({ PACKDEV_STATUS_ORDER.indexOf(it.status) }, { -Gaps.score(it, System.currentTimeMillis()) }))
            sendJson(ex, 200, buildJsonObject {
                put("host", cfg.host)
                put("status", agent.packDev.status)
                agent.packDev.currentGap?.let { put("currentGap", it) }
                putJsonObject("budget") {
                    put("todayUsd", today.usd)
                    put("dailyUsd", cfg.dailyUsd)
                    put("units", today.units)
                    put("minutes", today.ms / 60_000)
                }
                put("gaps", WireJson.encodeToJsonElement(ListSerializer(Gap.serializer()), gaps.take(100)))
                put("inbox", WireJson.encodeToJsonElement(ListSerializer(InboxItem.serializer()), Inbox.open().sortedByDescending { it.blocking }))
                putJsonArray("layers") {
                    PackDiscovery.discover(PackLayers.root(), auto = true) { true }.enabled.forEach { p -> addJsonObject {
                        put("mod", p.id)
                        put("version", PackLayers.version(p.id))
                        PackLayers.modVersion(p.id)?.let { put("madeFor", it) }
                        putJsonArray("files") { PackLayers.contentFiles(p.dir).keys.sorted().forEach { add(it) } }
                        put("changes", WireJson.encodeToJsonElement(ListSerializer(LayerChange.serializer()), PackLayers.changelog(p.id).takeLast(10).reversed()))
                    } }
                }
            })
        }
        route("/api/packdev/inbox", authKey, "POST") { ex ->
            val id = ex.query("id") ?: throw BadRequest("id required")
            val item = Inbox.open().firstOrNull { it.id == id } ?: return@route sendJson(ex, 404, buildJsonObject { put("error", "no open inbox item $id") })
            val result = when (ex.query("action")) {
                "approve" -> if (item.kind == "prefix") agent.packs.approveAuto(item.mod, item.data["prefixes"]?.split(',')?.filter { it.isNotBlank() })
                    else throw BadRequest("only a prefix request can be approved")
                "retry" -> {
                    item.gap?.let { g -> Gaps.update(g) { it.copy(status = Gap.OPEN, notes = it.notes + "retry asked by the user") } }
                    Inbox.close(id)
                    "gap reopened"
                }
                "dismiss" -> {
                    Inbox.close(id, "dismissed")
                    "dismissed"
                }
                else -> throw BadRequest("action is approve, retry or dismiss")
            }
            sendJson(ex, 200, buildJsonObject { put("status", result) })
        }
        route("/api/packdev/gap", authKey, "POST") { ex ->
            val id = ex.query("id") ?: throw BadRequest("id required")
            val status = ex.query("status")?.takeIf { it == Gap.OPEN || it == Gap.WONTFIX } ?: throw BadRequest("status is open or wontfix")
            val g = Gaps.update(id) { it.copy(status = status, claimedBy = null, notes = it.notes + "set to $status by the user") }
                ?: return@route sendJson(ex, 404, buildJsonObject { put("error", "no gap $id") })
            sendJson(ex, 200, buildJsonObject { put("status", g.status) })
        }
        route("/api/packdev/rollback", authKey, "POST") { ex ->
            val mod = ex.query("mod") ?: throw BadRequest("mod required")
            val file = ex.query("file") ?: throw BadRequest("file required")
            val v = PackLayers.rollbackFile(mod, file, "rolled back by the user", by = "user")
            if (v != null) agent.packs.reload()
            sendJson(ex, 200, buildJsonObject { put("status", if (v == null) "nothing to roll back" else "rolled back to v$v") })
        }
        route("/api/knowledge", authKey, "GET") { ex ->
            val q = ex.query("q") ?: throw BadRequest("q required")
            sendText(ex, 200, agent.knowledge.answer(q, ex.query("mod")))
        }
        route("/api/knowledge/status", authKey, "GET") { ex ->
            val versions = runCatching { Platform.INSTANCE.loadedMods().associate { it.id to it.version } }.getOrDefault(emptyMap())
            sendJson(ex, 200, buildJsonObject {
                put("enabled", config.knowledge.enabled)
                agent.knowledge.researching?.let { put("researching", it) }
                val researcher = ResearchStatus.read()
                put("researchBot", WireJson.encodeToJsonElement(ResearchState.serializer(), researcher))
                put("researchBotActive", ResearchStatus.active() != null)
                put("questions", WireJson.encodeToJsonElement(ListSerializer(ResearchQuestion.serializer()),
                    ResearchQuestions.all().questions.takeLast(20).reversed()))
                putJsonArray("mods") {
                    runCatching { QuickResearch.contentMods() }.getOrDefault(emptyList()).forEach { m -> addJsonObject {
                        val v = versions[m] ?: ""
                        val b = SkillStore.bundle(m, v)
                        put("mod", m)
                        put("version", v)
                        put("cards", b?.cards ?: 0)
                        put("researched", b?.researched ?: 0)
                        b?.updated?.let { put("updated", it) }
                    } }
                }
            })
        }
        route("/api/knowledge/research", authKey, "POST") { ex ->
            val mod = ex.query("mod") ?: throw BadRequest("mod required")
            val n = runBlocking { QuickResearch.run(mod) }
            sendJson(ex, 200, buildJsonObject { put("status", "$n card(s) for $mod") })
        }
        route("/api/packdev/export", authKey, "POST") { ex ->
            val mod = ex.query("mod") ?: throw BadRequest("mod required")
            if (PackLayers.version(mod) == 0) return@route sendJson(ex, 404, buildJsonObject { put("error", "no bot layer for $mod") })
            val madeFor = PackLayers.modVersion(mod)
            val flags = LayerExport.scrub(mod, madeFor)
            val confirmed = ex.query("confirm") == "true"
            sendJson(ex, 200, buildJsonObject {
                putJsonArray("flags") {
                    flags.forEach { f ->
                        addJsonObject {
                            put("file", f.file)
                            put("line", f.line)
                            put("why", f.why)
                            put("text", f.text)
                        }
                    }
                }
                if (confirmed) put("path", LayerExport.write(mod, madeFor).toString())
                else put("status", if (flags.isEmpty()) "clean; export with confirm=true" else "${flags.size} line(s) flagged; review, then export with confirm=true")
            })
        }
        route("/api/packdev/diff", authKey, "GET") { ex ->
            val mod = ex.query("mod") ?: throw BadRequest("mod required")
            val version = ex.query("version")?.toIntOrNull() ?: throw BadRequest("version required")
            // history entry N-1 has the diff that made version N
            sendText(ex, 200, PackLayers.historyDiff(mod, version - 1) ?: "no diff stored for $mod v$version")
        }

        route("/api/brain/history", authKey, "GET") { ex ->
            val events = BrainEventBus.getRecentEvents(maxOf(agent.firstEventBoundary, ex.query("since")?.toLongOrNull() ?: 0))
            sendJson(ex, 200, buildJsonArray { events.forEach { add(WireJson.encodeToJsonElement(BrainEvent.serializer(), it)) } })
        }

        route("/api/brain/pause", authKey, "POST") { ex ->
            BrainEventBus.isPaused.set(true)
            sendJson(ex, 200, """{"paused":true}""")
        }
        route("/api/brain/unpause", authKey, "POST") { ex ->
            if (!BrainEventBus.unpause(ex.query("id"))) {
                return@route sendError(ex, 409, "The pending action changed. Review it before resuming.")
            }
            sendJson(ex, 200, """{"paused":false}""")
        }
        fun intervention(path: String, done: String, result: (HttpExchange) -> InterventionResult) =
            route(path, authKey, "POST") { ex ->
                val ok = BrainEventBus.resolveIntervention(result(ex), ex.query("id"))
                sendJson(ex, if (ok) 200 else 409, if (ok) """{"status":"$done"}""" else """{"error":"No pending intervention"}""")
            }
        intervention("/api/brain/resume", "resumed") { InterventionResult(InterventionAction.RESUME) }
        intervention("/api/brain/skip", "skipped") { InterventionResult(InterventionAction.SKIP) }
        intervention("/api/brain/abort", "aborted") { InterventionResult(InterventionAction.ABORT) }
        intervention("/api/brain/execute", "executing with modified args") { ex ->
            InterventionResult(InterventionAction.EXECUTE, ex.jsonBody().obj("args")?.mapValues { it.value.toPrimitiveArg() })
        }
        intervention("/api/brain/inject", "message injected") { ex ->
            InterventionResult(InterventionAction.INJECT, injectedMessage = ex.jsonBody().required("message"))
        }

        route("/api/config", authKey, "GET", "POST") { ex ->
            val refs = agent.configRefs
            if (ex.requestMethod == "POST") ex.jsonBody().obj("llm")?.let { llm ->
                llm.int("maxTokens")?.let { config.llm.maxTokens = it.coerceIn(256, 200_000) }
                llm.double("temperature")?.let { config.llm.temperature = it }
            }
            sendJson(ex, 200, buildJsonObject {
                putJsonObject("server") {
                    put("address", refs.shown("server.address", config.server.address))
                    put("port", config.server.port)
                    put("autoConnect", config.server.autoConnect)
                    put("autoReconnect", config.server.autoReconnect)
                }
                putJsonObject("llm") {
                    put("provider", refs.shown("llm.provider", config.llm.provider))
                    put("baseUrl", refs.raw("llm.baseUrl") ?: LlmProviders.resolveBaseUrl(config.llm))
                    put("model", refs.shown("llm.model", config.llm.model))
                    put("apiKey", if (config.llm.apiKey.isNotBlank()) "***" else "")
                    put("maxTokens", config.llm.maxTokens)
                    put("temperature", config.llm.temperature)
                }
                putJsonObject("agents") {
                    putAgentLlm("brain", agent.llmConfig)
                    putAgentLlm("task", agent.taskLlmConfigFor(agent.currentDirective))
                    putAgentLlm("rp", agent.rpLlmConfig)
                }
                putModelSelection(config, refs)
                putJsonArray("llmProviders") {
                    for (p in LlmProviders.all()) addJsonObject {
                        put("id", p.id)
                        put("label", p.label)
                        put("kind", p.kind.name.lowercase())
                        put("baseUrl", p.defaultBaseUrl)
                        put("requiresApiKey", p.requiresApiKey)
                        put("local", p.local)
                        if (p.defaultAcpCommand.isNotBlank()) put("acpCommand", p.defaultAcpCommand)
                    }
                }
                putJsonObject("behavior") {
                    putBehaviorToggles(config)
                    put("defaultGoal", refs.shown("behavior.defaultGoal", config.behavior.defaultGoal))
                    put("maxCommandsPerTurn", config.behavior.maxCommandsPerTurn)
                    put("maxCommandsPerGoal", config.behavior.maxCommandsPerGoal)
                    put("maxCommandsHardCap", config.behavior.maxCommandsHardCap)
                    put("historyWindowSize", config.behavior.historyWindowSize)
                    put("brainCheckInSeconds", config.behavior.brainCheckInSeconds)
                }
                putJsonObject("profile") {
                    put("name", agent.profile.name)
                    put("personality", agent.profile.personality)
                }
                putJsonObject("refs") {
                    for (path in refs.entries.keys) refs.raw(path)?.let { put(path, if (ConfigRefs.isSecret(path)) "***" else it) }
                }
            })
        }

        route("/api/settings", authKey, "GET", "POST") { ex ->
            if (ex.requestMethod == "GET") return@route sendJson(ex, 200, settingsJson(agent))
            val update = try {
                agent.updateSettings(ex.jsonBody())
            } catch (e: SettingsUpdate.Invalid) {
                throw BadRequest(e.message ?: "Invalid settings")
            }
            sendJson(ex, 200, JsonObject(settingsJson(agent) + ("changed" to JsonArray(update.changed.map(::JsonPrimitive)))))
        }

        route("/api/settings/test", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            body.str("voice")?.let { which ->
                if (which != "stt" && which != "tts") throw BadRequest("voice must be stt or tts")
                val patch = buildJsonObject {
                    putJsonObject("voice") {
                        put(which, body["settings"] ?: JsonObject(emptyMap()))
                        if (which == "stt") body["tts"]?.let { put("tts", it) }
                    }
                }
                val candidate = try {
                    SettingsUpdate.apply(config, agent.configRefs, patch).config.voice
                } catch (e: SettingsUpdate.Invalid) {
                    throw BadRequest(e.message ?: "Invalid settings")
                }
                return@route sendJson(ex, 200, runBlocking { VoiceProbe.run(which, candidate) })
            }
            val modelId = body.str("model")?.trim()?.ifBlank { null }
            val role = body.str("role") ?: "brain"
            val settings = body["settings"] ?: JsonObject(emptyMap())
            val patch = if (modelId != null) {
                buildJsonObject { putJsonObject("modelSelection") { putJsonArray("models") { add(JsonObject(mapOf("id" to JsonPrimitive(modelId), "llm" to settings))) } } }
            } else {
                if (role !in SettingsUpdate.ROLES) throw BadRequest("Unknown role '$role' (expected brain, task or rp)")
                buildJsonObject { putJsonObject("roles") { put(role, settings) } }
            }
            val candidate = try {
                SettingsUpdate.apply(config, agent.configRefs, patch).config
            } catch (e: SettingsUpdate.Invalid) {
                throw BadRequest(e.message ?: "Invalid settings")
            }
            val llm = when {
                modelId != null -> candidate.modelSelection.models.first { it.id.trim() == modelId }.llm
                role == "task" -> agent.withProfile(candidate.taskLlm ?: candidate.llm)
                role == "rp" -> agent.withProfile(candidate.rpLlm ?: candidate.llm)
                else -> agent.withProfile(candidate.llm)
            }
            sendJson(ex, 200, runBlocking { EndpointProbe.run(llm, agent.budget) })
        }

        route("/api/modes", authKey, "GET", "POST") { ex ->
            if (ex.requestMethod == "POST") {
                val body = ex.jsonBody()
                val parsedMode = body.str("agentMode")?.let { raw ->
                    AgentMode.parse(raw)
                        ?: throw BadRequest("Invalid agentMode '$raw'; expected one of ${AgentMode.entries.joinToString { it.wire }}")
                }
                val parsedProactiveness = body.str("proactiveness")?.let { raw ->
                    Proactiveness.parse(raw)
                        ?: throw BadRequest("Invalid proactiveness '$raw'; expected one of ${Proactiveness.entries.joinToString { it.wire }}")
                }
                val parsedPlaystyle = body.str("playstyle")?.let { raw ->
                    PlaystylePreference.parse(raw)
                        ?: throw BadRequest("Invalid playstyle '$raw'; expected one of ${PlaystylePreference.entries.joinToString { it.wire }}")
                }
                agent.updateBehavior { b ->
                    b.copy(
                        waterSafety = body.bool("waterSafety") ?: b.waterSafety,
                        autoEat = body.bool("autoEat") ?: b.autoEat,
                        selfDefense = body.bool("selfDefense") ?: b.selfDefense,
                        dangerAvoidance = body.bool("dangerAvoidance") ?: b.dangerAvoidance,
                        nightSafety = body.bool("nightSafety") ?: b.nightSafety,
                        torchPlace = body.bool("torchPlace") ?: b.torchPlace,
                        autoCollect = body.bool("autoCollect") ?: b.autoCollect,
                        idleLook = body.bool("idleLook") ?: b.idleLook,
                        rpAgent = body.bool("rpAgent") ?: b.rpAgent,
                        selfPrompter = body.bool("selfPrompter") ?: b.selfPrompter,
                        autoRespawn = body.bool("autoRespawn") ?: b.autoRespawn,
                        greetOnJoin = body.bool("greetOnJoin") ?: b.greetOnJoin,
                        brainEnabled = body.bool("brainEnabled") ?: b.brainEnabled,
                        agentMode = parsedMode ?: b.agentMode,
                        proactiveness = parsedProactiveness ?: b.proactiveness,
                        playstyle = parsedPlaystyle ?: b.playstyle,
                        fastMacros = body.bool("fastMacros") ?: b.fastMacros,
                        socialFrontEnd = body.bool("socialFrontEnd") ?: b.socialFrontEnd,
                        autonomousDrives = body.bool("autonomousDrives") ?: b.autonomousDrives,
                        reflectorEnabled = body.bool("reflectorEnabled") ?: b.reflectorEnabled,
                        rpRewrite = body.bool("rpRewrite") ?: b.rpRewrite,
                        autoEscalateTaskModel = body.bool("autoEscalateTaskModel") ?: b.autoEscalateTaskModel
                    )
                }
            }
            sendJson(ex, 200, buildJsonObject { putBehaviorToggles(config) })
        }

        route("/api/decisions", authKey, "GET", "POST") { ex ->
            val d = config.decisions
            if (ex.requestMethod == "POST") {
                val body = ex.jsonBody()
                body.bool("enabled")?.let { d.enabled = it }
                body.bool("chatTriage")?.let { d.chatTriage = it }
                body.bool("taskStatus")?.let { d.taskStatus = it }
                body.bool("goalCheck")?.let { d.goalCheck = it }
                body.bool("social")?.let { d.social = it }
                body.bool("attachVision")?.let { d.attachVision = it }
                runCatching { agent.saveConfig() }.onFailure { logger.warn("saving config failed: {}", it.toString()) }
            }
            sendJson(ex, 200, buildJsonObject {
                put("active", agent.decisions.enabled)
                put("enabled", d.enabled)
                put("provider", d.provider)
                put("model", d.model)
                put("chatTriage", d.chatTriage)
                put("taskStatus", d.taskStatus)
                put("goalCheck", d.goalCheck)
                put("social", d.social)
                put("attachVision", d.attachVision)
            })
        }

        route("/api/vision/frame", authKey, "GET") { ex ->
            val maxAgeMs = (ex.query("maxAgeMs")?.toLongOrNull() ?: 2000L).coerceIn(0L, 60_000L)
            agent.vision.noteConsumed()
            // http worker thread not main, so blocking on render is fine
            val frame = runBlocking { agent.vision.captureForDisplay(maxAgeMs) } ?: return@route sendError(ex, 404, "vision disabled or no world")
            ex.responseHeaders.add("Content-Type", "image/jpeg")
            ex.responseHeaders.add("Cache-Control", "no-store")
            ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
            ex.responseHeaders.add("X-Vision-Seq", frame.seq.toString())
            ex.sendResponseHeaders(200, frame.jpeg.size.toLong())
            ex.responseBody.use { it.write(frame.jpeg) }
        }

        route("/api/voice", authKey, "GET") { ex -> sendJson(ex, 200, jsonOf(agent.voice.status())) }

        route("/api/vision/status", authKey, "GET") { ex -> sendJson(ex, 200, buildJsonObject { putVisionStatus(agent, config) }) }

        route("/api/vision/config", authKey, "GET", "POST") { ex ->
            if (ex.requestMethod == "POST") {
                val body = ex.jsonBody()
                val v = config.vision
                body.bool("enabled")?.let { on ->
                    v.enabled = on
                    if (on && v.llmAttach != "off") ToolRegistry.register(CaptureViewTool) else ToolRegistry.unregister("captureView")
                }
                body.str("resolution")?.takeIf { it in setOf("360p", "480p", "720p") }?.let { v.resolution = it }
                body.long("captureIntervalMs")?.let { v.captureIntervalMs = it.coerceIn(0L, 60_000L) }
                body.str("renderMode")?.takeIf { it in setOf("eco", "standard", "heavy") }?.let { v.renderMode = it }
                runCatching { agent.saveConfig() }.onFailure { logger.warn("saving config failed: {}", it.toString()) }
            }
            sendJson(ex, 200, buildJsonObject { putVisionStatus(agent, config) })
        }

        route("/api/world/surface", authKey, "GET") { ex ->
            val player = agent.client.player
                ?: return@route sendJson(ex, 200, """{"cx":0,"cy":0,"cz":0,"r":0,"surface":[],"entities":[]}""")
            val r = (ex.query("r")?.toIntOrNull() ?: 24).coerceIn(8, 48)
            val surface = agent.worldReader.getSurface(player.blockPosition(), r)
            sendJson(ex, 200, buildJsonObject {
                putCenter(player.blockPosition(), r)
                putJsonArray("surface") {
                    for (p in surface) {
                        addJsonArray {
                            add(p.dx)
                            add(p.dz)
                            add(p.y)
                            add(p.block)
                        }
                    }
                }
                putEntities(agent, r.toDouble())
            })
        }

        route("/api/world/volume", authKey, "GET") { ex ->
            val player = agent.client.player
                ?: return@route sendJson(ex, 200, """{"cx":0,"cy":0,"cz":0,"r":0,"blocks":[],"entities":[]}""")
            val r = (ex.query("r")?.toIntOrNull() ?: 8).coerceIn(4, 16)
            val blocks = agent.worldReader.getVolume(player.blockPosition(), r, -6, 9)
            sendJson(ex, 200, buildJsonObject {
                putCenter(player.blockPosition(), r)
                putJsonArray("blocks") {
                    for (b in blocks) {
                        addJsonArray {
                            add(b.dx)
                            add(b.dy)
                            add(b.dz)
                            add(b.block)
                        }
                    }
                }
                putEntities(agent, (r + 4).toDouble())
            })
        }

        route("/api/memory", authKey, "GET") { ex -> sendJson(ex, 200, agent.memoryBank.toJson()) }

        route("/api/budget", authKey, "GET", "POST") { ex ->
            if (ex.requestMethod == "POST") {
                val body = ex.jsonBody()
                val keys = listOf("usdPerDay", "usdPerSession", "tokensPerHour")
                if (keys.any { it in body }) {
                    val b = config.llm.budget ?: LlmBudget().also { config.llm.budget = it }
                    fun limit(key: String): Double? = (body[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let {
                        it.doubleOrNull?.takeIf { v -> v >= 0 } ?: throw BadRequest("'$key' must be a non-negative number or null")
                    }
                    if ("usdPerDay" in body) b.usdPerDay = limit("usdPerDay")
                    if ("usdPerSession" in body) b.usdPerSession = limit("usdPerSession")
                    if ("tokensPerHour" in body) b.tokensPerHour = limit("tokensPerHour")?.toLong()
                    runCatching { agent.saveConfig() }.onFailure { logger.warn("saving config failed: {}", it.toString()) }
                }
                body.str("reset")?.let { window ->
                    try { agent.budget.reset(window) } catch (e: IllegalArgumentException) { throw BadRequest(e.message ?: "bad reset") }
                }
                agent.budget.limitsChanged()
            }
            sendJson(ex, 200, agent.budget.toJson())
        }

        route("/api/session", authKey, "GET") { ex ->
            if (ex.query("format") == "json") return@route sendJson(ex, 200, buildJsonObject {
                put("file", agent.sessionLogger.file?.fileName?.toString())
                put("totals", agent.sessionLogger.totalsJson())
            })
            ex.responseHeaders.add("Content-Disposition", "inline; filename=\"${agent.sessionLogger.file?.fileName ?: "session.log"}\"")
            sendText(ex, 200, agent.sessionLogger.readText().ifBlank { "(session log is empty)" })
        }

        trainingRoutes(agent, authKey)
    }

    private fun HttpServer.trainingRoutes(agent: Agent, authKey: String) {
        val training = agent.training
        fun options(body: JsonObject): ShareOptions {
            val o = body.obj("options") ?: JsonObject(emptyMap())
            val d = agent.config.training
            return ShareOptions(
                othersAgreed = o.bool("othersAgreed") ?: false,
                includeImages = o.bool("includeImages") ?: d.includeImages,
                includeToolOutput = o.bool("includeToolOutput") ?: d.includeToolOutput,
                includeVoice = o.bool("includeVoice") ?: d.includeVoice,
            )
        }
        fun consent(body: JsonObject, options: ShareOptions): Consent {
            val c = body.obj("consent") ?: JsonObject(emptyMap())
            return Consent(c.bool("adult") == true, c.bool("providerTerms") == true, options.othersAgreed, at = Instant.now().toString())
        }
        fun guarded(block: () -> Unit) = try { block() } catch (e: IllegalArgumentException) {
            throw BadRequest(e.message ?: "Bad request")
        } catch (e: IllegalStateException) {
            throw BadRequest(e.message ?: "Bad request")
        }

        route("/api/training", authKey, "GET") { ex -> sendJson(ex, 200, training.status()) }
        route("/api/training/capture", authKey, "POST") { ex ->
            training.setCapture(ex.jsonBody().bool("on") ?: throw BadRequest("Missing 'on' field"))
            sendJson(ex, 200, training.status())
        }
        route("/api/training/preview", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            guarded { sendJson(ex, 200, training.preview(body.required("session"), options(body))) }
        }
        route("/api/training/export", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            val session = body.required("session")
            guarded {
                val file = training.export(session, options(body))
                try {
                    ex.responseHeaders.add("Content-Disposition", "attachment; filename=\"mindcraft-trace-$session.zip\"")
                    sendBytes(ex, 200, "application/zip", Files.readAllBytes(file))
                } finally {
                    Files.deleteIfExists(file)
                }
            }
        }
        route("/api/training/share", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            val sessions = body.arr("sessions")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            if (sessions.isEmpty()) throw BadRequest("Pick at least one session")
            val options = options(body)
            guarded { sendJson(ex, 200, training.share(sessions, options, consent(body, options))) }
        }
        route("/api/training/autoshare", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            guarded {
                if (body.bool("enable") == true) {
                    val options = options(body)
                    training.enableAutoShare(options, consent(body, options), body.obj("consent")?.bool("understandsAll") == true)
                } else training.disableAutoShare()
            }
            sendJson(ex, 200, training.status())
        }
        route("/api/training/delete", authKey, "POST") { ex ->
            guarded { training.deleteAll() }
            sendJson(ex, 200, training.status())
        }
        route("/api/training/label", authKey, "POST") { ex ->
            val body = ex.jsonBody()
            val rating = body.required("rating")
            if (rating !in setOf("up", "down") && rating.toIntOrNull() !in 1..5) throw BadRequest("rating is up, down or 1-5")
            training.label(body.required("target"), rating, body.str("note") ?: "")
            sendJson(ex, 200, buildJsonObject { put("ok", true) })
        }

        fun defaultAndyBaseUrl(): String {
            val resolved = LlmProviders.resolveBaseUrl(agent.config.llm)
            return if (AndyAuth.isAndyEndpoint(agent.config.llm.provider, resolved)) resolved else AndyAuth.DEFAULT_BASE_URL
        }
        route("/api/andy/auth", authKey, "GET") { ex ->
            val baseUrl = ex.query("baseUrl")?.trim()?.takeIf { it.isNotEmpty() } ?: defaultAndyBaseUrl()
            val refresh = ex.query("refresh") in setOf("1", "true", "yes")
            sendJson(ex, 200, AndyAuthSession.statusJson(baseUrl, refreshAccount = refresh))
        }
        route("/api/andy/auth/start", authKey, "POST") { ex ->
            val raw = ex.requestBody.bufferedReader().readText().trim()
            val body = if (raw.isEmpty()) JsonObject(emptyMap()) else WireJson.parseToJsonElement(raw).jsonObject
            val baseUrl = body.str("baseUrl")?.trim()?.takeIf { it.isNotEmpty() } ?: defaultAndyBaseUrl()
            try {
                sendJson(ex, 200, AndyAuthSession.startLogin(baseUrl))
            } catch (e: AndyAuthException) {
                sendError(ex, 400, e.message ?: "Andy OAuth sign-in failed")
            }
        }
        route("/api/andy/auth/cancel", authKey, "POST") { ex ->
            sendJson(ex, 200, AndyAuthSession.cancelLogin(defaultAndyBaseUrl()))
        }
        route("/api/andy/auth/logout", authKey, "POST") { ex ->
            val raw = ex.requestBody.bufferedReader().readText().trim()
            val body = if (raw.isEmpty()) JsonObject(emptyMap()) else WireJson.parseToJsonElement(raw).jsonObject
            val baseUrl = body.str("baseUrl")?.trim()?.takeIf { it.isNotEmpty() } ?: defaultAndyBaseUrl()
            sendJson(ex, 200, AndyAuthSession.logout(baseUrl))
        }
    }

    fun checkAuth(ex: HttpExchange, authKey: String): Boolean {
        if (authKey.isBlank()) return true
        val headerToken = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim()
        // EventSource can't set headers so the dashboard sse uses ?token=
        val queryToken = ex.query("token")
        if (tokenMatches(headerToken, authKey) || tokenMatches(queryToken, authKey)) return true
        sendError(ex, 401, "Unauthorized")
        return false
    }

    private fun tokenMatches(token: String?, authKey: String): Boolean =
        token != null && MessageDigest.isEqual(token.toByteArray(), authKey.toByteArray())

    private fun sendJson(ex: HttpExchange, code: Int, body: JsonElement) = sendJson(ex, code, body.toString())

    private fun jsonOf(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is JsonElement -> v
        is Map<*, *> -> JsonObject(v.entries.associate { (k, value) -> k.toString() to jsonOf(value) })
        is Iterable<*> -> JsonArray(v.map(::jsonOf))
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }

    fun sendJson(ex: HttpExchange, code: Int, body: String) = send(ex, code, "application/json", body)

    private fun sendText(ex: HttpExchange, code: Int, body: String) = send(ex, code, "text/plain; charset=utf-8", body)

    fun sendError(ex: HttpExchange, code: Int, msg: String) = sendJson(ex, code, buildJsonObject { put("error", msg) })

    private fun send(ex: HttpExchange, code: Int, contentType: String, body: String) = sendBytes(ex, code, contentType, body.toByteArray())

    private fun sendBytes(ex: HttpExchange, code: Int, contentType: String, bytes: ByteArray) {
        ex.responseHeaders.add("Content-Type", contentType)
        ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}

private fun settingsJson(agent: Agent): JsonObject {
    val config = agent.config
    val view = SettingsUpdate.view(config, agent.configRefs)
    return JsonObject(view + mapOf(
        "effective" to buildJsonObject {
            put("brain", "${agent.llmConfig.provider}/${agent.llmConfig.model}")
            put("task", agent.taskModelLabelFor(agent.currentDirective))
            put("rp", "${agent.rpLlmConfig.provider}/${agent.rpLlmConfig.model}")
            put("decisions", agent.decisions.enabled)
        },
        "voiceTransports" to buildJsonArray {
            for (t in VoiceTransports.all()) addJsonObject {
                put("id", t.id)
                put("connected", t.connected)
            }
        },
        "warnings" to buildJsonArray { ConfigValidation.warningsFor(config, agent.configRefs.warnings).forEach { add(it) } }
    ))
}

private fun JsonObjectBuilder.putBehaviorToggles(config: MindcraftConfig) {
    val b = config.behavior
    put("waterSafety", b.waterSafety)
    put("autoEat", b.autoEat)
    put("selfDefense", b.selfDefense)
    put("dangerAvoidance", b.dangerAvoidance)
    put("nightSafety", b.nightSafety)
    put("torchPlace", b.torchPlace)
    put("autoCollect", b.autoCollect)
    put("idleLook", b.idleLook)
    put("rpAgent", b.rpAgent)
    put("selfPrompter", b.selfPrompter)
    put("autoRespawn", b.autoRespawn)
    put("greetOnJoin", b.greetOnJoin)
    put("brainEnabled", b.brainEnabled)
    put("agentMode", b.agentMode.wire)
    put("proactiveness", b.proactiveness.wire)
    put("playstyle", b.playstyle.wire)
    put("fastMacros", b.fastMacros)
    put("socialFrontEnd", b.socialFrontEnd)
    put("autonomousDrives", b.autonomousDrives)
    put("reflectorEnabled", b.reflectorEnabled)
    put("rpRewrite", b.rpRewrite)
    put("autoEscalateTaskModel", b.autoEscalateTaskModel)
}

private fun JsonObjectBuilder.putVisionStatus(agent: Agent, config: MindcraftConfig) {
    val v = config.vision
    put("enabled", v.enabled)
    put("resolution", v.resolution)
    put("renderMode", v.renderMode)
    put("captureIntervalMs", v.captureIntervalMs)
    put("llmAttach", v.llmAttach)
    put("source", v.source)
    put("activeSource", agent.vision.activeSource())
    val frame = agent.vision.latestFrame()
    put("lastSeq", frame?.seq ?: 0L)
    put("lastAtMs", frame?.atMs ?: 0L)
    put("lastRenderMs", frame?.renderMs ?: 0L)
    put("width", frame?.width ?: 0)
    put("height", frame?.height ?: 0)
}

private fun JsonObjectBuilder.putCenter(pos: BlockPos, r: Int) {
    put("cx", pos.x)
    put("cy", pos.y)
    put("cz", pos.z)
    put("r", r)
}

private fun JsonObjectBuilder.putEntities(agent: Agent, radius: Double) = putJsonArray("entities") {
    for (e in agent.worldReader.getNearbyEntities(radius).take(40)) addJsonObject {
        put("name", e.name)
        put("type", e.type)
        put("x", e.pos.x)
        put("y", e.pos.y)
        put("z", e.pos.z)
        e.health?.let { put("health", it) }
        put("distance", e.distance.roundTo(1))
    }
}

private fun JsonObjectBuilder.putAgentLlm(key: String, cfg: LlmConfig) = putJsonObject(key) {
    put("provider", cfg.provider)
    put("model", cfg.model)
    put("baseUrl", LlmProviders.resolveBaseUrl(cfg))
}

private fun ConfigRefs.shown(path: String, value: String) = raw(path) ?: value

private fun JsonObjectBuilder.putModelSelection(config: MindcraftConfig, refs: ConfigRefs) {
    val selection = config.modelSelection
    putJsonObject("modelSelection") {
        put("enabled", selection.enabled)
        put("defaultTaskModel", refs.shown("modelSelection.defaultTaskModel", selection.defaultTaskModel))
        putJsonArray("criteria") {
            for ((i, criterion) in selection.criteria.withIndex()) addJsonObject {
                val at = "modelSelection.criteria[$i]"
                put("name", refs.shown("$at.name", criterion.name))
                put("description", refs.shown("$at.description", criterion.description))
                put("whenToPrioritize", refs.shown("$at.whenToPrioritize", criterion.whenToPrioritize))
            }
        }
        putJsonArray("models") {
            for ((i, model) in selection.models.withIndex()) addJsonObject {
                val at = "modelSelection.models[$i]"
                put("id", refs.shown("$at.id", model.id))
                put("enabled", model.enabled)
                put("notes", refs.shown("$at.notes", model.notes))
                putJsonObject("llm") {
                    put("provider", refs.shown("$at.llm.provider", model.llm.provider))
                    put("model", refs.shown("$at.llm.model", model.llm.model))
                    put("baseUrl", refs.raw("$at.llm.baseUrl") ?: LlmProviders.resolveBaseUrl(model.llm))
                    put("apiKey", if (model.llm.apiKey.isNotBlank()) "***" else "")
                    put("maxTokens", model.llm.maxTokens)
                    put("temperature", model.llm.temperature)
                    put("nativeToolCalls", model.llm.nativeToolCalls)
                    model.llm.reasoningEffort?.let { put("reasoningEffort", refs.shown("$at.llm.reasoningEffort", it)) }
                }
                putJsonObject("scores") { for ((name, score) in model.scores) put(name, score) }
            }
        }
    }
}
