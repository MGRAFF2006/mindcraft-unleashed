package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.net.URLClassLoader

class ScriptEngineWithoutGraalTest {
    private val graalJar = Regex("""[/\\\\]org\.graalvm\.[^/\\\\]+[/\\\\]""")

    private fun withoutGraal(): URLClassLoader {
        val entries = System.getProperty("java.class.path").split(File.pathSeparator).filterNot { graalJar.containsMatchIn(it) }
        return URLClassLoader(entries.map { File(it).toURI().toURL() }.toTypedArray(), ClassLoader.getPlatformClassLoader())
    }

    @Test
    fun linksWithoutGraalJS() {
        withoutGraal().use { loader ->
            assertThrows<ClassNotFoundException> { Class.forName("org.graalvm.polyglot.Context", false, loader) }
            val engine = Class.forName(ScriptEngine::class.java.name, true, loader)
            val companion = engine.getField("Companion").get(null)
            val onClasspath = companion.javaClass.declaredMethods.single { it.name.startsWith("graalOnClasspath") }
            assertFalse(onClasspath.invoke(companion, loader) as Boolean)
            assertTrue((engine.getField("NOT_INSTALLED").get(null) as String).startsWith("Scripting not installed"))
            assertThrows<NoClassDefFoundError> { Class.forName(GraalScripts::class.java.name, true, loader) }
        }
    }

    @Test
    fun detectsGraalJSOnTestClasspath() {
        assertTrue(ScriptEngine.graalOnClasspath(javaClass.classLoader))
        assertEquals("mindcraft-unleashed-scripting", ScriptEngine.SCRIPTING_JAR)
    }
}
