package org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.config.HttpAccessConfig
import org.mindcraftce.mindcraftUnleashed.client.config.WebSearchConfig
import org.mindcraftce.mindcraftUnleashed.client.config.WorkspaceConfig
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText

class WebAccessTest {
    private val servers = mutableListOf<HttpServer>()

    @AfterEach
    fun stop() = servers.forEach { it.stop(0) }

    private fun serve(routes: Map<String, (HttpExchange) -> Unit>): String {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        routes.forEach { (path, h) ->
            s.createContext(path) { ex ->
                h(ex)
                ex.close()
            }
        }
        s.start()
        servers += s
        return "http://127.0.0.1:${s.address.port}"
    }

    private fun reply(ex: HttpExchange, code: Int, type: String, body: String) {
        val b = body.toByteArray()
        ex.responseHeaders.add("Content-Type", type)
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.write(b)
    }

    private val public: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByAddress(it, byteArrayOf(93, 184.toByte(), 216.toByte(), 34))) }

    @Test
    fun blocksPrivateNetworksByDefault() {
        val cfg = HttpAccessConfig(enabled = true)
        assertTrue(WebAccess.problem(URI("http://127.0.0.1/"), cfg)!!.contains("local network"))
        assertTrue(WebAccess.problem(URI("http://router/"), cfg) { arrayOf(InetAddress.getByAddress("router", byteArrayOf(192.toByte(), 168.toByte(), 1, 1))) }!!.contains("192.168.1.1"))
        assertTrue(WebAccess.problem(URI("http://x/"), cfg) { arrayOf(InetAddress.getByAddress("x", byteArrayOf(100, 100, 1, 1))) }!!.contains("local network"))
        assertNull(WebAccess.problem(URI("https://minecraft.wiki/w/Stone"), cfg, public))
        assertTrue(WebAccess.problem(URI("file:///etc/passwd"), cfg)!!.contains("http"))
        val listed = cfg.copy(allowHosts = listOf("minecraft.wiki"))
        assertNull(WebAccess.problem(URI("https://en.minecraft.wiki/x"), listed, public))
        assertTrue(WebAccess.problem(URI("https://evil.example/x"), listed, public)!!.contains("allowHosts"))
        assertNull(WebAccess.problem(URI("http://127.0.0.1/"), cfg.copy(allowPrivateNetwork = true)))
    }

    @Test
    fun fetchesTextTruncatesLargeResponses() {
        val base = serve(mapOf(
            "/page" to { ex -> reply(ex, 200, "text/html", "<html><head><title>t</title><script>evil()</script></head><body><h1>Stone</h1><p>Mined with a&nbsp;pickaxe.</p></body></html>") },
            "/big" to { ex -> reply(ex, 200, "text/plain", "x".repeat(5000)) },
            "/hop" to { ex ->
                ex.responseHeaders.add("Location", "/page")
                ex.sendResponseHeaders(302, -1)
            },
        ))
        val cfg = HttpAccessConfig(enabled = true, allowPrivateNetwork = true)
        val page = WebAccess.fetch("$base/hop", "GET", emptyMap(), null, cfg, 100_000)
        assertEquals(200, page.status)
        assertTrue(page.url.endsWith("/page"))
        val text = WebAccess.htmlToText(page.body)
        assertEquals("Stone\nMined with a pickaxe.", text)
        assertFalse("evil" in text)
        val big = WebAccess.fetch("$base/big", "GET", emptyMap(), null, cfg, 1000)
        assertTrue(big.truncated)
        assertEquals(1000, big.body.length)
        assertThrows<WebAccess.Blocked> { WebAccess.fetch("$base/page", "GET", emptyMap(), null, cfg.copy(allowPrivateNetwork = false), 1000) }
    }

    @Test
    fun parsesSearxngResults() {
        val base = serve(mapOf(
            "/search" to { ex ->
                val q = ex.requestURI.rawQuery
                if ("format=json" !in q) reply(ex, 400, "text/plain", "no format")
                else if ("q=blocked" in q) reply(ex, 403, "text/plain", "Forbidden")
                else reply(ex, 200, "application/json", """{"results": [{"title": "Stone <b>wiki</b>", "url": "https://minecraft.wiki/w/Stone", "content": "A common block."},
                    {"title": "no url"}]}""")
            },
        ))
        val cfg = WebSearchConfig(enabled = true, provider = "searxng", url = "$base/")
        val hits = WebAccess.search("stone block", 5, cfg)
        assertEquals(1, hits.size)
        assertEquals("Stone wiki", hits[0].title)
        assertEquals("A common block.", hits[0].snippet)
        assertTrue(assertThrows<WebAccess.Blocked> { WebAccess.search("blocked", 5, cfg) }.message!!.contains("search.formats"))
        assertTrue(assertThrows<WebAccess.Blocked> { WebAccess.search("x", 5, WebSearchConfig(enabled = true, provider = "brave")) }.message!!.contains("apiKey"))
    }
}

class WorkspaceTest {
    @TempDir lateinit var tmp: Path

    private fun ws(cfg: WorkspaceConfig = WorkspaceConfig(enabled = true)) = Workspace(tmp.resolve("ws"), cfg)

    @Test
    fun initializesGlobal() {
        val w = ws()
        val global = w.space("global", null)
        val server = w.space("server", "play.example.org")
        assertEquals(tmp.resolve("ws/global"), global)
        assertEquals(tmp.resolve("ws/servers/play.example.org"), server)
        assertTrue(server.resolve("memory.md").readText().startsWith("# Memory"))
        assertTrue("play.example.org" in server.resolve("memory.md").readText())
        assertThrows<Workspace.Refused> { w.space("server", null) }
    }

    @Test
    fun pathsStayInsideTheirSpace() {
        val w = ws()
        val s = w.space("global", null)
        assertEquals(s.resolve("notes/a.md"), w.resolve(s, "notes/a.md"))
        assertEquals(s.resolve("a.md"), w.resolve(s, "/a.md"))
        assertThrows<Workspace.Refused> { w.resolve(s, "../servers/x/memory.md") }
        assertThrows<Workspace.Refused> { w.resolve(s, "notes/../../x") }
        val outside = tmp.resolve("outside").createDirectories()
        runCatching { Files.createSymbolicLink(s.resolve("link"), outside) }.onSuccess {
            assertThrows<Workspace.Refused> { w.resolve(s, "link/secret.txt") }
        }
    }

    @Test
    fun enforcesPerFile() {
        val w = ws(WorkspaceConfig(enabled = true, maxFileKb = 1, maxTotalMb = 1))
        val s = w.space("global", null)
        w.write(s.resolve("a.txt"), "x".repeat(900), append = false)
        assertThrows<Workspace.Refused> { w.write(s.resolve("a.txt"), "x".repeat(200), append = true) }
        assertThrows<Workspace.Refused> { w.write(s.resolve("b.txt"), "x".repeat(2000), append = false) }
        w.write(s.resolve("a.txt"), "short", append = false)
        assertEquals("short", s.resolve("a.txt").readText())
    }

    @Test
    fun derivesServerKeysFromHost() {
        assertEquals("play.example.org", Workspace.serverKey("play.example.org", null))
        assertEquals("play.example.org_25570", Workspace.serverKey("play.example.org:25570", null))
        assertEquals("lan-localhost", Workspace.serverKey("localhost:55916", null))
        assertEquals("lan-192.168.1.20", Workspace.serverKey("192.168.1.20:41234", null))
        assertEquals("world-My_World", Workspace.serverKey(null, "My World"))
        assertNull(Workspace.serverKey(null, null))
    }
}
