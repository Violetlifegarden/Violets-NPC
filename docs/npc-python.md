# Controlling a Violet NPC from Python

The `glbrender:npc/v1` profile uses anon’s JSON WebSocket envelope. The logical Minecraft server owns the NPC. The script runs in a separate Python process on that server’s machine. A dedicated server can run the controller without a logged-in player if the NPC is in a ticking chunk. Single-player uses the integrated server.

## Quick start

From the project root, install the Python dependency and start a development client with the bridge enabled.

```powershell
python -m pip install "websockets>=14"
.\gradlew.bat --offline "-Dglbrender.npc.port=25563" runClient
```

For an installed mod, add `-Dglbrender.npc.port=25563` to the JVM arguments of the process hosting the world. For a dedicated NeoForge server, this goes in its JVM options. A remote multiplayer client cannot enable the bridge on someone else's server. The port can be changed. Omitting the property disables the listener. The build uses JDK 21, Minecraft 1.21.1 and NeoForge 21.1.228.

**Trust boundary.** The listener binds to `127.0.0.1` and rejects `Origin` headers. It has no authentication. Enabling it grants local processes access to all eligible NPCs, their equipment and nearby world interactions. Use it on a trusted host and keep the port private. Clients cannot submit code or console commands. `cue` can trigger handlers in scripts already installed on the server.

Enter a world, spawn a GLB NPC or approach an existing one, and keep the game unpaused. In another terminal list the NPCs, then try a UUID from the list and a nearby walkable destination. The UUID-only examples assume an NPC with no Python assignment.

```powershell
python tools\npc_remote.py --table
python tools\npc_remote.py --uuid <uuid>
python tools\npc_remote.py --uuid <uuid> --walk-to 101.5 64 -20.5
```

The first command lists actors without binding. Omit `--table` for JSON. Binding stops autonomous movement for the session. The context manager releases the NPC on normal exit and closes the socket on exceptions. Use one instance per NPC. The client is synchronous and buffers up to 256 events while receiving replies.

## Assign scripts to many NPCs

**Sneak + right-click the NPC → Advanced → Script (JS / Python)**. The UUID is the entity's permanent identity. Give each NPC a unique **Name ID** for scripts, even if multiple characters have the same display name or model. The IDs are case-sensitive, up to 64 characters, using letters, digits, `_`, `-` and `.`. Close with Done or Esc to save. Install the same mod build on clients and server: the editor uses NeoForge payload protocol 2. Old saves need no conversion; the three new fields start blank.

| Display name | Name ID | World JS | Python script ID |
| --- | --- | --- | --- |
| Miner | `quarry_01` | `quarry.js` | `miner` |
| Miner | `quarry_02` | `quarry.js` | `miner` |
| Guide | `market_guide` | `welcome.js` | `guide` |

* **Inline JS** is stored on just this NPC. Its toggle controls the editor's code box only. **Clear JS** clears that code, not the assignments.
* **World JS** selects the exact filename, including `.js`, or performance package folder name under `config/glbrender/scripts/`. A blank field preserves the old behavior: all loaded hosts receive this NPC's events. A missing selection receives none; there is no fallback to all. After installing files, use `/glbrender script reload` as an operator. **Advanced → Script Console** shows matching hosts and the inline log. Host logs and timelines are shared; the selector routes events, not access to other actors via `cast`.
* **Python script ID** is a saved controller label, not an executable path. Many actors may share it. Launch the Python program yourself and pass that exact label as `script_id`; the server checks it even when binding by UUID. Blank means no label is required. You can use `Path(__file__).stem` in a Python file named `miner.py` to declare `miner`. The label is self-reported, not authentication or proof of which file ran.
* **Python live** is the current connection, not the saved assignment. In the table, `-` means no controller and `(anonymous)` means a connected client supplied no label. In JSON, `activePythonScriptId` is respectively `null`, `""`, or the declared label. This status is never saved. Editing the Name ID or Python assignment releases the old controller; changing just the display name does not.

