# Control Deck

Join a world with the Mindcraft client enabled. The compact HUD shows the action, its elapsed time and the current goal in the top left. Press **F7** and use the HUD selector for **Detailed** diagnostics or **Hidden**. **F6** hides and restores the last visible style. The display starts in **Compact** each time you launch Minecraft.

Press **F7** to see the goal and current action, type a private instruction, choose **Review goal**, then **Run goal**. Editing it requires another review. The screen also offers **Stop** and **Refresh worker**. E opens inventory. You can rebind keys in Minecraft's controls. The game continues while the panel is open.

### Player habits

In private singleplayer survival with Helper mode, the coordinator and fast macros enabled, press **F7 → Player habits**. The switch starts on for each connection. Turn it off to suspend automatic trail lighting, torch preparation for equipment runs, travel hotbar setup, hotbar refills and jumps for critical hits together. Eating, ground defense, emergency responses and your individual behavior settings stay independent.

During close defense the helper swings as soon as its weapon is charged. Against a lone, unarmed adult zombie, husk or zombie villager it can jump during the next sword or axe cooldown to land a falling hit. It needs good health, food, stable footing and clear space overhead. It never chases for a critical. A “critical attempt” in the session log means the helper swung while falling. Damage still depends on the game.

With **Behavior → Torch placing** and block placement enabled, the client can use a plain torch in light below 7 during dedicated travel, exploration and mining actions or in quiet gaps on an active task. Nested work in obtain and build actions is excluded. It saves torches for goals that mention them and skips a backpack transfer when the hotbar is full. It checks for a safe floor, waits at least six blocks between attempts and restores the selected slot. It yields to open menus, combat and item use. Bring torches. The diamond routine can also craft a batch from spare fuel and sticks. The switch itself never asks a model for a decision.

### Night safety

An exposed, poorly equipped Helper can take cover while the model is planning. This requires an active private survival goal, fast macros, night safety and permission to place and break blocks. The pathfinder must be able to break out in the morning. It waits for idle hands and clear ground away from nearby hostiles. A bed or known shelter gets priority. Before interrupting the worker, the Helper checks that it already has enough common blocks in the hotbar or backpack to finish the enclosure. On dry soil it can dig a short shelter and seal the roof. Fair play disables this automatic dig. Emergency responses take priority over construction.

During automatic retreats, short sprints check for room to pass, landing height and nearby enemies. A safe level route is preferred. The pathfinder still handles longer routes. The session log records retreats and night cover attempts.

### Fair play

In private singleplayer survival Helper mode, use **F7 → Fair play** between jobs. The switch is independent of Player habits and starts off on each connection. Turn it on before giving the goal so the worker starts with fresh observations. If you switch out of Helper or open the world to LAN, finish or stop the task and switch Fair play off to resume ordinary mining.

The player looks around from eye height, sampling the first block hit in each direction out to 32 blocks. This approximates turning to look around. It can miss small or distant objects. Searches, scans, automatic observations, fluid discovery and targeting use sight. The worker keeps separate automatic observations for this session. It can still use existing named waypoints, instructions and past conversations. The dashboard maps remain available to the human operator.

Mining looks for visible faces and checks again after digging. Near a suitable ore depth it can open a two-block-high branch up to 16 blocks long in the current direction. On the automatic route a small vein counts toward the next request. After a full empty tunnel the routine can try up to two more stretches before handing back. For a blocked branch, move sideways and face along a new line. The route uses iron near Y=16, diamonds near Y=-58 and lapis near Y=0. Bring food and a spare pick. On the surface, **explore** can look for trees, shore plants or animals along a route.

Baritone still uses terrain for movement, and safety checks can veto digging beside a hazard. The automatic mine and farm scanners are excluded. Use **mine** on visible mature crops and replant manually. Area tilling skips automatic irrigation. Model vision uses a filtered raycast even when the dashboard shows screenshots. The Java bridge for pack actions is unavailable while Fair play is enabled. This mode limits bot discovery and does not change Minecraft’s rendering, server rules or other mods.

