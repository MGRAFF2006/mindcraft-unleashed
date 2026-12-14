package org.mindcraftce.mindcraftUnleashed.core.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import java.util.Locale
import kotlin.coroutines.CoroutineContext

class AgentRegistry<A : Any>(
    val maxAgents: Int,
    context: CoroutineContext = Dispatchers.Default,
    private val newEvents: () -> AgentEvents = { AgentEvents(replayLimit = 200, transientTypes = setOf("llm_token", "brain_token")) }
) : AutoCloseable {
    class Seat(val events: AgentEvents, val scope: CoroutineScope)

    private class Entry<A>(val agent: A, val seat: Seat)

    private val root = CoroutineScope(context + SupervisorJob())
    private val agents = LinkedHashMap<String, Entry<A>>()
    @Volatile private var closed = false

    init {
        require(maxAgents >= 1) { "maxAgents must be at least 1" }
    }

    fun spawn(name: String, create: (Seat) -> A): A = synchronized(agents) {
        check(!closed) { "The runtime is shut down" }
        val key = key(name)
        require(key !in agents) { "An agent named $name already exists" }
        require(agents.size < maxAgents) { "The runtime is full ($maxAgents agents)" }
        val seat = Seat(newEvents(), CoroutineScope(root.coroutineContext + SupervisorJob(root.coroutineContext[Job])))
        val agent = try {
            create(seat)
        } catch (e: Throwable) {
            seat.scope.cancel()
            throw e
        }
        agents[key] = Entry(agent, seat)
        agent
    }

    operator fun get(name: String): A? = synchronized(agents) { agents[key(name)]?.agent }

    fun seat(name: String): Seat? = synchronized(agents) { agents[key(name)]?.seat }

    fun despawn(name: String): A? {
        val entry = synchronized(agents) { agents.remove(key(name)) } ?: return null
        entry.seat.scope.cancel()
        return entry.agent
    }

    fun rename(from: String, to: String) = synchronized(agents) {
        val fromKey = key(from)
        val toKey = key(to)
        if (fromKey == toKey) return@synchronized
        val entry = requireNotNull(agents[fromKey]) { "No agent named $from" }
        require(toKey !in agents) { "An agent named $to already exists" }
        agents.remove(fromKey)
        agents[toKey] = entry
    }

    fun agents(): List<A> = synchronized(agents) { agents.values.map { it.agent } }

    val size: Int get() = synchronized(agents) { agents.size }

    fun close(onEach: (A) -> Unit) {
        val all = synchronized(agents) {
            closed = true
            agents.values.toList().also { agents.clear() }
        }
        all.forEach { entry ->
            try {
                onEach(entry.agent)
            } finally {
                entry.seat.scope.cancel()
            }
        }
        root.cancel()
    }

    override fun close() = close {}

    private fun key(name: String): String {
        require(name.isNotBlank()) { "Enter a name" }
        return name.lowercase(Locale.ROOT)
    }
}
