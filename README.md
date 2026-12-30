# Mindcraft Unleashed · Control Deck

[**Download preview 1 for Fabric 26.1.2**](https://github.com/MGRAFF2006/mindcraft-unleashed/releases/tag/control-deck-preview.1) · [Screenshots and controls](docs/control-deck/README.md) · [Upstream project](https://github.com/mindcraft-ce/mindcraft-unleashed)

Give a Minecraft player a goal in plain language. The model decides what to do when the plan needs to change. Local routines handle familiar work such as preparing the hotbar, lighting a tunnel and crafting several pieces of equipment at one table.

### Try an iron pickaxe

1. Use a separate Fabric instance with a disposable singleplayer world. Follow the [preview installation steps](https://github.com/MGRAFF2006/mindcraft-unleashed/releases/tag/control-deck-preview.1) for the dependencies. Use one main JAR. This fork shares the upstream mod ID.
2. Before launch, save the [example configuration](docs/control-deck/mindcraft.example.json) as `config/mindcraft.json`. Set `llm.model` to an installed, tool-capable Ollama model and start Ollama. The example disables auto-connect and the HTTP dashboard. **The agent controls your player in any world you join with this instance.** Keep it off multiplayer.
3. Join the test world in survival. Press **F7**, type `Obtain an iron_pickaxe`, choose **Review goal**, then **Run goal**. Watch the inventory and use **Stop** to interrupt. Opening the panel leaves the game running.

The preview uses world scanners and can find buried ore. It can also lose items or die. Reliable food supply, recovery after death and the transition from crafting to enchanting are still open problems.

### How to compare runs

Start each trial with an empty inventory on the same set of fresh seeds. Record the build, model, hardware, difficulty, observation rules and time limit. Check the inventory at each milestone. Count deaths, interventions and model calls, including failed attempts. Report the fraction of trials completed and the time to each milestone. For enchanted equipment, check all nine pieces for enchantments before calling the run complete.

---

## Original Mindcraft Unleashed documentation

The following downloads, hosted services and compatibility tables refer to [Mindcraft CE’s upstream builds](https://github.com/mindcraft-ce/mindcraft-unleashed). The preview above is an independent fork.

<div align="center">

<a href="https://mindcraft-ce.com/blog/mindcraft-unleashed">
  <img src="https://github.com/user-attachments/assets/dcc1bd89-4f00-48b7-b107-11b0e674b712" alt="Mindcraft Unleashed — AI players inside the real Minecraft client" width="100%" />
</a>


<h1>Mindcraft Unleashed</h1>

<p><strong>AI players inside the real Minecraft client.</strong></p>

<p>
  <a href="https://github.com/mindcraft-ce/mindcraft-unleashed/releases/latest"><img src="https://img.shields.io/github/v/release/mindcraft-ce/mindcraft-unleashed?label=release&style=flat-square" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Minecraft-26.1.1%20–%2026.3-2ea043?style=flat-square" alt="Minecraft 26.1.1 to 26.3" />
  <img src="https://img.shields.io/badge/Loaders-Fabric%20%7C%20NeoForge-3b82f6?style=flat-square" alt="Fabric and NeoForge" />
  <img src="https://img.shields.io/badge/Java-25-f59e0b?style=flat-square" alt="Java 25" />
  <a href="LICENSE.txt"><img src="https://img.shields.io/badge/License-MIT-64748b?style=flat-square" alt="MIT License" /></a>
</p>

<p>
  <a href="https://docs.mindcraft-ce.com/unleashed/"><strong>Docs</strong></a> &middot;
  <a href="https://github.com/mindcraft-ce/mindcraft-unleashed/releases/latest"><strong>Downloads</strong></a> &middot;
  <a href="https://mindcraft-ce.com/minecraft"><strong>Play on mc.mindcraft-ce.com</strong></a> &middot;
  <a href="https://mindcraft-ce.com/blog/mindcraft-unleashed"><strong>Release Blog</strong></a> &middot;
  <a href="https://andy.mindcraft-ce.com"><strong>Andy API</strong></a> &middot;
  <a href="https://mindcraft-ce.com/discord"><strong>Discord</strong></a>
</p>

</div>

---

Traditional Minecraft AI bots (including classic [Mindcraft CE](https://github.com/mindcraft-ce/mindcraft-ce)) talk to servers through a reimplemented network protocol, so a bot only understands what that protocol layer knows how to emulate.

**Mindcraft Unleashed** takes the other route: it is a **native Kotlin client mod for Fabric and NeoForge** that runs directly inside the real Minecraft client (Java Edition **26.1.1 – 26.3**). Because the agent lives inside the game itself, it sees what a player sees and can do what a player can — with native **Baritone** pathfinding, on any server, and alongside other mods.

> [!TIP]
> **Want to try it right now with zero setup?** Join **`mc.mindcraft-ce.com`** and link your Mindcraft CE account to get your own survival world with an Unleashed bot running on your Andy account — nothing to install and nothing to pay. [How the server works &rarr;](https://mindcraft-ce.com/minecraft)

<div align="center">
  <img src="docs/control-deck/main.png" alt="Control Deck showing the current goal, recent progress and inventory with sample data" width="100%" />
</div>

---

## Highlights

- **Three-agent architecture (`Brain` / `Task` / `RP`)** — An event-driven **Brain** reads chat and world events, tracks goals, and hands out concrete next steps; a **Task** executor carries out one step at a time using world tools; an **RP** voice renders every outgoing chat message in character so personality stays consistent whatever the Task is doing. Single-loop mode (`behavior.brainEnabled = false`) and optional fast **decision models** (chat triage, instant stop, task-status checks, goal verification) are also built in.
- **End-to-end item acquisition (`obtain`)** — Ask for something big like `obtain diamond_pickaxe` or `obtain netherite_ingot` and the bot plans and runs the entire recipe tree: mining at the right Y level with the right pickaxe tier (crafting it first if needed), smelting with fuel economy, hunting mob drops, farming and replanting crops, bartering with piglins, withdrawing from remembered chests, casting obsidian, and building & entering Nether portals when the target lives in another dimension.
- **Self-preservation alongside tasks** — Reactive survival modes run continuously in parallel: auto-eat, self-defense, lava/danger avoidance, water safety, automatic armor & shield upgrades, plus optional torch placement and item pickup.
- **Private survival assists** — With Helper mode, Brain and fast macros enabled, an active goal lets self-defense counter a lone nearby attacker without chasing it. It checks reach, footing, bystanders and health before swinging. With gear upgrades enabled, the helper can refill a newly emptied hotbar slot from a matching plain stack after an action. During a task, an isolated low-risk retreat can stay in memory without waking the planner.
  Both Brain and Task can call `survivalAssist(feature="combat", action="pause")` for two minutes of retreat-only defense. Choose `refill` to pause slot refills or `quiet` to restore routine alerts. Use `status` to check a pause or `resume` to clear it. These overrides reset with the session and respect the operator’s settings.
- **Survival tasks** — Automatic planning keeps recovery work under your current project. You can still stop it or change goals. On construction tasks, use `build` with a shape, dimensions, material and an explicit origin. Repeat the same request to finish missing cells. The helper checks the footprint and supplies, preserves occupied cells and verifies the result. File imports retain their existing behavior.
- **Before a trip** — The helper can eat, pack a spare pick, check long descents and make a shield at a reachable table with spare materials. It can guard against a lone archer before retreating. It can also store surplus plain diamonds, gold ingots and emeralds in a single chest within four blocks on recognized missions. Only a chest it placed or explicitly tagged as its own qualifies. Tag it again after it reloads. Goal materials and three loose diamonds for a replacement pick stay with the helper.
  The same two-minute pause control accepts `build`, `shield`, `bank`, `trip` and `detour`. Each works independently. A detour tries a clear neighboring landing once if the pathfinder stops just short.
- **Mod support & sandboxed scripting** — Per-mod packs in `mindcraft/mods/<modid>/` teach modded machines, recipes, and knowledge, and the recipe index covers every loaded mod. Add the optional `mindcraft-unleashed-scripting` jar (GraalJS) so bots can run one-off JavaScript (`runScript`) or save reusable tools (`saveSkill`) inside a capability sandbox.
- **First-person vision (GPU or CPU)** — Grabs the real framebuffer in a normal client, or falls back to a purpose-built **CPU voxel raycaster** (`eco`, `standard`, `heavy`) when running headless on GPU-less servers. Feeds vision-capable models on demand (`captureView`) or every turn.
- **Voice chat** — Talk to your bot out loud through **Simple Voice Chat** or **Plasmo Voice** (separate audio stream per speaker, four-stage noise/hallucination filtering, virtual microphone for headless bots) using any OpenAI-compatible STT and TTS endpoints.
- **Live dashboard & in-game HUD** — The in-game HUD shows the current action and goal. **F6** toggles visibility and **F7** opens goal controls and the detailed HUD option. Open the browser dashboard (`http://localhost:8081/`) for conversation and activity history. The dashboard includes BlueMap and JourneyMap views, pause and intervention controls, and live settings editing.
- **Bring any model — or coding agent** — Works with the free [**Andy API**](https://andy.mindcraft-ce.com) (including one-click OAuth sign-in in the dashboard), local runners (**Ollama**, **LM Studio**, **llama.cpp**, **vLLM**), hosted APIs (**OpenAI**, **OpenRouter**, **Anthropic Claude**, **Google Gemini**, **Groq**, **DeepSeek**, **Mistral**, **xAI**, and any OpenAI-compatible endpoint), or local **ACP agent CLIs** (**Claude Code**, **OpenAI Codex CLI**, **Google Antigravity**).

---

## Quick Start

You can run Mindcraft Unleashed in two ways: as a **standalone headless package** (easiest), or as a **client mod** in your own launcher.

### Option 1: Headless Package (Easiest)

Best for running one or more bots without a game window, controlled from your browser or CLI. Each release zip bundles the mod, pinned loader libraries, Baritone, scripting, voice adapters, and [HeadlessMc](https://github.com/headlesshq/headlessmc) for Linux (`x64`/`arm64`), macOS (`x64`/`arm64`), and Windows (`x64`).

1. Download `mindcraft-unleashed-<version>-mc<group>-<os>.zip` from [**GitHub Releases**](https://github.com/mindcraft-ce/mindcraft-unleashed/releases/latest) (verify with `SHA256SUMS.txt` if desired).
2. Extract it and launch the browser setup UI:

```bash
unzip mindcraft-unleashed-0.5.24-mc26.3-linux-x64.zip
cd mindcraft-unleashed-0.5.24-mc26.3-linux-x64
./mindcraft web      # on Windows: mindcraft.cmd web
```

Or run everything from the terminal:

```bash
./mindcraft setup                                        # verifies checksums, Java 25, installs Minecraft & loader
./mindcraft bot add steve --server play.example.org      # omit --server for localhost:25565
./mindcraft bot login steve                              # Microsoft device-code login (one MC account per live bot)
./mindcraft start steve
./mindcraft status
./mindcraft logs steve -f
```

Full CLI & supervisor reference: [**Headless package guide**](https://docs.mindcraft-ce.com/unleashed/headless/).

---

### Option 2: Client Mod (Prism Launcher / Vanilla Launcher)

Best for playing alongside a bot, watching it in first person, or testing in singleplayer/LAN.

#### Requirements

- **Minecraft Java Edition `26.1.1` – `26.3`** and **Java 25**
- **Fabric** (Fabric Loader `>= 0.19.5`, Fabric API, `fabric-language-kotlin >= 1.14.2`) **or NeoForge** (with Kotlin for Forge `6.x`)
- **Baritone API** matching your loader and Minecraft version

Pick the jars matching your Minecraft version from [**GitHub Releases**](https://github.com/mindcraft-ce/mindcraft-unleashed/releases/latest):

| Minecraft | Mod jar | Baritone API | Fabric API | NeoForge |
| :--- | :--- | :--- | :--- | :--- |
| **26.1.1, 26.1.2** | `mindcraft-unleashed-<loader>-*+mc26.1.jar` | `1.18.0` | `0.145.x+26.1.1` / `0.155.x+26.1.2` | `26.1.1.x` / `26.1.2.x` |
| **26.2** | `mindcraft-unleashed-<loader>-*+mc26.2.jar` | `1.19.0` | `0.161.x+26.2` | `26.2.0.x` |
| **26.3** | `mindcraft-unleashed-<loader>-*+mc26.3.jar` | `1.20.0` | `0.163.x+26.3` | `26.3.0.x` |

> [!IMPORTANT]
> Install the **`baritone-api-<loader>`** jar, **not** the "standalone" Baritone build — the standalone build strips the API packages Unleashed compiles against.

#### Install Steps

1. Drop your loader's mod jar and required dependencies into the instance's `mods/` folder:
   - **Fabric:** `mindcraft-unleashed-fabric-*.jar`, Fabric API, `fabric-language-kotlin`, `baritone-api-fabric-<ver>.jar`
   - **NeoForge:** `mindcraft-unleashed-neoforge-*.jar`, Kotlin for Forge, `baritone-api-neoforge-<ver>.jar`
   - **Optional add-ons:**
     - `mindcraft-unleashed-scripting-*.jar` — sandboxed GraalJS scripting (`runScript`, `saveSkill`, mod-pack scripts)
     - `mindcraft-unleashed-voice-svc-*.jar` — Simple Voice Chat adapter (Fabric)
     - `mindcraft-unleashed-voice-plasmo-*.jar` — Plasmo Voice adapter (Fabric)
2. Launch Minecraft once to generate `config/mindcraft.json`.
3. Configure your model endpoint (below) and set `"api": { "enabled": true }` to enable the dashboard.
4. Relaunch, join a world or server, and talk to your bot in chat. Open the dashboard at `http://localhost:8081/` or press **F6** for the in-game HUD.

Full guide: [**Install the mod**](https://docs.mindcraft-ce.com/unleashed/install/).

---

## Configuration

`config/mindcraft.json` is generated on first launch, and changes made in the dashboard's **Settings** panel are saved back live.

```jsonc
{
  "server": { "address": "localhost", "port": 25565, "autoConnect": true, "autoReconnect": true },

  // Main endpoint used by Brain (and fallback for Task and RP).
  // Use "andy" (free Andy API), "openrouter", "openai", "ollama", "lmstudio",
  // "claude", "gemini", "claude-code", "codex", "antigravity", and more.
  "llm": {
    "provider": "andy",
    "model": "auto/mindcraft",
    "apiKey": "env:ANDY_API_KEY",     // optional for Andy API; or sign in via the dashboard
    "nativeToolCalls": true,
    "budget": null                    // optional: { "usdPerDay": 1.0, "tokensPerHour": 400000 }
  },
  "taskLlm": null,                    // optional separate model for Task execution
  "rpLlm": null,                      // optional separate model for RP chat voice

  "api": { "enabled": true, "port": 8081, "bindAddress": "127.0.0.1", "authKey": "" },
  "vision": { "enabled": false },
  "voice": { "enabled": false },
  "decisions": { "enabled": false },
  "behavior": { "brainEnabled": true, "rpAgent": true, "autoEat": true, "selfDefense": true },
  "profile": "default"
}
```

Any config value can reference an environment variable (`"env:OPENROUTER_API_KEY"`, `"env:MC_PORT:-25565"`) or a secret file (`"file:/run/secrets/key"`) so API keys stay out of your config files.

> [!CAUTION]
> - **Dashboard access:** If you change `api.bindAddress` from `127.0.0.1`, always set `api.authKey`.
> - **Web & file tools (`unsafe.*`):** `httpRequest`, `webSearch`, and persistent `workspace` access are **off by default**. Text fetched from the web can carry prompt injections — enable only what a bot needs.

---

## Documentation

Full guides live at [**docs.mindcraft-ce.com/unleashed**](https://docs.mindcraft-ce.com/unleashed/):

| Topic | Guide |
| :--- | :--- |
| Overview & demo videos | [Overview](https://docs.mindcraft-ce.com/unleashed/) |
| Installing in Prism / Vanilla | [Install the mod](https://docs.mindcraft-ce.com/unleashed/install/) |
| Running bots without a window | [Headless package](https://docs.mindcraft-ce.com/unleashed/headless/) |
| `config/mindcraft.json`, env secrets & budgets | [Configuration](https://docs.mindcraft-ce.com/unleashed/configuration/) |
| Providers, multi-model roles, decision models & ACP | [Models and providers](https://docs.mindcraft-ce.com/unleashed/models/) |
| Personality, examples & chattiness | [Bot profiles](https://docs.mindcraft-ce.com/unleashed/profiles/) |
| Brain / Task / RP, `obtain`, modes & memory | [How the agents work](https://docs.mindcraft-ce.com/unleashed/agents/) |
| First-person POV & CPU raycaster | [Vision](https://docs.mindcraft-ce.com/unleashed/vision/) |
| Simple Voice Chat & Plasmo Voice | [Voice](https://docs.mindcraft-ce.com/unleashed/voice/) |
| Mod packs, machines & GraalJS scripting | [Scripting and mod packs](https://docs.mindcraft-ce.com/unleashed/scripting/) |
| Optional HTTP, web search & workspace tools | [Web and file access](https://docs.mindcraft-ce.com/unleashed/unsafe/) |
| Web UI, HUD & REST/SSE API | [Dashboard and API](https://docs.mindcraft-ce.com/unleashed/dashboard/) |
| Multiloader layout, Gradle & scenario runner | [Build from source](https://docs.mindcraft-ce.com/unleashed/building/) |

---

## Building from Source

Requires **JDK 25**. For mod JARs, also install **Node.js 22** and run `npm ci` in the repository root. The dashboard bundles automatically during resource processing. The project uses a multiloader layout where `core/` and `common/` hold the shared Kotlin codebase (compiled against unobfuscated Minecraft 26.x via Architectury Loom), and `fabric/` and `neoforge/` provide thin loader entrypoints. Version targets are pinned in `gradle/versions/<mc>.properties` (default: `26.3`).

```bash
./gradlew :common:compileKotlin          # fast type-check of shared code
./gradlew test                           # unit tests (planner, registry, fuel, geometry...)
./gradlew build                          # Fabric + NeoForge jars for 26.3 + scripting jar
./gradlew build -Pmc=26.1.1              # 26.1 jars (works on 26.1.1 & 26.1.2); likewise -Pmc=26.2
./gradlew :fabric:build                  # Fabric jar only
./gradlew :neoforge:build                # NeoForge jar only
./gradlew :package-cli:dist -Pmc=26.3    # standalone headless package (distAll for every OS)
./gradlew :bench:run --args="smoke --accept-eula"  # in-game YAML scenario runner
```

> [!WARNING]
> Quit Minecraft before running `./gradlew build` if your build is configured to deploy into a local launcher `mods/` directory — replacing a jar under a live JVM corrupts the load.

### Repository Layout

| Module | Role |
| :--- | :--- |
| `core/` | Loader-independent agent runtime, LLM clients, decision models, budgets, and config |
| `common/` | Shared Minecraft client mod (~95% of mod code) + version shims in `common/src/compat/` |
| `fabric/`, `neoforge/` | Thin loader entrypoints and platform bindings |
| `scripting/` | Optional GraalJS capability-sandboxed scripting jar |
| `voice-svc/`, `voice-plasmo/` | Optional Simple Voice Chat and Plasmo Voice adapters |
| `package-cli/`, `headlessmc/` | Standalone headless bundle builder, `mindcraft` CLI, supervisor, and web UI |
| `bench/` | End-to-end YAML scenario runner against a real Minecraft server and client |
| `examples/` | Example mod packs |

---

## Public Testing & Contributing

Unleashed is in **public testing** — some things will still behave unexpectedly as we keep building. When reporting a bug via [GitHub Issues](https://github.com/mindcraft-ce/mindcraft-unleashed/issues) or [Discord](https://mindcraft-ce.com/discord), please include:

1. Your mod, loader, Minecraft, and Baritone versions
2. The model / provider you used
3. What you asked the bot to do
4. The first thing that went wrong (plus logs or session export if available)

---

## Links & License

- **Website:** [mindcraft-ce.com](https://mindcraft-ce.com)
- **Public Server:** `mc.mindcraft-ce.com` ([info](https://mindcraft-ce.com/minecraft))
- **Andy API:** [andy.mindcraft-ce.com](https://andy.mindcraft-ce.com)
- **Open Models:** [huggingface.co/Mindcraft-CE](https://huggingface.co/Mindcraft-CE)
- **Discord:** [mindcraft-ce.com/discord](https://mindcraft-ce.com/discord)

Released under the **MIT License** — see [LICENSE.txt](LICENSE.txt).
