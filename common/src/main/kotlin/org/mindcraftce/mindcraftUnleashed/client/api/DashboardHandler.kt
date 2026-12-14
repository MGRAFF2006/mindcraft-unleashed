package org.mindcraftce.mindcraftUnleashed.client.api

import com.sun.net.httpserver.HttpServer
import org.slf4j.LoggerFactory

object DashboardHandler {
    private val logger = LoggerFactory.getLogger("MindcraftDashboard")

    fun register(server: HttpServer) {
        val html = asset("index.html") ?: "<html><body><h1>Dashboard not found</h1></body></html>".toByteArray()
        val css = asset("panel.css")

        server.createContext("/") { ex ->
            val (type, bytes) = when (ex.requestURI.path) {
                "/", "/index.html" -> "text/html; charset=utf-8" to html
                "/panel.css" -> "text/css; charset=utf-8" to css
                else -> "" to null
            }
            if (bytes == null) {
                ex.sendResponseHeaders(404, -1)
                ex.responseBody.close()
                return@createContext
            }
            ex.responseHeaders.add("Content-Type", type)
            ex.responseHeaders.add("Cache-Control", "no-cache")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
    }

    private fun asset(name: String): ByteArray? = try {
        javaClass.classLoader.getResourceAsStream("assets/mindcraft-unleashed/dashboard/$name")?.use { it.readAllBytes() }
    } catch (e: Exception) {
        logger.error("Failed to load dashboard asset {}", name, e)
        null
    }
}