```powershell
# List only NPCs assigned to miner, including busy ones. This never takes control.
python tools\npc_remote.py --table --script-id miner
# Bind one specific miner, print its state, then release it on exit.
python tools\npc_remote.py --name-id quarry_01 --script-id miner
```

**Duplicates:** `(!)` / `nameIdAmbiguous: true` means multiple registered live NPCs share the alias. The editor warns on save. Python returns `AMBIGUOUS_NAME_ID` even when only one match is free or has the requested profile. Rename the duplicate or target a known UUID. Unloaded actors cannot be checked; pin the UUID for a guaranteed identity across chunk loads. Missing or wrong required labels produce `SCRIPT_MISMATCH`. A script ID alone is a listing filter, never an actor selector.

### JavaScript example

This `interact` handler can live in the NPC's inline code or a world script. `cast.byNameId` returns `null` on no match or duplicates; the older `cast.named` is a display-name lookup, not an ID lookup.

```javascript
function interact(event) {
    var npc = event.getNpc();
    var lead = cast.byNameId('quarry_01');
    if (lead == null || lead.getUuid() != npc.getUuid()) return;
    print(npc.getNameId() + ' | world JS: ' + npc.getWorldScriptId()
          + ' | assigned: ' + npc.getPythonScriptId()
          + ' | connected: ' + npc.getActivePythonScriptId());
}
```

Kotlin code reads `GlbNpc.nameId`, `worldScriptId`, `pythonScriptId` and `activePythonScriptId`. To configure on the logical server while preserving inline code, use `npc.data.updateScript { it.copy(nameId = "quarry_01", worldScriptId = "quarry.js", pythonScriptId = "miner") }`.

### Python example

```python
from tools.npc_remote import Npc

with Npc(port=25563) as bot:
    print(bot.call('capabilities')['methods'])
    for a in bot.list_npcs(script_id='miner'):
        print(a['nameId'], a['uuid'], a['worldScriptId'], a['activePythonScriptId'])
    start = bot.bind(name_id='quarry_01', script_id='miner')
    bot.subscribe(['move', 'controlLost', 'death'])
    p = start['entity']['position']
    bot.call('walkTo', point=[p['x'] + 2, p['y'], p['z']], wait=True,
             radius=0.5, timeoutTicks=200, wait_seconds=15)
    bot.call('lookAt', point=[p['x'], p['y'] + 1.5, p['z']])
    bot.call('chat', message='I made it.')
    print(bot.call('state')['entity']['position'])
    print(list(bot.events)[-3:])
```

For an existing anon Python script using `Player(socket)`, connect to the new port and insert `bot.bind(uuid)` before gameplay calls, or `bot.bind(uuid, script_id='miner')` for an assigned NPC. Inspect `capabilities.methods` and use the NPC slot layout below. The old build server’s `hello`, `world_snapshot`, `query_block` and Baritone protocols remain separate.

## Protocol and ownership

Send one unfragmented UTF-8 JSON text frame per call to `ws://127.0.0.1:25563/`. Use a unique nonblank string `request_id` of up to 128 characters for each outstanding call. Arguments are optional objects. Match replies by both `type` and `request_id` because event frames can arrive between replies.

```jsonl
{"type":"mineflayer","request_id":"1","method":"listNpcs"}
{"type":"mineflayer","request_id":"2","method":"bind","args":{"nameId":"quarry_01","scriptId":"miner"}}
{"type":"mineflayer","request_id":"3","method":"waitForTicks","args":{"ticks":3}}
{"type":"mineflayer_result","request_id":"3","ok":true,"result":null}
{"type":"mineflayer_result","request_id":"4","ok":false,"code":"BUSY","error":"NPC is already controlled, paused or mounted"}
```

The listener allows 8 simultaneous connections, 16 KiB per request, 64 queued requests and 128 queued replies per connection. Overflow closes that connection. Up to four calls per connection run per server tick. A connection can have up to 64 pending operations. Errors use `INVALID_REQUEST`, `DUPLICATE`, `INVALID_ARGUMENT`, `UNSUPPORTED`, `BUSY`, `ACTION_FAILED`, `TIMEOUT` and `CANCELLED`. `result: null` can mean success or an empty search. A Python receive timeout only limits the caller’s wait. Use `stop` or close the connection to cancel outstanding work. Server ticks can stop during a pause.

