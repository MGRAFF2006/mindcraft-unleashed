package org.mindcraftce.mindcraftUnleashed.core.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolParserTest {

    private fun fakeTool(name: String, vararg params: ToolParameter) = object : ToolSpec {
        override val name = name
        override val description = "test tool"
        override val parameters = params.toList()
        override val isAction = false
    }

    private val tools = mapOf(
        "mine" to fakeTool(
            "mine",
            ToolParameter("block", "string", "block to mine"),
            ToolParameter("count", "integer", "how many")
        ),
        "say" to fakeTool("say", ToolParameter("message", "string", "chat message")),
        "stop" to fakeTool("stop"),
        "goto" to fakeTool(
            "goto",
            ToolParameter("x", "number", "x"),
            ToolParameter("y", "number", "y"),
            ToolParameter("sprint", "boolean", "sprint there")
        )
    )

    private fun parse(text: String) = ToolParser.parse(text) { tools[it] }

    @Test
    fun testPositionalArgsWithQuotes() {
        val calls = parse("""!mine("iron_ore", 8)""")
        assertEquals(1, calls.size)
        assertEquals("mine", calls[0].name)
        assertEquals(mapOf("block" to "iron_ore", "count" to 8), calls[0].args)
    }

    @Test
    fun namedArgs() {
        val eq = parse("""!mine(block="iron_ore", count=8)""")
        val colon = parse("""!mine(block: "iron_ore", count: 8)""")
        assertEquals(mapOf("block" to "iron_ore", "count" to 8), eq[0].args)
        assertEquals(eq[0].args, colon[0].args)
    }

    @Test
    fun mixedPositional() {
        val calls = parse("""!mine("iron_ore", count=3)""")
        assertEquals(mapOf("block" to "iron_ore", "count" to 3), calls[0].args)
    }

    @Test
    fun skipsUnknownToolNames() {
        val calls = parse("""I will !definitely() do that. !say("ok")""")
        assertEquals(listOf("say"), calls.map { it.name })
    }

    @Test
    fun colonInsideQuotesStaysLiteral() {
        val calls = parse("""!say("warning: lava ahead")""")
        assertEquals(mapOf("message" to "warning: lava ahead"), calls[0].args)
    }

    @Test
    fun commasInsideQuotesStayLiteral() {
        val calls = parse("""!say("first, second, third")""")
        assertEquals(mapOf("message" to "first, second, third"), calls[0].args)
    }

    @Test
    fun multipleCallsIncludingZeroArgCall() {
        val calls = parse("""!say("done") then !stop()""")
        assertEquals(listOf("say", "stop"), calls.map { it.name })
        assertTrue(calls[1].args.isEmpty())
    }

    @Test
    fun numberAndBooleanCoercion() {
        val calls = parse("""!goto(10.5, -3, true)""")
        assertEquals(mapOf("x" to 10.5, "y" to -3.0, "sprint" to true), calls[0].args)
    }

    @Test
    fun unparseableTypedValueFallsBackToString() {
        val calls = parse("""!mine("oak_log", lots)""")
        assertEquals("lots", calls[0].args["count"])
    }

    @Test
    fun unrecognizedKeyPrefixStaysPositional() {
        val calls = parse("""!say(note: this is positional)""")
        assertEquals(mapOf("message" to "note: this is positional"), calls[0].args)
    }

    @Test
    fun testStripsSingleQuotes() {
        val calls = parse("!mine('oak_log', 2)")
        assertEquals(mapOf("block" to "oak_log", "count" to 2), calls[0].args)
    }

    @Test
    fun omitsMissingTrailingArgs() {
        val calls = parse("""!mine("oak_log")""")
        assertEquals(mapOf<String, Any?>("block" to "oak_log"), calls[0].args)
    }

    @Test
    fun returnsEmptyForPlainProse() {
        assertTrue(parse("Sure! I'll get right on that (no really).").isEmpty())
    }

    @Test
    fun handlesQuoted() {
        assertEquals(listOf("on my way (2 min)"), parse("""!say("on my way (2 min)")""").map { it.args["message"] })
        assertEquals(listOf("hello (world)"), parse("!say(hello (world))").map { it.args["message"] })
    }

    @Test
    fun unbalancedApostropheClosesAtFirstParen() {
        val calls = parse("!say(I'm here) then !stop()")
        assertEquals("I'm here", calls.first().args["message"])
        assertEquals(listOf("say", "stop"), calls.map { it.name })
    }
}