### Dashboard

For discussion, open the configured dashboard URL in a modern browser. All dashboard scripts, icons and styles ship with the mod. Keep the API bound to loopback. The server starts on world join and closes on disconnect. The dashboard reconnects automatically. When the running build changes, the tab reloads after you finish any open review or settings dialog. The top-right menu shows the loaded build, earlier plans, behavior, session tools and settings.

![Current goal, recent progress and inventory with sample data](main.png)

## From a question to a goal

1. **Discuss** (Enter) asks the configured Brain model a question. Shift+Enter adds a line. The model receives recent complete turns, your question and a short snapshot of the goal, current task, health, inventory and equipment. Discussion has no tools and cannot start work. Hosted providers receive this content.
2. **Review goal** opens an editable draft from your input or a reply. Include any constraints that matter. **Run goal** sends just that reviewed text to the coordinator. It pauses other active goals. Running the same goal again resumes its saved progress. The player's own speech follows its configuration.
3. The dashboard shows the goal, current milestone and up to four recent progress notes, newest first. During a conversation, choose **Details** to expand the latest update. In helper mode a complex milestone can get a fresh advisory plan before the worker starts. The coordinator can also ask about a blocker with `planStep` or look up recipe chains with `planObtain`. In private survival with fast macros, the helper can consult `planStep` once per idle or end-of-task decision. Player requests can still explore multiple steps. Advice cannot call tools or change the assignment. The worker chooses its actions and checks results.

### Reading goal progress

For a full enchanted set, **held** counts distinct matching pieces in the inventory, including worn armor and the offhand. **Enchanted & ready** counts enchanted armor in the correct slots and enchanted tools in the inventory or offhand. Two helmets still count as one piece. Activity history keeps the earlier crafting and pickup records.

In private singleplayer survival Helper mode the bot checks inventory again after respawn. If it lost a required item, the affected step fails until the player recovers or replaces it. The unfinished main goal stays active. The most recent completed item goal in this session can also fail without restarting the task. Items stored before death are outside the carried count. The check uses the observed loss, so it leaves past crafting and travel milestones alone.

### Recovering dropped items

In private singleplayer survival, Helper mode can recover items without waiting for the model. This needs an active goal, auto-respawn, the coordinator and fast macros. For a safe return the player approaches the recorded site and checks for visible drops. A mob death or nighttime return requires a held stone-or-better sword or axe and either an equipped shield or eight armor points. Deep returns also require a stone-or-better pickaxe.

Keep a spare kit in a visible single chest within four blocks of respawn. Open it with the container tool and mark it as your own. The same loaded chest must still have that explicit confirmation. Being near home is insufficient. The player needs a free hotbar slot to take inexpensive spare gear. It leaves crafting materials in the chest. If gear is missing it asks the coordinator to prepare locally before attempting a return. Movement or interaction input interrupts the trip. A second death during recovery, a repeat death in the area, a dimension change or a lethal site such as lava stops the automatic trip. The five-minute window is an estimate. A missing drop is never assumed to be back in inventory.

### Planning the next recipe

In private survival Helper mode with the coordinator and fast macros enabled, the coordinator can queue one recipe when assigning work on a supported survival route. For example, it can assign iron mining with `then="smelt 24 raw_iron"`. Once the worker reports success, the game checks for 24 **new** raw iron, the same player and goal, safe conditions and inventory space. If the check passes, the normal smelting tool runs immediately and the routine checks both the ore consumed and the ingots gained. No extra inference runs to approve the recipe. A failed check sends the decision back to the coordinator.

Other choices are crafting a furnace or a stone, iron or diamond pickaxe. The queue is optional and lasts for one assignment. Corrections, failures and stopping discard it. It cannot queue arbitrary commands. The automatic equipment route can also pass one command checkpoint after progress, with the same safety checks and another inventory review. The session log records accepted handoffs as `prepared (no Brain call)`.