`listNpcs` returns live, ticking GLB NPCs in UUID order with name, position, dimension, model, availability and `nameIdAmbiguous`. Optional `scriptId` filters the saved Python assignment **before** paging. Supply `limit` (1–256; default 256) and send the returned `nextAfterUuid` as `afterUuid` until it is null. `bot.list_npcs()` and the CLI fetch all pages automatically. Listings, `bind` and `state` include `uuid`, `nameId`, `worldScriptId`, `jsEnabled`, `hasJsSource`, `pythonScriptId` and `activePythonScriptId`, never the source. The JS flags describe inline configuration, not runtime health. `available` describes control availability, not a profile match.

`bind` takes exactly one of `uuid` or `nameId`, plus `scriptId` when assigned. A second matching connection gets `BUSY` for an occupied NPC. `stop` cancels pending actions, clears held inputs and holds the NPC in place while keeping its binding. `release` also frees the binding and subscriptions. Disconnect, death, removal, lost ticking status, changing dimension, reassignment, rider takeover, a movement pause or a competing stage claim releases control. A respawn needs a fresh `bind`. Completed world or inventory changes persist.

## Method reference

The server advertises 66 names, including discovery and NPC extensions. Positions accept `[x,y,z]`, `{x,y,z}` or snapshots containing `position`. Entity targets accept an ID, UUID, name or snapshot. Prefer UUIDs because names may repeat and entity IDs can be reused.

