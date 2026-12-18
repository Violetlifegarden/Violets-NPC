# Violet's NPC

Create and customize NPCs in **Minecraft 1.21.1 / NeoForge 21.1.228**. Use the included Cesium Man demo or
bring your own animated GLB models, then edit each NPC's appearance, dialogue, behavior, and equipment in game.

Status: **experimental (0.1.0)**. Everything listed under *Features* has been compiled and exercised in-game; the
remaining editor rows and world managers are visible placeholders (see *Not implemented yet*).

## Features

**Rendering**
- glTF 2.0 / GLB scene loading, skinned meshes, per-instance color tint.
- Three shading modes per NPC: PBR (GGX, normal/occlusion/emissive maps), vanilla-like, and unlit.
- Batched instanced rendering for untinted NPCs.
- Player model replacement with a clip-driven state machine: idle/walk/sprint/swim/sleep/crawl/climb/ride/sneak,
  crossfade between states, head look, held items.

**NPC (`glb_npc`)**
- `PathfinderMob` with a CustomNPCs-style editor: **sneak + right-click** opens it, a plain right-click talks.
- Six tabs: Display / Stats / AI / Inventory / Advanced / Global.
  - Display: model cycle, scale, yaw, ground offset, shading, tint, glow, display name, 3D preview.
  - Stats: health, regeneration, respawn, melee/ranged, passives — all server-applied.
  - AI: wander, follow owner, sit, look at player, on-attack response, doors, shelter, water, return-to-home,
    leap, mount control, movement speed.
  - Inventory: 52 slots (equipment, loot, projectile), per-slot drop chances, held items rendered in hand.
  - Advanced: spoken lines per event with sounds, overhead marks, factions, dialog slots, linked NPC. **Script (JS / Python)** shows the UUID, Name ID, world and inline JavaScript, assigned Python script ID and live controller.
  - Global: world-level factions, dialogs, transport locations and linked names (shared, operator-gated).
- World data is stored per save (`glbrender_world` SavedData in the overworld) and synced to clients on join.
- [External Python control](docs/npc-python.md) lets a local script bind a loaded NPC by UUID or unique Name ID, walk, query the world, collect materials, craft and perform actions. Enable it with `-Dglbrender.npc.port=25563`. Run `python tools/npc_remote.py --table` for a read-only [assignment roster](docs/npc-python.md#assign-scripts-to-many-npcs).
- [Ten Tiles](examples/ten_tiles/) pairs a Python farming controller with a JavaScript camera script. The NPC gathers two logs, crafts a table and a wooden hoe, then tills ten grass blocks. The example checks every block and the hoe's durability.

## Requirements

- JDK 21
- Minecraft 1.21.1
- NeoForge 21.1.228 (pinned in `gradle.properties`)

Gradle must itself run on JDK 21 — the NeoForge moddev plugin loads in the Gradle JVM before toolchains apply. If
`JAVA_HOME` points at an older JDK, either fix it or uncomment `org.gradle.java.home` in `gradle.properties`.

## Installing the mod

1. Put `violets-npc-1.21.1-0.1.0.jar` in the `mods/` folder of your **Minecraft 1.21.1 / NeoForge 21.1.228** instance and start it.
   When upgrading, remove the previous `glbrender-*.jar` first. Both names use the same `glbrender` mod ID.
   Use the instance folder opened by your launcher, not necessarily the global `.minecraft` folder.
2. The mod creates `models/cesium.glb` and `config/glbrender/models/cesium.json` on a fresh install.
   No separate model download is needed. Existing files are never overwritten.
3. In a world with commands enabled, run `/summon glbrender:glb_npc` and sneak + right-click the NPC to open
   **Display**. On a clean installation the default is Cesium Man. The optional player replacement is separate.

For multiplayer, install the same build on the server and clients (the script assignment editor uses network protocol 2). Copy custom models and their descriptors to
each instance with matching IDs and paths; the mod does not transfer custom model files over the network.

## Building

```bash
./gradlew --offline build      # jar in build/libs/
./gradlew --offline runClient  # dev client
```

`--offline` skips a remote metadata check that can hang on restricted networks; drop it if dependencies are not cached.

There are also verification tasks that do not launch Minecraft:

```bash
./gradlew glbDump -Pglb=test-models/InterpolationTest.glb
./gradlew offscreenRender -Pglb=test-models/deepseek-chan.glb
./gradlew modelInstallSelfTest # fresh installs and upgrades against the built JAR; also runs during check
./gradlew layoutSelfTest
./gradlew glSelfTest
```

## Multi-file performances

Use one manifest and a JS file per part. The [authoring guide](docs/performance-scripts.md) covers writer
handoffs, shared state, rehearsing consecutive parts and deployment. To check the [three-part example](examples/performances/last_train/performance.json)
without launching Minecraft, run `./gradlew --offline sceneCheck -Pshow=last_train`.

## Using your own models

Drop a `.glb` directly into `models/` and restart Minecraft (and the server, if applicable). For example,
`models/my_npc.glb` appears as `my_npc` in the NPC editor. Discovery is not recursive. In a development
instance the game directory is `run/`.

For a custom ID, placement, or a model in a subfolder, add a JSON file such as
`config/glbrender/models/my_npc.json` and restart:

```json
{
  "id": "my_npc",
  "model": "models/my_npc.glb",
  "scale": 1.0,
  "yaw_offset": 0.0,
  "ground_offset_y": 0.0
}
```

`model` is relative to the game directory or absolute. Valid user JSON files load first in filename order;
the first registered model is the default. The stock example and then loose files follow. A loose file never
overrides a configured ID or adds another entry for a configured path. With no user descriptors, older Luka
setups and the `glbrender.npcModel` override keep their priority.

Check `logs/latest.log` for skipped files and the registered IDs. If a saved NPC's model is missing or fails
to load, the client displays the demo without changing the saved ID. If the demo file has been replaced or its
folder isn't writable, the mod uses a temporary copy of the bundled model instead of overwriting your files.

## Not implemented yet

Editor: Role, Job, Day/Night transform, Scenes; Global: banks, quests, player data, recipes, natural spawn.
The NPC editor layout is inspired by CustomNPCs, but it is an independent implementation; no CustomNPCs code is
included or used at runtime.

## Sample assets

`test-models/` contains assets used by the offscreen tools and the dev environment:

- `deepseek-chan.glb`, `run.glb` — assets made for this project.
- [Cesium Man](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/CesiumMan) — © 2017 Cesium,
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), bundled unchanged as `cesium.glb`.
  The Cesium logo has [separate terms](src/main/resources/assets/glbrender/defaults/license.txt).
- `InterpolationTest.glb` — from the Khronos glTF Sample Models.

Only the Cesium Man sample is included in the mod JAR.

## License

LGPL-3.0-or-later. See [LICENSE](LICENSE) (LGPL-3.0) and [LICENSE.GPL-3.0](LICENSE.GPL-3.0) (the GPL-3.0 terms the
LGPL incorporates). Third-party attribution is in [NOTICE](NOTICE).
