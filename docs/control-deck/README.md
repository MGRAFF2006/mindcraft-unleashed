# Control Deck

Open your configured dashboard URL in a modern browser. All dashboard scripts, icons and styles ship with the mod. Keep the API bound to loopback and use the same hostname and port when returning to saved plans.

![Main activity and the player inspector with sample data](main.png)

## From a plan to a task

1. Choose **New plan**. Each thread has its own messages and draft. You can rename it, switch away while waiting, cancel a request or delete the thread.
2. Ask the configured Brain model for advice. Include any relevant world details yourself. The planner has no world access, tools, player history, game chat or training recorder. It sends recent complete turns from this thread and the new question to the configured HTTP model. Hosted providers receive that text. ACP and replay are unavailable for planning.
3. Choose **Review handoff** under a reply. Edit the proposed task, then choose **Send to Main**. Only the reviewed text becomes a task directive. This can replace the current task. Closing the dialog leaves Main alone.

![Reviewing a proposed handoff with sample data](handoff.png)

Plans live in this browser's local storage under the dashboard origin and player profile name. Anyone using the same browser profile and origin can read them. Clearing site data removes them. No thread ID or transcript is added to the player's activity log. A submitted directive appears in Main. Planning uses the same model budget as gameplay and permits one planning request at a time per API server. Each request includes up to 31 messages and 32,000 characters, with up to 2,048 output tokens. Cancelling asks the server to release the request. A provider may still process a request already received.

## Player controls

**Main** sends task directives directly to the player. It does not post your input to chat. The player's own speech still follows its configuration. Budget alerts stay in the dashboard and log. **Pause** requests review before the next tool call. **Run once** approves only the displayed call. **Resume** permits the current action and subsequent calls. **Stop** interrupts the task and self-prompting, including a pending approval. It remains available during a stream reconnect. Survival behaviors have their own switches.

Open **Player** for tasks, inventory and location, **World** for the map and POV, and **Session** for logs, training and pack tools. On narrow screens the top-left button opens navigation and the top-right button opens the player panel. [Phone example](phoneplan.png)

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