| Group | Methods and arguments | NPC behavior |
| --- | --- | --- |
| Session | `capabilities`, `listNpcs(scriptId?,limit?,afterUuid?)`, `bind(uuid or nameId,scriptId?)`, `release`, `stop`, `subscribe(events)`, `waitForTicks(ticks)` | `ticks` spans 0–72000. Binding returns an initial state. `subscribe` replaces the event set. |
| Storyboard | `cue(id)` | Dispatch one marker to this actor's selected world JS and inline JS. `function cue(e) { print(e.getNpc().getNameId() + ':' + e.getId()); }` receives it. Use a nonblank script-style ID. The reply echoes the marker, not proof that a script handled it. |
| Farming | `till(point)` | Use a main-hand wooden hoe on the visible top of a grass block with air above it. Returns the new farmland snapshot. Uses a survival proxy, vanilla tool wear, mob-griefing and NeoForge protection checks. Repeated tilling fails. |
| State | `state`, `entity` | Position, velocity, rotation, health, equipment, active effects and NPC state. `moveState`, `moveError`, `pathIndex`, `action`, `targetDigBlock`, `modelId` and `factionId` are available in `state`. The session tick starts at binding. Player hunger, XP, screens and hotbar are absent. |
| Manual input | `setControlState(control,state)`, `getControlState(control)`, `controlState`, `clearControlStates`, `jump` | Keys are `forward`, `back`, `left`, `right`, `jump`, `sprint`, `sneak`. They drive local travel axes with normal collision and gravity. Sneak sets the shift flag and reduces speed. Player-specific ledge protection and crouch geometry are unavailable. `jump` reports whether a ground jump was requested. |
| Orientation | `look(yaw,pitch,force?)`, `lookAt(point,force?)`, `clearFace` | Mineflayer radians with north at yaw 0, west at π/2 and pitch positive up. Default turn speed is 20° per tick. `force=true` snaps. The heading persists until cleared or a new route starts. |
| Navigation | `walkTo(point)`, `walkPath(points)`, `follow(entity)`, `stopMoving` | Native pathfinding. `speed` spans 0.05–5. Walks support `radius` 0.1–8, `wait` default false, `timeoutTicks` default 400 for waits. Up to 64 waypoints, each loaded and within 128 blocks at submission. A waiting walk checks final position error. Follow runs until stopped or the target is lost. Manual input replaces a route. |
| Stage | `chat(message)`, `say(text)`, `bubble(text,ticks?)`, `perform(action)`, `cancelAction`, `swingArm(hand?)`, `attack(entity)` | NPC speech goes to nearby players. A slash is text. Actions use the existing synced animation vocabulary. Availability of a clip depends on the model. The existing staged strike accepts another visible GLB NPC in range. |
| Actors | `entities`, `nearestEntity`, `players`, `entityAtCursor` | Local loaded non-spectators only, within 32 blocks. Up to 512 candidates and 64 results. Use `filter`, `point`, `maxDistance`, `includeSelf` and `limit` as applicable. Dense areas may give partial results. |
| Terrain | `blockAt(point)`, `blockAtCursor`, `blockAtEntityCursor(entity)`, `blockInSight`, `canSeeBlock(block)`, `findBlock(matching)`, `findBlocks(matching)`, `scanLoadedBlocks(min,max)` | Loaded chunks only, within 32 blocks. Rays stop at unknown cells. Search `maxDistance` is at most 8, `count` at most 64. Matching accepts block names, numeric IDs, snapshots or a list. Scans cover up to 4096 cells and return up to 1024 non-air rows. No block entity NBT is exposed. |
| World | `time`, `game`, `weather`, `isRaining`, `isThundering`, `rainState`, `thunderState` | `game.gameMode` is the server default. |
| Equipment | `inventory`, `heldItem`, `updateHeldItem`, `getEquipmentDestSlot(destination)`, `equip(item or slot,destination?)`, `unequip(destination?)`, `putAway(slot)`, `moveSlotItem(sourceSlot,destSlot)`, `pickup(entity)` | Swaps and merges use actual stacks. `pickup` takes a visible nearby drop within 2 blocks after its delay, respecting reservations and available space. |
| Blocks | `canDigBlock(block)`, `digTime(block)`, `dig(block,digFace?,timeoutTicks?)`, `stopDigging`, `placeBlock(referenceBlock,faceVector)` | Dig time is in milliseconds at 20 TPS. The NPC needs solid footing, a suitable tool and a reachable visible block. Drops spawn in the world. Placement consumes one plain stateless main-hand block on approval. Supply an exact support face such as `up` or `[0,1,0]`. |
| Crafting | `recipesFor(itemType,minResultCount?)`, `recipesAll(itemType)`, `craft(recipe,count?)` | Ordinary shaped and shapeless server recipes with plain ingredients in NPC storage. `count` is 1–64 batches. Query with `craftingTable=true` to include 3×3 recipes. To craft at a table, supply its reachable coordinates in `craftingTable`. Recipe queries return up to 32 recipes with up to 64 choices per ingredient. |

The 16-slot snapshot follows the NPC portion of the editor. Slots 0–3 are head, chest, legs and feet. Slot 4 holds the main hand, 5 is reserved and always returned as null, 6 holds the offhand, and 7–15 are the nine persistent loot slots. **Moving items into those slots subjects them to the configured death drops.** No player slots are reachable. Crafting plans all inputs, output and returned containers on copies before committing. `recipesFor` checks ingredients. The final craft can still fail if the result will not fit.

Block changes respect the 4.5-block reach, world bounds and mob griefing checks. Mining uses a separate per-controller NeoForge `FakePlayer` for survival tool checks and `ServerPlayerGameMode.destroyBlock`, which invokes the break event. The helper has a distinct profile and no login. Protection mods can refuse it. Mining rejects block entities and fluid-filled targets, and estimates time using ground survival tool speed. Placement uses the existing NPC builder’s snapshot rollback and place event. A neighbor changing a block after commit can still report failure after the material was consumed. Inspect the world before retrying.

`subscribe` accepts `physicsTick`, `move`, `health`, `heldItemChanged`, `interact`, `damaged`, `death`, `controlLost` or `*`. Each event carries `type: mineflayer_event`, `uuid`, `nameId`, `event`, `tick` and `data`. The NPC damage hook runs before the final health change. Read `health` for the resulting value.

## Interface assessment and migration

