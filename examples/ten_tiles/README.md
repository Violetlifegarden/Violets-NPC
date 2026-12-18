# Ten Tiles

Run a Python-controlled NPC and a JavaScript camera together in a fresh Minecraft test world. Hazel starts with an empty inventory and a known orchard layout. She mines two oak logs, collects the drops, makes eight planks, crafts and places a workbench, makes four sticks and crafts a wooden hoe. She tills the two rows from the paths beside them. Two sticks remain.

## Record a take

The recorder uses Windows, JDK 21, Python 3.10 or later, FFmpeg with libx264, and FFprobe. Put both executables on `PATH`. Use a trusted machine since the local NPC socket has no authentication. Run these commands from the repository root in PowerShell.

```powershell
python -m pip install "websockets>=14"
.\gradlew.bat build prepareClientRun
python examples/ten_tiles/film.py orchard01
python examples/ten_tiles/check.py build/takes/orchard01
```

The first Gradle run populates the dependency cache for the offline recording. The client opens automatically. Leave the window at its original size until it closes. Each run needs a fresh take ID. Save anything you want to keep outside `build/` before running Gradle's `clean` task.

The default uses the repository's `deepseek-chan.glb` sample. This model lacks the original rig's shared animations. To reproduce the cast from the filmed demo, use `python examples/ten_tiles/film.py orchard02 --original-cast` with your own local copies of the following files.

```text
run/models/ai_pack_rigged/ai_claude_adult.glb
run/models/arms.glb
run/config/glbrender/models/ai_claude_adult.json
```

## How the scripts work together

* [farm.py](farm.py) binds to `hazel` with the `farm` profile through the [local NPC adapter](../../docs/npc-python.md). It checks each grass block, calls `till`, reads the resulting block and damage value, and repeats the block checks at the end.
* [dawn.js](dawn.js) receives `cue` events from Python. Its `cue(event)` handler directs the spectator camera relative to Hazel's starting mark. The script uses `stage.after` for camera movement within a shot.
* [shoot.gradle](shoot.gradle) loads a development-only mod. It creates the set before Hazel enters, records the Minecraft framebuffer, and independently logs server state. The main mod JAR excludes the recorder.
* [check.py](check.py) compares the Python journal, server observations and video frame clock. Each tile has one bit in the two-row mask. A successful run ends with all ten bits set (`1023`) and ten points of hoe wear.

The take folder contains `rush.mp4` (silent gameplay), `actions.jsonl`, `world.csv`, `frames.csv` and completion markers. To add the inventory labels, counter, original music and sound effects, run the optional finishing step with the Windows Georgia and Segoe UI fonts installed.

```powershell
python -m pip install pillow numpy scipy
python examples/ten_tiles/finish.py build/takes/orchard01 build/takes/orchard01/Ten-Tiles.mp4
```
