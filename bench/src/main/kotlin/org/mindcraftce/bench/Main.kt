package org.mindcraftce.bench

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val o = try {
        Cli.parse(args.toList())
    } catch (e: UsageException) {
        System.err.println("bench: ${e.message}\n\n${Cli.usage}")
        exitProcess(2)
    }
    if (o.command == "help") {
        println(Cli.usage)
        return
    }
    val repo = repoRoot()
    val code = try {
        when (o.command) {
            "list" -> {
                list(repo, o.target)
                0
            }
            else -> Runner(o, repo).run()
        }
    } catch (e: ScenarioException) {
        System.err.println("bench: ${e.message}")
        2
    } catch (e: IllegalStateException) {
        System.err.println("bench: ${e.message}")
        2
    }
    exitProcess(code)
}

private fun list(repo: Path, suite: String) {
    val root = repo.resolve("bench/scenarios")
    val suites = if (suite.isNotEmpty()) listOf(suite) else root.listDirectoryEntries().filter { it.isDirectory() }.map { it.name }.sorted()
    for (name in suites) {
        println(name)
        for (s in Scenarios.resolve(name, root)) {
            println("  %-22s %-6s %s".format(s.id, s.timeout.toMinutes().toString() + "m", s.title))
        }
    }
}

private fun repoRoot(): Path {
    var dir: Path? = Path.of("").toAbsolutePath()
    while (dir != null) {
        if (dir.resolve("settings.gradle.kts").exists() && dir.resolve("bench").isDirectory()) return dir
        dir = dir.parent
    }
    throw IllegalStateException("run bench from inside the mindcraft-unleashed repository")
}
