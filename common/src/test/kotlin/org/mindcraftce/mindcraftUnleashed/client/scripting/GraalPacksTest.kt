package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import java.nio.file.Path
import kotlin.io.path.createDirectories

class GraalPacksTest {
    @TempDir lateinit var root: Path
    private val noAgent: () -> Agent = { error("no agent in this test") }

    private fun pack(id: String = "testmod") = ModPack(id, root.resolve(id).also { it.createDirectories() })

    @AfterEach
    fun unload() = GraalPacks.unloadAll()

    private val source = """
        pack.registerTool({ name: "greet", description: "say hi", params: [{ name: "who", type: "string" }] },
            (args) => "hi " + args.who);
        pack.registerTool({ name: "typed" }, () => ({ status: "blocked", text: "no press", blocker: "build a press" }));
        pack.registerProvider({ item: "testmod:plate", description: "press it" }, (item, n) => item + " x" + n);
        pack.registerRecipeType("testmod:pressing", (r) => [{ output: r.result.id, machine: "testmod:press",
            inputs: [{ item: r.ingredient, count: 2 }] }]);
        events.on("chat", (e) => store.set("last", e.sender + ": " + e.message));
        store.set("loads", (store.get("loads") || 0) + 1);
    """

    @Test
    fun loadRecordsRegistrationsWithoutRunningThem() {
        val r = GraalPacks.load(noAgent, pack(), mapOf("main.js" to source))
        assertEquals(emptyList<String>(), r.errors)
        assertEquals(listOf("greet", "typed"), r.tools.map { it.name })
        assertEquals("who", r.tools[0].parameters.single().name)
        assertEquals(listOf("testmod:plate"), r.providers.map { it.key })
        assertEquals(listOf("testmod:pressing"), r.recipeTypes)
        assertEquals(1, r.eventHandlers)
        assertEquals(JsonPrimitive(1), PackStore(pack().storeFile).get("loads"))
    }

    @Test
    fun toolsAndProvidersRun() = runBlocking {
        val r = GraalPacks.load(noAgent, pack(), mapOf("main.js" to source))
        val greet = GraalPacks.callTool(noAgent, "testmod", r.tools[0], mapOf("who" to "Steve"))
        assertEquals(ToolStatus.OK, greet.status, greet.text)
        assertEquals("hi Steve", greet.text)
        val typed = GraalPacks.callTool(noAgent, "testmod", r.tools[1], emptyMap())
        assertEquals(ToolStatus.BLOCKED, typed.status, typed.toString())
        assertEquals("build a press", typed.blocker)
        assertEquals("testmod:plate x3", GraalPacks.callProvider(noAgent, "testmod", "testmod:plate", "testmod:plate", 3, 0).text)
        assertTrue(((PackStore(pack().storeFile).get("loads") as JsonPrimitive).content.toInt()) >= 2)
    }

    @Test
    fun recipeParsersRunInLoadContext() {
        GraalPacks.load(noAgent, pack(), mapOf("main.js" to source))
        val out = GraalPacks.parseRecipe("testmod", "testmod:pressing", """{"type":"testmod:pressing","ingredient":"minecraft:iron_ingot","result":{"id":"testmod:plate"}}""")
        val recipes = PackRecipes.fromScriptJson(out!!, null, "s") { emptyList() }
        assertEquals("testmod:plate", recipes.single().output.toString())
        assertEquals(2, recipes.single().inputs.single().count)
    }

