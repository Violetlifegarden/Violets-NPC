# Writing one performance across JS files

Start from [The Last Train](../examples/performances/last_train/performance.json). A folder is one world script: one event handler pair, one cast, one clock and one console section. The same two-lead scene runner handles casting, scheduling and cleanup for packages and existing scenes.

For a scripted quiz, try [Double or Home](../examples/performances/double_or_home/performance.json). Its two leads are 阿岚 and 小满. At 20 TPS the four parts run for 75 seconds. It uses only dialogue and cameras; answers are scripted, not player input, and the diamonds and tickets are fictional. Chat retains previous lines, so record the bubble view without chat history for an unaided memory test. No new assets, real prizes or world edits are required.

```powershell
.\gradlew.bat --offline sceneCheck -Pshow=double_or_home
.\gradlew.bat --offline sceneCheck -Pshow=double_or_home -Ppart=choice
.\gradlew.bat --offline sceneCheck -Pshow=double_or_home '-Ppart=choice,reveal'
```

Compare `score` events by part and local tick, not global time: `memory:335` yields 8, `choice:355` spends 2 for a clue, and `reveal:205` yields 12, enough for two fares. `reveal` requires the clue and cannot start alone. A technical pass does not establish whether viewers can read the route or guess before the reveal.

```text
examples/performances/last_train/
  performance.json     director: order, cast, durations and rehearsal entries
  prepare.js           optional: initial state and staging for the chosen entry
  parts/
    platform.js        writer A
    signal.js          writer B
    departure.js       writer C
```

## Director contract

```json
{
  "title": "The Last Train",
  "actors": ["Mira", "Sol"],
  "parts": [
    { "id": "platform", "ticks": 120 },
    { "id": "signal", "ticks": 120, "entry": true },
    { "id": "departure", "ticks": 100 }
  ]
}
```

- The folder name is the show ID. Use ASCII letters, digits, `_` and `-`, starting with a letter or digit. Give each part a unique ID ignoring case; `all` is reserved. IDs map directly to `parts/<id>.js`. Only listed files run, in array order. Use UTF-8 and regular files, not links. Do not also register the show in `examples/scenes.json`.
- Supply exactly two distinct lead display names, in role order. Use dedicated rehearsal NPCs with default animation settings. The clicked lead and the other lead must be alive and uniquely named within 48 blocks. `p.actors[0]` is always the first role, even if the second actor was clicked. The `nearby` override instead uses the clicked NPC and nearest other live actor.
- Durations are positive integer server ticks (normally 20 per second). The first part and parts marked `entry: true` may start a rehearsal. Only consecutive subsets in manifest order are allowed. A partial check reads the selected bodies, so other writers need not finish their files first. Always check the whole show before release.
- [prepare.js](../examples/performances/last_train/prepare.js) runs once per take with `p` and `first` (starting part ID). Set positions and reconstruct the inputs needed by supported cold starts. Do not schedule callbacks here; the first part's task group is created after preparation.

## Writer contract

Give each writer their part file, the original text, speaker indices, tick budget, starting pose and camera, incoming state keys and required handoff. For example:

> Write only `parts/signal.js`, 120 ticks. Mira (0) heard the whistle; Sol (1) asks about tickets. Read `p.state.code` and set `p.state.trainArrived = true` before exit. Actors are at -1.4 and +1.4, side 0. End on Sol. Use strict ES5 function-body syntax and local ticks. No globals or event handlers.

[signal.js](../examples/performances/last_train/parts/signal.js) is a complete answer. Each file is the body of a private `function(p)` called on entry. Local variables and helper functions can repeat across files. Use `p.state` for explicit shared data. It starts empty on every take and is not persisted across reloads or restarts.

```js
var cue = p.state.code;
if (!cue) throw new Error("Missing whistle code");
p.close(0, -1.4, 0, 1, 42);
p.line(0, "There! I heard " + cue + ".", 55);
p.after(60, function () {
    p.close(1, 1.4, 0, -1, 42);
    p.line(1, "That's our train. Did you bring both tickets?", 55);
    p.state.trainArrived = true;
});
```

- Direct statements run at local tick 0. `p.after(delay, fn)` is relative to the **current** tick. Keep beats in `[0, ticks)`; pending callbacks are cancelled at transition, stop, death, error or reload. Avoid raw `stage.after`, NPC timers and global mutable variables: they are not part-scoped. Only the active part queues cues; the shared timeline limit is 2,048 pending tasks.
- `p.line(role, text, ticks)` shows a bubble and director chat. `p.twoShot`, `p.close`, `p.place`, `p.cue`, `p.waitMove` and `p.trace` are defined in the [shared runner](../examples/scripts/shared/scene.js). The existing actor/player methods are available on `p.actors` and `p.player`. Use the runner's helpers for cleanup; arbitrary actor edits are not automatically reversible.
- Use trusted, reviewed scripts. The wrappers isolate local names, not untrusted code. Avoid loops that block the server. No `require`, promises or `async` functions. A thrown error stops that take; inspect the `finish` trace for the part and detail.

## Check and run

From the project root with JDK 21:

```powershell
.\gradlew.bat --offline sceneCheck -Pshow=last_train
.\gradlew.bat --offline sceneCheck -Pshow=last_train '-Ppart=signal,departure'
.\gradlew.bat --offline sceneCheck -Pshow=last_train -Ppart=signal
```

The full example enters at ticks 0, 120 and 240, then ends at 340. Inspect `check.json` and `trace.json` beside the generated artifact under `build/scenes/<show>/`. The checker verifies script execution, timing, dialogue, camera release and pending tasks, not rendered shots or terrain. New shows use cue snapshots and the sum of selected durations instead of the legacy 20,000-tick rehearsal limit.

Choose **one** way to run it:

1. **Editable folder:** place the entire show folder directly under the server's `config/glbrender/scripts/`, e.g. `scripts/last_train/performance.json`. This runs the complete named-cast rehearsal. The server reads and evaluates each source separately at load, never during scene transitions. A bad package is skipped and logged. Unmarked folders stay inactive. Top-level `.js` scripts still run independently and receive the same events.
2. **Checked release:** the existing deployment tool generates a single compatibility artifact from the selected sources, tests it, verifies its hash and deploys those exact bytes. Never edit that output. Specify a clean, dedicated target directory; other active world scripts or performance folders block deployment. Omit `-Prehearsal=false` to deploy a stoppable rehearsal.

```powershell
.\gradlew.bat --offline sceneDeploy -Pshow=last_train -Prehearsal=false '-PsceneDir=run/config/glbrender/scripts'
```

After installing or changing scripts, run `/glbrender script reload` as an operator. Right-click either lead to start. In rehearsal, the same player can right-click a lead again to stop. End a take before reloading; reload cancels package playback, not a pause or checkpoint. Do a final in-game check of movement, timing and shot composition.
