package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.proxy.ProxyObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext

internal object GraalScripts {
    private val logger = LoggerFactory.getLogger("MindcraftScript")

    suspend fun run(agent: Agent, code: String, args: Map<String, Any?>, timeoutMs: Long): String {
        // truffle's ServiceLoader may use the context classloader, which isn't always the one with graaljs
        // pin it while creating the engine and running
        val previousCl = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = javaClass.classLoader
        val context = try {
            ScriptSandbox.createContext()
        } catch (e: Throwable) {
            Thread.currentThread().contextClassLoader = previousCl
            val msg = e.message ?: e.javaClass.simpleName
            logger.warn("GraalJS engine init failed: $msg")
            return "Script error: engine initialization failed: $msg"
        }

        val logs = CopyOnWriteArrayList<String>()
        var timedOut = false
        try {
            ScriptApi.bind(context, ScriptApi.Runtime(agent, logs, job = coroutineContext[Job]))
            context.getBindings("js").putMember("args", ProxyObject.fromMap(HashMap<String, Any?>(args.filterValues { it != null })))

            val value: Value? = withContext(Dispatchers.Default) {
                val watchdog = launch(Dispatchers.IO) {
                    delay(timeoutMs)
                    timedOut = true
                    try { context.interrupt(Duration.ofMillis(2000)) } catch (_: Throwable) {}
                }
                try {
                    val prev = Thread.currentThread().contextClassLoader
                    Thread.currentThread().contextClassLoader = javaClass.classLoader
                    try {
                        context.eval("js", code)
                    } finally {
                        Thread.currentThread().contextClassLoader = prev
                    }
                } finally {
                    watchdog.cancel()
                }
            }

            val resultText = value
                ?.takeIf { !it.isNull && it.toString() != "undefined" }
                ?.toString()
            return assemble(logs, resultText ?: "Script completed successfully")
        } catch (e: PolyglotException) {
            if (timedOut) {
                return assemble(logs, "Script timed out after ${timeoutMs}ms and was interrupted. " +
                    "Make it finish faster or avoid unbounded loops.")
            }
            logger.warn("Script execution failed: ${e.message}")
            return assemble(logs, formatError(e, code))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Script execution failed: ${e.message}")
            return assemble(logs, "Script error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { context.close(true) } catch (_: Throwable) {}
            Thread.currentThread().contextClassLoader = previousCl
        }
    }

    private fun assemble(logs: List<String>, main: String): String {
        if (logs.isEmpty()) return main
        val trace = logs.joinToString("\n") { "  $it" }
        return "$main\n--- log ---\n$trace"
    }

    private fun formatError(e: PolyglotException, code: String): String {
        val base = "Script error: ${e.message ?: "execution failed"}"
        val line = try { e.sourceLocation?.startLine ?: -1 } catch (_: Exception) { -1 }
        if (line < 1) return base
        val src = code.lineSequence().elementAtOrNull(line - 1)?.trim()
        return if (!src.isNullOrBlank()) "$base (line $line: `$src`)" else "$base (line $line)"
    }
}