### Faster survival tasks

With `behavior.fastMacros` enabled, **Run goal** in singleplayer survival can start an inventory-driven routine in helper mode in the Overworld. Try `Obtain an iron_pickaxe`, `Get 3 diamonds` or `Obtain full enchanted diamond equipment in survival`. These routines use the same tools and dashboard controls as the worker. They check the result after every action. Additional constraints, unfamiliar goals and multiplayer go through the coordinator.

For the full set, the routine works through pickaxe upgrades, diamond mining and crafting. While mining diamonds it can request one optional suggestion for the next milestone. It equips armor and can enchant when a table, lapis and levels are available. When the table ingredients are missing, the worker gets the shopping list directly and can choose a safe order. Danger, failed actions and uncertain prerequisites still go back to the coordinator. In private singleplayer with fast macros, a single local Gemma worker with model selection off skips the extra advisory call when the coordinator already provided both a briefing and an approach. Only verified enchanted equipment counts toward the goal. **Stop** interrupts the current action and cancels pending advice.

For the full set, once the pickaxe is ready and the player carries a crafting table, the route budgets diamonds for up to four upcoming pieces. Each mining request is capped at eight diamonds. When several pieces are affordable it prepares sticks, opens one table, and checks each result against both the client and the integrated server. Only a table placed for this batch is eligible for recovery. A pre-existing table stays put. If interrupted or out of space the player may leave its own table standing.

This shortcut uses one **obtain** call listing the pieces, for example `item="diamond_helmet,diamond_boots", count=2`. Each name must be distinct and the count must match the list. It applies only to the full diamond equipment goal in private survival Helper mode with fast macros. A single item request never adds other pieces.

![Reviewing a proposed goal with sample data](handoff.png)

Each browser origin and profile keeps one local conversation per save or server. Anyone with access to that browser profile can read it. Clearing site data removes it. Older plans remain available as archives and stay out of new discussion context. The game stores goals and memory separately in `mindcraft/worlds/<world>/bot-state.json`. Back up this directory before changing versions. An older shared `mindcraft/bot-state.json` has no world identity and is left untouched. A server address identifies a single world for this purpose, including servers that route players between multiple maps.

Planning shares the gameplay model budget. A discussion request can include up to 31 messages and 32,000 characters, with up to 2,048 output tokens. ACP and replay are unavailable for planning. Discussion has priority over optional advice, which is limited to 160 tokens and a 45-second provider timeout. The worker can proceed if the planner is busy or unavailable. Cancellation cannot recall data already sent to a provider.

## Player controls

**Pause** requests review before the next tool call. **Run once** approves only the displayed call. **Resume** permits the current action and subsequent calls. **Stop** interrupts the task and self-prompting, including pending approval, and pauses the goal. Survival behaviors have separate switches. **Menu → Session → Refresh worker** trims working context at the next safe model request. Automatic refresh also limits long runs. The worker keeps the assignment, steering and recent outcomes. Refresh leaves goals, the world and the conversation intact.

**Player** shows inventory, location and tasks. **Activity** shows tool calls and diagnostics. On narrow screens, open Player, World or Activity from the top-right menu. Pause and Stop stay in the top bar. [Phone example](phoneplan.png)

## World map

**World** opens BlueMap when available. Choose JourneyMap for a surface view. The two map buttons show which options are available for this world. Inventory stays under **Player**.

### Singleplayer

