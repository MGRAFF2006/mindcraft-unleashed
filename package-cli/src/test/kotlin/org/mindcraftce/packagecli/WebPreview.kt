package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

// manual ui preview: WEB_PREVIEW_PORT=8790 ./gradlew :package-cli:test --tests '*WebPreview*'
@EnabledIfEnvironmentVariable(named = "WEB_PREVIEW_PORT", matches = "\\d+")
class WebPreview {
    @Test
    fun serve() {
        val layout = Layout(Files.createTempDirectory("mindcraft-web-preview"))
        val pack = layout.pack
        pack.resolve("mods").createDirectories()
        pack.resolve("defaults/profiles").createDirectories()
        pack.resolve("mods/mindcraft-unleashed-fabric-1.0.jar").writeText("mod")
        Files.copy(Path.of(System.getProperty("repo.root"), "package-cli/src/package/defaults/mindcraft.json"), pack.resolve("defaults/mindcraft.json"))
        pack.resolve("defaults/profiles/default.json").writeText("""{"name": "env:MINDCRAFT_BOT_NAME:-Bot", "personality": "A friendly, practical Minecraft player.", "chattiness": "normal"}""")
        pack.resolve("defaults/options.txt").writeText("pauseOnLostFocus:false\n")
        val manifest = Manifest.build(pack, "1.0-SNAPSHOT", "26.3", "26.3", mapOf(
            "fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods"),
            "neoforge" to Manifest.Loader("26.3.0.101", "0.101", "mods"),
        ))
        writeAtomically(layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(), manifest))
        if (System.getenv("WEB_PREVIEW_FRESH") == null) {
            layout.saveState(PackageState(javaHome = System.getProperty("java.home"), installed = mapOf("fabric" to "fabric 26.3 0.19.5")))
        }
        val hmc = FakeHmc(layout)
        val spawn = FakeSpawn(layout)
        val commands = { out: (String) -> Unit -> Commands(layout, out, { true }, hmc, spawn::spawn) }
        if (System.getenv("WEB_PREVIEW_FRESH") == null) {
            commands {}.botAdd("steve", "fabric", "localhost:25565", "127.0.0.1", 18_181, "3G", false)
            hmc.account = "SteveMC"
            layout.bot("steve").saveMeta(layout.bot("steve").meta().copy(account = "SteveMC"))
            commands {}.botAdd("alex", "fabric", "play.example.org:25570", "127.0.0.1", 18_182, "4G", false)
            ConfigEdit(layout, layout.bot("alex")).apply(
                PkgJson.parseToJsonElement(
                    """{"set": {"llm.provider": "claude-code", "llm.nativeToolCalls": false, "voice.enabled": true, "voice.stt.model": "whisper-1"}}"""
                ) as JsonObject
            )
        }
        System.getenv("WEB_PREVIEW_DEEP")?.let { jar ->
            runCatching { commands {}.researchAdd("neoforge", "2G") }
            ModLibrary(layout).addJar(Path.of(jar), Path.of(jar).fileName.toString(), "neoforge")
            val known = System.getenv("WEB_PREVIEW_KNOWLEDGE")?.let { Path.of(it) } ?: Path.of(System.getProperty("repo.root"), "build/mod-knowledge")
            if (Files.isDirectory(known)) {
                Files.walk(known).use { stream ->
                    stream.forEach { file ->
                        val dest = layout.library.resolve(known.relativize(file).toString())
                        if (Files.isDirectory(file)) {
                            dest.createDirectories()
                        } else {
                            dest.parent.createDirectories()
                            Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
            }
        }
        val port = System.getenv("WEB_PREVIEW_PORT").toInt()
        val server = WebServer(layout, "127.0.0.1", port, null, commands = { commands(it) }).start()
        println("web preview on http://127.0.0.1:$port/ (package ${layout.home})")
        Thread.sleep((System.getenv("WEB_PREVIEW_MINUTES")?.toLongOrNull() ?: 30) * 60_000)
        server.close()
    }
}