The existing interfaces cover the actor operations. They lack an external socket, a connection owner for each NPC, manual input and a general survival inventory backend. Anon’s `PlayerBot` stores a single `LocalPlayer` and dispatches on the physical client. Its `BotContext` requires a `ClientLevel` and `MultiPlayerGameMode`. Violet’s `GlbNpc` extends `PathfinderMob`. Client input events, player packets and window clicks have no direct equivalent on that entity.

| Source interface | Integration decision |
| --- | --- |
| `GlbRenderContent`, `NpcEventBus`, `StageWorld.cast` | Start and stop with the logical server. Drain per-connection queues after stage timelines. Resolve actors from the existing weak registry, then verify level, identity, life and ticking status. |
| `NpcControlHub`, `ControlArbitrator`, `NpcMovementComponent` | Use an `EXTERNAL` movement lease between `ACTION_ROOT` and `SCRIPT`. The controller stores one route. Reject occupied actors and yield to scripts or riders. Release only external claims. The travel hook supplies manual axes before vanilla physics. |
| `StageWorld.actor`, `ActorMovement`, `ActorPerformance`, `ActorEffects` | Reuse state, stage combat, speech, actions and synchronization. Navigation calls the underlying hub directly so the lease carries `EXTERNAL`. The Nashorn adapter stays independent. |
| `GlbNpcEquipmentContainer`, `GlbNpcInventory`, `NpcBlockPlacement` | Use real equipment and storage. Add an optional face constraint and material debit hook to the builder. Existing blueprint callers retain the previous defaults. |
| `NetworkGateway`, editor payloads and guards | Their contract requires an in-game client or player session. The external adapter has its own local transport. Existing NeoForge packets still deliver equipment and visual updates. |

### Remaining anon interfaces

Unknown methods return `UNSUPPORTED`. The following groups need additional design for an NPC.

* Container and station calls (`open*`, `currentWindow`, `clickWindow`, `simpleClick.*`, `closeWindow`, `transfer`, `deposit`, `withdraw`, `window.*`, `furnace.*`, `anvil.*`, `enchantmentTable.*`, `villager.*` and their short aliases) need an NPC container session with reach, permissions, slot validation, transaction rollback and explicit XP/trade rules. The NPC editor menu includes the editing player's inventory and cannot serve as that session.
* Player equipment conveniences (`quickBarSlot`, `setQuickBarSlot`, `putSelectedItemRange`, `toss`, `tossStack`, `creative.*`) need separate storage or item creation rules. Generic item use, entity placement, `activate*`, `deactivateItem`, `useOn`, `consume`, `fish`, `mount`, `moveVehicle`, `dismount`, `elytraFly`, `sleep`, `wake` and `isABed` remain outside this profile. The mount component currently lets a passenger steer the NPC.
* `waitForChunksToLoad`, `getExplosionDamages`, `dragonParts`, `teams`, `scoreboard` and `scoreboards` need server-side query policies. `whisper`, chat patterns, `awaitMessage` and `tabComplete` depend on the signed player chat stream or a new NPC message source.
* `settings`, `setSettings`, `quit`, `end`, `closeScreen`, resource pack prompts, books, signs and command blocks belong to player or operator interfaces. NPC respawn already follows `NpcLifecycleComponent` and the world's respawn clock. No Python call disconnects the player or changes their client options.

## Verification

Run `python tools/test_npc_remote.py` to launch the dedicated NeoForge GameTest server on a temporary loopback port. The test uses `build/builder-gametest` and the dev-only test mod. It exercises four actors, two temporary world scripts and inline JS. It checks duplicate IDs, shared display names, pagination, profile matching, reassignment, contention, scene takeover, manual movement, navigation, cancellation, reconnection, mining, pickup, crafting, placement, tilling and cue delivery. The [Ten Tiles example](../examples/ten_tiles/) also records a full farming run with JavaScript camera cues. Run the regression suites and build with the command below.

```powershell
.\gradlew.bat --offline npcSelfTest behaviorSelfTest stageSelfTest netSelfTest uiSelfTest scriptSelfTest build
```