The local 3D view uses [BlueMap](https://bluemap.bluecolored.de/wiki/getting-started/Installation.html) inside Minecraft's integrated server. Tested with BlueMap 5.30 for Fabric on Minecraft 26.1.2. The map needs WebGL 2 and a browser on the same machine as the game.

1. Install the matching BlueMap mod. Follow its resource setup instructions. Before opening a world, configure the built-in server in `config/bluemap/webserver.conf` with `ip: "127.0.0.1"`, `port: 8100` and `enabled: true`. The map has no login. Keep it on loopback.
2. Copy [mindcraft.js](../../dashboard/mindcraft.js) into `bluemap/web/` and add `"mindcraft.js"` to the `scripts` list in `config/bluemap/webapp.conf`. Keep live player markers enabled. One render thread in `core.conf` limits the initial render load on laptops.
3. Restart the game and join the save. Open the deck over HTTP on localhost or 127.0.0.1. The deck asks BlueMap for the current level's map ID. Drag to explore and choose **Follow player** to return. Switch between 2D and 3D, change the lighting, or open the BlueMap menu from the top right. Use the arrow above the zoom buttons to face north. These controls need the current copy of `mindcraft.js`. Standalone BlueMap keeps its own controls. If the viewer does not respond within 15 seconds, the deck falls back. Select **BlueMap** to retry.

While following in perspective view, the player can outrun BlueMap’s renderer. If the tile under the player is missing and JourneyMap has mapped that spot, the deck temporarily shows JourneyMap. It returns to the same 3D camera when the tile arrives. Pan or zoom on JourneyMap to stay there, or select **BlueMap** to keep watching the render.

### Multiplayer

Use **Link BlueMap** in World and paste the server's published HTTPS map link, including the map ID after `#`. The browser remembers the site for this server and dimension and strips BlueMap camera coordinates. Only link sites you trust. The site receives a normal browser visit, without your dashboard token or position. For compatible BlueMap 5 sites that allow anonymous cross-origin access to their web app and map data, the deck loads the controls in a sandboxed frame. No browser extension is needed. The site supplies its own player markers. The deck sends only camera commands to this frame. If the site does not share its files or terrain fails to load, the deck embeds the original site with its native controls. If it blocks embedding, choose **Open server map** or switch views. **Edit BlueMap link** lets you remove it.

### Client map

Install [JourneyMap](https://modrinth.com/mod/journeymap) for your client version to use its full-screen map (J by default) and surface tiles in **World**. The optional integration targets JourneyMap 6 and needs no server mod, Web Map add-on or second port. It uses areas mapped by this client and respects JourneyMap's surface mapping permission. Drag to pan, zoom with the controls or choose **Follow player**. If tiles are still filling in, select JourneyMap again to retry. Follow the server's rules for client mods and automation.

## Build and install

Use JDK 25, Node.js 22 and npm. From the repository root run

```sh
npm ci
./gradlew -Pmc=26.1.2 :fabric:jar -x copyToMods
```

The exclusion disables the upstream Gradle task that copies JARs into a launcher profile. The main JAR is under `fabric/build/libs/`. This target uses the upstream 0.5.24 mod ID and version with the 26.1 compatibility group. Fabric metadata declares Minecraft 26.1.1–26.1.2, Fabric Loader 0.19.5 or later, Fabric Language Kotlin 1.14.2+kotlin.2.4.21 or later and Fabric API. The build target here is 26.1.2.

With Minecraft closed, save the original main JAR outside the mods folder, then replace it with this one. Keep the matching dependencies and optional companion mods. Two main JARs conflict. Reopen the dashboard after launching. To roll back, close the game and swap back the original JAR. Browser plans remain local. The original dashboard cannot display them.

## Isolated verification

```sh
./gradlew -Pmc=26.1.2 :core:checkKotlinAbi :core:test --tests '*PlanningServiceTest' --tests '*BudgetGuardTest' --tests '*AgentEventsTest' --tests '*TaskLoopTest'
npx playwright install chromium
npm test
```

To reuse an installed Chromium, skip the browser download and set `CHROMIUM_PATH` to its executable for `npm test`. The tests use a temporary loopback HTTP server, real EventSource streams, sample game data and model doubles. They never need a running game or provider credentials. The screenshots use sample data.
