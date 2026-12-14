package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Source
import org.graalvm.polyglot.Value
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.core.voice.Intercepted
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

// runs pack scripts in graaljs with a load context per pack (events, recipe parsers)
// and a fresh context per tool or provider call, shared state goes through PackStore
internal object GraalPacks {
    private val logger = LoggerFactory.getLogger("MindcraftPacks")

    private const val LOAD_TIMEOUT_MS = 5_000L
    private const val HANDLER_TIMEOUT_MS = 2_000L
    private const val PARSER_TIMEOUT_MS = 2_000L
    private const val MAX_PENDING_EVENTS = 32
    private const val DEFAULT_TOOL_TIMEOUT_MS = 120_000L
    private const val PROVIDER_TIMEOUT_MS = 300_000L
    private const val INTERCEPT_TIMEOUT_MS = 250L

    private class Loaded(
        val pack: ModPack,
        val sources: Map<String, String>,
        val store: PackStore,
        val executor: ExecutorService,
        val context: Context,
        val handlers: Map<String, List<Value>>,
        val parsers: Map<String, Value>,
        val javaAccess: List<String>,
        val voice: Set<String>,
        val interceptor: Value?,
        val pending: AtomicInteger = AtomicInteger(),
    )

    private val loaded = ConcurrentHashMap<String, Loaded>()

