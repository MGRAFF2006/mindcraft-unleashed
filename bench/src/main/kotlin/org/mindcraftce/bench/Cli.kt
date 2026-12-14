package org.mindcraftce.bench

import java.nio.file.Path

class UsageException(message: String) : Exception(message)

data class Options(
    val command: String = "run",
    val target: String = "",
    val mc: String = "26.3",
    val client: String = "prism",
    val instance: String = "26.3",
    val prismDir: Path = Path.of(System.getProperty("user.home"), ".local", "share", "PrismLauncher"),
    val loader: String = "fabric",
    val models: List<String> = emptyList(),
    val repeat: Int? = null,
    val accept: Boolean = false,
    val acceptFailures: Boolean = false,
    val acceptEula: Boolean = false,
    val budgetUsd: Double? = null,
    val serverPort: Int = 25565,
    val deploy: Boolean = true,
    val hmc: Path? = null,
    val provider: String = "openrouter",
    val apiKeyEnv: String = "OPENROUTER_API_KEY",
    val only: Set<String> = emptySet(),
    val parallel: Int = 1,
    val restartClient: Boolean = false,
    val fakeLlm: Path? = null,
    val recordLlm: Boolean = false,
    val mods: Path? = null,
)

object Cli {
    val usage = """
        Usage: bench [run] <suite|scenario.yaml> [options]
               bench list [suite]

          --mc <version>          Minecraft version (default 26.3)
          --client prism|headlessmc
                                  prism: a PrismLauncher instance with your account (default)
                                  headlessmc: offline headless client, CI only (needs CI=true)
          --loader fabric|neoforge
                                  mod loader (default fabric; prism needs an instance of that loader)
          --instance <name>       Prism instance (default 26.3)
          --prism-dir <path>      PrismLauncher data dir (default ~/.local/share/PrismLauncher)
          --model <id[,id]>       LLM model(s); several run the suite once per model, one table each
                                  (default: the client's configured one)
          --repeat <n>            attempts per scenario (overrides each scenario's repeat)
          --only <id,id>          run only these scenario ids
          --budget-usd <usd>      stop the run once LLM spend reaches this
          --accept                write this run as bench/baselines/<suite>.json (only if all passed)
          --accept-failures       with --accept: write the baseline even when attempts failed
          --accept-eula           accept the Minecraft EULA for the bench server
          --server-port <port>    server port (default 25565)
          --no-deploy             prism: do not build and copy the mod into the instance
          --restart-client        start a fresh client per attempt instead of POST /api/reset
          --parallel <n>          headlessmc: n servers and clients side by side (bot1..botN)
          --fake-llm <file>       replay a recorded LLM transcript instead of calling a model
          --record-llm            record every LLM reply to <attempt>/llm-transcript.jsonl
          --mods <dir>            headlessmc + neoforge: these mod jars go into the client and a
                                  NeoForge server (installed from the neoforge_version of -Pmc)
          --hmc <path>            headlessmc: launcher binary instead of the pinned download
          --provider <id>         headlessmc: LLM provider (default openrouter)
          --api-key-env <NAME>    headlessmc: env var holding the LLM key (default OPENROUTER_API_KEY)
    """.trimIndent()

    fun parse(args: List<String>): Options {
        var o = Options()
        val positional = mutableListOf<String>()
        val it = args.iterator()
        fun value(flag: String): String = if (it.hasNext()) it.next() else throw UsageException("$flag needs a value")
        while (it.hasNext()) {
            when (val a = it.next()) {
                "--mc" -> o = o.copy(mc = value(a))
                "--client" -> {
                    val c = value(a)
                    if (c !in setOf("prism", "headlessmc")) throw UsageException("--client must be prism or headlessmc")
                    o = o.copy(client = c)
                }
                "--instance" -> o = o.copy(instance = value(a))
                "--prism-dir" -> o = o.copy(prismDir = Path.of(value(a)))
                "--model" -> o = o.copy(models = value(a).split(',').map(String::trim).filter(String::isNotEmpty).distinct())
                "--loader" -> {
                    val l = value(a)
                    if (l !in HeadlessMcClient.loaders) throw UsageException("--loader must be fabric or neoforge")
                    o = o.copy(loader = l)
                }
                "--accept-failures" -> o = o.copy(acceptFailures = true)
                "--restart-client" -> o = o.copy(restartClient = true)
                "--parallel" -> {
                    val n = value(a).toIntOrNull()?.takeIf { it in 1..16 }
                        ?: throw UsageException("--parallel must be a number from 1 to 16")
                    o = o.copy(parallel = n)
                }
                "--fake-llm" -> o = o.copy(fakeLlm = Path.of(value(a)))
                "--record-llm" -> o = o.copy(recordLlm = true)
                "--mods" -> o = o.copy(mods = Path.of(value(a)))
                "--repeat" -> {
                    val n = value(a).toIntOrNull()?.takeIf { it > 0 }
                        ?: throw UsageException("--repeat must be a positive number")
                    o = o.copy(repeat = n)
                }
                "--only" -> o = o.copy(only = value(a).split(',').map(String::trim).filter(String::isNotEmpty).toSet())
                "--budget-usd" -> {
                    val n = value(a).toDoubleOrNull()?.takeIf { it > 0 }
                        ?: throw UsageException("--budget-usd must be a positive number")
                    o = o.copy(budgetUsd = n)
                }
                "--accept" -> o = o.copy(accept = true)
                "--accept-eula" -> o = o.copy(acceptEula = true)
                "--server-port" -> {
                    val port = value(a).toIntOrNull()
                        ?: throw UsageException("--server-port must be a number")
                    o = o.copy(serverPort = port)
                }
                "--no-deploy" -> o = o.copy(deploy = false)
                "--hmc" -> o = o.copy(hmc = Path.of(value(a)))
                "--provider" -> o = o.copy(provider = value(a))
                "--api-key-env" -> o = o.copy(apiKeyEnv = value(a))
                "-h", "--help" -> o = o.copy(command = "help")
                else -> if (a.startsWith("--")) throw UsageException("unknown option $a") else positional += a
            }
        }
        if (o.command == "help") return o
        if (positional.firstOrNull() in setOf("run", "list")) o = o.copy(command = positional.removeAt(0))
        if (positional.size > 1) throw UsageException("expected one suite or scenario, got ${positional.joinToString()}")
        o = o.copy(target = positional.firstOrNull() ?: "")
        if (o.command == "run" && o.target.isEmpty()) throw UsageException("missing suite or scenario file")
        if (o.parallel > 1 && o.client != "headlessmc") throw UsageException("--parallel requires --client headlessmc")
        if (o.accept && o.models.size > 1) throw UsageException("--accept supports only one model at a time")
        if (o.acceptFailures && !o.accept) throw UsageException("--accept-failures requires --accept")
        if (o.fakeLlm != null && o.recordLlm) throw UsageException("--fake-llm cannot be combined with --record-llm")
        if (o.mods != null && (o.client != "headlessmc" || o.loader != "neoforge")) {
            throw UsageException("--mods requires --client headlessmc --loader neoforge")
        }
        if (o.fakeLlm != null && o.models.isNotEmpty()) throw UsageException("--model cannot be used with --fake-llm")
        return o
    }
}
