package org.mindcraftce.mindcraftUnleashed.client.scripting.hostfixture

import java.io.File
import java.util.concurrent.TimeUnit

// fixture for HostBridgeTest and CodeIndexTest
class Counter(var value: Int) {
    @Suppress("unused") private val secret = "hidden"
    private var kid: Counter? = null

    fun add(n: Int) { value += n }
    fun sum(a: Int, b: Long, c: Double): Int = a + b.toInt() + c.toInt()
    fun names(): List<String> = listOf("a", "b")
    fun child(): Counter = kid ?: Counter(0).also { kid = it }
    fun file(): File = File("/tmp/x")
    fun unit(u: TimeUnit?): String = u?.name ?: "none"
    override fun toString() = "Counter($value)"
}