    @Test
    fun eventHandlersRunOnPackThread() {
        GraalPacks.load(noAgent, pack(), mapOf("main.js" to source))
        GraalPacks.fire("chat", mapOf("sender" to "Alex", "message" to "hello"))
        val store = pack().storeFile
        val deadline = System.currentTimeMillis() + 5_000
        while (PackStore(store).get("last") == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(JsonPrimitive("Alex: hello"), PackStore(store).get("last"))
        GraalPacks.unloadAll()
        assertNull(GraalPacks.parseRecipe("testmod", "testmod:pressing", "{}"))
        GraalPacks.fire("chat", mapOf("sender" to "Bob", "message" to "x"))
    }

    @Test
    fun rejectsWorldMovingAPIs() {
        val r = GraalPacks.load(noAgent, pack(), mapOf(
            "a.js" to "skills.goTo(0, 64, 0);",
            "b.js" to "\nnot valid js (",
            "c.js" to "eval('1')",
            "d.js" to "events.on('nonsense', () => 1);",
        ))
        assertEquals(4, r.errors.size, r.errors.toString())
        assertTrue(r.errors[0].contains("not available at pack load"), r.errors[0])
        assertTrue(r.errors[1].contains("line"), r.errors[1])
        assertTrue(r.errors[2].contains("rejected"), r.errors[2])
        assertTrue(r.errors[3].contains("unknown event"), r.errors[3])
    }

    @Test
    fun voiceEvents() {
        val code = mapOf("v.js" to "events.on('voice', (e) => store.set('heard', e.text));")
        val denied = GraalPacks.load(noAgent, pack(), code)
        assertTrue(denied.errors.single().contains("voice \"listen\" grant"), denied.errors.toString())
        GraalPacks.unloadAll()
        val granted = GraalPacks.load(noAgent, pack(), code, voice = setOf("listen"))
        assertEquals(emptyList<String>(), granted.errors)
        assertEquals(1, granted.eventHandlers)
    }

    @Test
    fun voiceInterceptConsumes() {
        GraalPacks.load(noAgent, pack("a"), mapOf("i.js" to """
            voice.intercept((t) => t.text === "stop" ? { consume: true } : { text: t.text.toUpperCase() });
        """), voice = setOf("listen"))
        assertEquals(true, GraalPacks.interceptVoice(mapOf("speaker" to "Alex", "text" to "stop"))?.consumed)
        val rewritten = GraalPacks.interceptVoice(mapOf("speaker" to "Alex", "text" to "come here"))
        assertEquals("COME HERE", rewritten?.text)
        assertEquals("a", rewritten?.by)
        GraalPacks.unloadAll()
        val r = GraalPacks.load(noAgent, pack("b"), mapOf("i.js" to "voice.intercept((t) => ({ consume: true }));"))
        assertTrue(r.errors.single().contains("grant"), r.errors.toString())
        assertNull(GraalPacks.interceptVoice(mapOf("speaker" to "Alex", "text" to "stop")))
    }

    @Test
    fun voiceGrantsRequireApprovalMatchingPackHash() {
        val hash = "abc"
        assertEquals(emptyList<String>(), PackTrust.decideVoice(listOf("listen"), null, hash).granted)
        assertEquals(emptyList<String>(), PackTrust.decideVoice(listOf("listen"), PackApproval("old", emptyList(), listOf("listen")), hash).granted)
        assertEquals(listOf("listen"), PackTrust.decideVoice(listOf("listen", "speak", "record"), PackApproval(hash, emptyList(), listOf("listen")), hash).granted)
    }

    @Test
    fun enforcesHandlerCap() {
        val r = GraalPacks.load(noAgent, pack(), mapOf(
            "many.js" to "let ok = 0; for (let i = 0; i < 40; i++) if (events.on('tick', () => 1)) ok++; store.set('ok', ok);",
            "loop.js" to "while (true) {}",
        ))
        assertEquals(ScriptApi.MAX_HANDLERS, r.eventHandlers)
        assertTrue(r.errors.single().startsWith("loop.js"), r.errors.toString())
    }

    @Test
    fun testExposesRegisteredToolsAsMethods() = runBlocking {
        val probe = object : Tool {
            override val name = "probeTool"
            override val description = "test"
            override val parameters = emptyList<ToolParameter>()
            override val isAction = false
            override suspend fun execute(agent: Agent, args: Map<String, Any?>) = "unused"
        }
        ToolRegistry.register(probe)
        try {
            val src = """
                pack.registerTool({ name: "check" }, () => {
                  const r = tools.probeTool({ a: 1 });
                  return [typeof tools.probeTool, typeof tools.nope, typeof tools.run, tools.list().includes("probeTool"), r.ok, r.text].join("|");
                });
            """.trimIndent()
            val r = GraalPacks.load(noAgent, pack(), mapOf("main.js" to src))
            val out = GraalPacks.callTool(noAgent, "testmod", r.tools[0], emptyMap()).text
            assertEquals("function|undefined|function|true|false|error: no agent in this test", out.substringBefore("\n--- log ---"))
        } finally {
            ToolRegistry.unregister("probeTool")
        }
    }
}