    fun load(agent: () -> Agent, pack: ModPack, sources: Map<String, String>, javaAccess: List<String> = emptyList(), voice: Set<String> = emptySet()): PackScriptResult {
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mindcraft-pack-${pack.owner}").apply {
                isDaemon = true
                contextClassLoader = GraalPacks::class.java.classLoader
            }
        }
        val store = PackStore(pack.storeFile)
        val errors = CopyOnWriteArrayList<String>()
        val tools = mutableListOf<PackToolSpec>()
        val providers = mutableListOf<PackProviderSpec>()
        val parsers = LinkedHashMap<String, Value>()
        val handlers = LinkedHashMap<String, MutableList<Value>>()
        var handlerCount = 0
        var interceptor: Value? = null
        var currentFile: String? = null
        val recipeFiles = LinkedHashMap<String, String>()
        val tests = mutableListOf<PackTestSpec>()
        val registrar = object : ScriptApi.Registrar {
            override fun intercept(fn: Value) {
                interceptor = fn
            }

            override fun tool(spec: PackToolSpec, fn: Value) {
                tools.removeIf { it.name == spec.name }
                tools += spec.copy(file = currentFile)
            }

            override fun provider(spec: PackProviderSpec, fn: Value) {
                providers.removeIf { it.key == spec.key }
                providers += spec.copy(file = currentFile)
            }

            override fun recipeType(type: String, fn: Value) {
                parsers[type] = fn
                currentFile?.let { recipeFiles[type] = it }
            }

            override fun test(spec: PackTestSpec, fn: Value) {
                tests.removeIf { it.name == spec.name }
                tests += spec.copy(file = currentFile)
            }

            override fun on(event: String, fn: Value): Boolean {
                if (handlerCount >= ScriptApi.MAX_HANDLERS) return false
                handlerCount++
                handlers.getOrPut(event) { mutableListOf() } += fn
                return true
            }
        }
        val logs = CopyOnWriteArrayList<String>()
        val context = try {
            executor.submit<Context> {
                val ctx = ScriptSandbox.createContext()
                ScriptApi.bind(ctx, ScriptApi.Runtime(agent, logs, ScriptApi.Mode.EVENT, ScriptApi.PackScope(pack.owner, store, registrar, javaAccess, voice, pack.dir)))
                for ((name, code) in sources) {
                    currentFile = name
                    val rejection = ScriptSandbox.rejectionReason(code)
                    if (rejection != null) {
                        errors += "$name rejected: $rejection"
                        continue
                    }
                    try {
                        guarded(ctx, LOAD_TIMEOUT_MS) { ctx.eval(source(pack, name, code)) }
                    } catch (e: PolyglotException) {
                        errors += "$name: ${describe(e)}"
                    }
                }
                ctx
            }.get(LOAD_TIMEOUT_MS * (sources.size + 2), TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            executor.shutdownNow()
            return PackScriptResult(errors = errors + "engine: ${e.cause?.message ?: e.message ?: e.javaClass.simpleName}")
        }
        logs.forEach { logger.info("[pack {}] {}", pack.owner, it) }
        loaded.put(pack.owner, Loaded(pack, sources, store, executor, context, handlers, parsers, javaAccess, voice, interceptor))?.let(::close)
        return PackScriptResult(tools.toList(), providers.toList(), parsers.keys.toList(), handlerCount, errors.toList(), recipeFiles.toMap(), tests.toList())
    }

    fun unload(owner: String) {
        loaded.remove(owner)?.let(::close)
    }

    fun unloadAll() {
        val all = loaded.values.toList()
        loaded.clear()
        all.forEach(::close)
    }

    private fun close(l: Loaded) {
        try {
            l.executor.submit { l.context.close(true) }.get(2, TimeUnit.SECONDS)
        } catch (_: Exception) {
            try { l.context.close(true) } catch (_: Throwable) {}
        }
        l.executor.shutdownNow()
    }

    fun fire(name: String, data: Map<String, Any?>) {
        for (l in loaded.values) {
            val fns = l.handlers[name] ?: continue
            if (l.pending.incrementAndGet() > MAX_PENDING_EVENTS) {
                l.pending.decrementAndGet()
                continue
            }
            try {
                l.executor.execute {
                    try {
                        val payload = ScriptApi.guest(data + ("event" to name))
                        for (fn in fns) {
                            try {
                                guarded(l.context, HANDLER_TIMEOUT_MS) { fn.execute(payload) }
                            } catch (e: PolyglotException) {
                                logger.warn("Pack {} '{}' handler failed: {}", l.pack.owner, name, describe(e))
                            }
                        }
                    } catch (e: Throwable) {
                        logger.warn("Pack {} '{}' handler failed: {}", l.pack.owner, name, e.toString())
                    } finally {
                        l.pending.decrementAndGet()
                    }
                }
            } catch (_: RejectedExecutionException) {
                l.pending.decrementAndGet()
            }
        }
    }

    fun interceptVoice(data: Map<String, Any?>): Intercepted? {
        var text = data["text"] as? String
        var rewrittenBy: String? = null
        for (l in loaded.values) {
            val fn = l.interceptor ?: continue
            if ("listen" !in l.voice || l.pending.get() > 0) continue
            val payload = data + ("text" to text)
            val answer = try {
                l.executor.submit<Pair<Boolean, String?>> {
                    guarded(l.context, INTERCEPT_TIMEOUT_MS) {
                        val out = fn.execute(ScriptApi.guest(payload))
                        if (out == null || out.isNull || !out.hasMembers()) false to null
                        else (out.getMember("consume")?.takeIf { it.isBoolean }?.asBoolean() == true) to
                            out.getMember("text")?.takeIf { it.isString }?.asString()
                    }
                }.get(INTERCEPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                logger.debug("Pack {} voice.intercept passed: {}", l.pack.owner, e.toString())
                continue
            }
            if (answer.first) return Intercepted(true, null, l.pack.id)
            val rewritten = answer.second?.takeIf { it.isNotBlank() }
            if (rewritten != null) {
                text = rewritten
                rewrittenBy = l.pack.id
            }
        }
        return rewrittenBy?.let { Intercepted(false, text, it) }
    }

    fun parseRecipe(packId: String, type: String, json: String): String? {
        val l = loaded[packId] ?: return null
        val fn = l.parsers[type] ?: return null
        if (Thread.currentThread().name == "mindcraft-pack-$packId") return null
        return try {
            l.executor.submit<String?> {
                guarded(l.context, PARSER_TIMEOUT_MS) {
                    val parsed = l.context.eval("js", "JSON.parse").execute(json)
                    val out = fn.execute(parsed)
                    if (out == null || out.isNull) null else l.context.eval("js", "JSON.stringify").execute(out).asString()
                }
            }.get(PARSER_TIMEOUT_MS + 1_000, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            logger.debug("Pack {} parser for {} failed: {}", packId, type, e.toString())
            null
        }
    }

    suspend fun callTest(agent: () -> Agent, packId: String, spec: PackTestSpec, area: Map<String, Any?>): ToolResult {
        val timeout = spec.timeoutMs.takeIf { it > 0 } ?: DEFAULT_TOOL_TIMEOUT_MS
        return inCallContext(agent, packId, 0, timeout, "test ${spec.name}") { registry, rt ->
            val fn = registry.tests[spec.name] ?: return@inCallContext ToolResult.failed("Pack $packId has no test '${spec.name}'", ToolCodes.UNKNOWN_TOOL)
            toResult(fn.execute(ScriptApi.guest(area)), rt.logs)
        }
    }

    suspend fun callTool(agent: () -> Agent, packId: String, spec: PackToolSpec, args: Map<String, Any?>): ToolResult {
        val timeout = spec.timeoutMs.takeIf { it > 0 } ?: DEFAULT_TOOL_TIMEOUT_MS
        return inCallContext(agent, packId, 0, timeout, "tool ${spec.name}") { registry, rt ->
            val fn = registry.tools[spec.name] ?: return@inCallContext ToolResult.failed(
                "Pack $packId no longer registers the tool '${spec.name}' (reload the packs)", ToolCodes.UNKNOWN_TOOL)
            toResult(fn.execute(ScriptApi.guest(args.filterValues { it != null })), rt.logs)
        }
    }

    suspend fun callProvider(agent: () -> Agent, packId: String, key: String, item: String, count: Int, depth: Int): ToolResult =
        inCallContext(agent, packId, depth, PROVIDER_TIMEOUT_MS, "provider $key") { registry, rt ->
            val fn = registry.providers[key] ?: return@inCallContext ToolResult.failed(
                "Pack $packId no longer registers a provider for $key", ToolCodes.UNKNOWN_TOOL)
            toResult(fn.execute(item, count), rt.logs)
        }

    private class CallRegistry : ScriptApi.Registrar {
        val tools = HashMap<String, Value>()
        val providers = HashMap<String, Value>()
        val tests = HashMap<String, Value>()
        override fun tool(spec: PackToolSpec, fn: Value) { tools[spec.name] = fn }
        override fun ownTool(name: String): Value? = tools[name]
        override fun test(spec: PackTestSpec, fn: Value) { tests[spec.name] = fn }
        override fun provider(spec: PackProviderSpec, fn: Value) { providers[spec.key] = fn }
        override fun recipeType(type: String, fn: Value) {}
        override fun on(event: String, fn: Value) = true
        override fun intercept(fn: Value) {}
    }

    private suspend fun inCallContext(
        agent: () -> Agent,
        packId: String,
        depth: Int,
        timeoutMs: Long,
        what: String,
        call: (CallRegistry, ScriptApi.Runtime) -> ToolResult
    ): ToolResult {
        val l = loaded[packId] ?: return ToolResult.failed("Pack $packId is not loaded", ToolCodes.UNKNOWN_TOOL)
        val logs = CopyOnWriteArrayList<String>()
        val registry = CallRegistry()
        val job = coroutineContext[Job]
        val previousCl = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = javaClass.classLoader
        val context = try {
            ScriptSandbox.createContext()
        } catch (e: Throwable) {
            return ToolResult.failed("Script error: engine initialization failed: ${e.message}", ToolCodes.ERROR)
        } finally {
            Thread.currentThread().contextClassLoader = previousCl
        }
        val rt = ScriptApi.Runtime(agent, logs, ScriptApi.Mode.ACTION, ScriptApi.PackScope(packId, l.store, registry, l.javaAccess, l.voice, l.pack.dir), depth, job)
        var timedOut = false
        var finished = false
        try {
            return coroutineScope {
                val watchdog = launch(Dispatchers.IO) {
                    try {
                        delay(timeoutMs)
                        timedOut = true
                        try { context.interrupt(Duration.ofMillis(2000)) } catch (_: Throwable) {}
                    } catch (e: CancellationException) {
                        if (!finished) try { context.close(true) } catch (_: Throwable) {}
                        throw e
                    }
                }
                try {
                    withContext(Dispatchers.Default) {
                        val prev = Thread.currentThread().contextClassLoader
                        Thread.currentThread().contextClassLoader = GraalPacks::class.java.classLoader
                        try {
                            ScriptApi.bind(context, rt)
                            for ((name, code) in l.sources) context.eval(source(l.pack, name, code))
                            call(registry, rt)
                        } finally {
                            Thread.currentThread().contextClassLoader = prev
                        }
                    }
                } finally {
                    finished = true
                    watchdog.cancel()
                }
            }
        } catch (e: PolyglotException) {
            val text = if (timedOut) "Pack $packId $what timed out after ${timeoutMs}ms and was interrupted"
                else "Pack $packId $what: ${describe(e)}"
            return ToolResult.failed(withLogs(logs, text), if (timedOut) ToolCodes.ACTION_TIMEOUT else ToolCodes.ERROR)
        } catch (e: IllegalStateException) {
            return ToolResult.failed(withLogs(logs, "Pack $packId $what: ${e.message}"), ToolCodes.ERROR)
        } finally {
            try { context.close(true) } catch (_: Throwable) {}
        }
    }

    internal fun toResult(v: Value?, logs: List<String>): ToolResult {
        val r = when {
            v == null || v.isNull || v.toString() == "undefined" -> ToolResult.ok("done")
            v.isBoolean -> if (v.asBoolean()) ToolResult.ok("done") else ToolResult.failed("the script reported failure", ToolCodes.ERROR)
            v.isString -> ToolResult.ok(v.asString())
            v.hasMembers() -> {
                fun str(k: String) = if (v.hasMember(k)) v.getMember(k)?.takeUnless { it.isNull }?.let { if (it.isString) it.asString() else it.toString() } else null
                val text = str("text") ?: "done"
                val status = when (str("status")?.lowercase()) {
                    "partial" -> ToolStatus.PARTIAL
                    "failed", "error" -> ToolStatus.FAILED
                    "blocked" -> ToolStatus.BLOCKED
                    "cancelled" -> ToolStatus.CANCELLED
                    else -> if (v.hasMember("ok") && v.getMember("ok").isBoolean && !v.getMember("ok").asBoolean()) ToolStatus.FAILED else ToolStatus.OK
                }
                val code = str("code")
                when (status) {
                    ToolStatus.OK -> ToolResult.ok(text, code)
                    ToolStatus.PARTIAL -> ToolResult.partial(text, code)
                    ToolStatus.BLOCKED -> ToolResult.blocked(text, str("blocker") ?: text, code ?: ToolCodes.BLOCKED)
                    ToolStatus.CANCELLED -> ToolResult.cancelled(text)
                    ToolStatus.FAILED -> ToolResult.failed(text, code ?: ToolCodes.ERROR)
                }
            }
            else -> ToolResult.ok(v.toString())
        }
        return r.mapText { withLogs(logs, it) }
    }

    private fun withLogs(logs: List<String>, text: String) =
        if (logs.isEmpty()) text else "$text\n--- log ---\n" + logs.joinToString("\n") { "  $it" }

    private fun source(pack: ModPack, name: String, code: String): Source =
        Source.newBuilder("js", code, "${pack.id}/$name").build()

    private fun <T> guarded(context: Context, timeoutMs: Long, block: () -> T): T {
        val timer = Thread.ofVirtual().unstarted {
            try {
                Thread.sleep(timeoutMs)
                context.interrupt(Duration.ofMillis(1000))
            } catch (_: InterruptedException) {
            } catch (_: Throwable) {}
        }
        timer.start()
        try {
            return block()
        } finally {
            timer.interrupt()
        }
    }

    private fun describe(e: PolyglotException): String {
        val loc = try { e.sourceLocation } catch (_: Exception) { null }
        val line = loc?.startLine ?: -1
        val where = loc?.source?.name
        return (e.message ?: "execution failed") + if (line > 0) " ($where line $line)" else ""
    }
}
