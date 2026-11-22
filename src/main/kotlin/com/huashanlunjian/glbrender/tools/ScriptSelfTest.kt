package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.GlbCameraMath
import com.huashanlunjian.glbrender.npc.script.GlbScriptCondition
import com.huashanlunjian.glbrender.npc.script.GlbScriptEngines
import com.huashanlunjian.glbrender.npc.script.GlbScriptHost
import com.huashanlunjian.glbrender.npc.script.GlbScriptStage
import com.huashanlunjian.glbrender.npc.script.GlbScriptTimers
import java.util.UUID

/**
 * Exercises the NPC script host with no Minecraft on the classpath: engine creation, one-time evaluation, event
 * dispatch, the missing-function cache, console capture, the error latch, and the no-Java sandbox.
 * Usage: gradlew scriptSelfTest
 */
fun main() {
    check(GlbScriptEngines.available) { "Nashorn is not on the classpath" }

    val lines = mutableListOf<String>()
    val host = GlbScriptHost(
        "selftest.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            var evaluated = 0;
            var ticks = 0;
            function init(event) { evaluated++; print("init " + event.getNpc().getDisplayName()); }
            function tick(event) { ticks++; if (ticks == 2) print("tick " + ticks); }
            """.trimIndent(),
        ),
    ) { lines += it }

    // init and the first tick run back to back on the same NPC, so the script must see both events after one eval.
    host.fire("init", FakeEvent("Violet"))
    check(lines == listOf("init Violet")) { "init output wrong: $lines" }
    host.fire("tick", FakeEvent("Violet"))
    check(lines.size == 1) { "tick 1 should print nothing: $lines" }
    host.fire("tick", FakeEvent("Violet"))
    check(lines.last() == "tick 2") { "tick counter state was lost: $lines" }
    check(host.console() == lines) { "console history does not match the sink: ${host.console()}" }

    // A function the script does not define is skipped silently and remembered, not treated as an error.
    host.fire("interact", FakeEvent("Violet"))
    check(!host.errored) { "missing function latched an error" }
    check(!host.console().any { it.contains("NoSuchMethod") }) { "missing function leaked into the console" }

    // The sandbox: with --no-java there is no Java.type, and the ClassFilter rejects every class anyway.
    val sandboxLines = mutableListOf<String>()
    val sandbox = GlbScriptHost(
        "sandbox.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                try { Java.type("java.lang.System"); print("java-visible"); }
                catch (e) { print("java-blocked"); }
                try { Packages.java.lang.System; print("packages-visible"); }
                catch (e) { print("packages-blocked"); }
            }
            """.trimIndent(),
        ),
    ) { sandboxLines += it }
    sandbox.fire("init", FakeEvent("Violet"))
    check(sandboxLines == listOf("java-blocked", "packages-blocked")) { "sandbox leak: $sandboxLines" }
    check(!sandbox.errored) { "sandbox probe should be caught by the script" }

    // A real failure latches the host off instead of logging every tick.
    val failureLines = mutableListOf<String>()
    val failing = GlbScriptHost(
        "broken.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf("function tick(event) { throw new Error('boom'); }"),
    ) { failureLines += it }
    failing.fire("tick", FakeEvent("Violet"))
    check(failing.errored) { "throwing script did not latch" }
    check(failureLines.size == 1 && failureLines[0].contains("boom")) { "failure not reported once: $failureLines" }
    failing.fire("tick", FakeEvent("Violet"))
    check(failureLines.size == 1) { "latched script ran again: $failureLines" }

    // A script that fails while being evaluated never dispatches events.
    val evalFailure = GlbScriptHost(
        "eval.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf("this is not javascript", "function tick(event) { }"),
    ) { failureLines += it }
    evalFailure.fire("tick", FakeEvent("Violet"))
    check(evalFailure.errored) { "syntax error did not latch" }

    // Timer table (layer 2): one-shot delay, repeating period, restart-by-id, stop, and the runaway-script cap.
    val timers = GlbScriptTimers()
    check(timers.advance().isEmpty()) { "an empty timer table fired" }
    check(timers.start("intro", 3, false)) { "one-shot timer rejected" }
    check(timers.running("intro")) { "one-shot timer not registered" }
    check(timers.advance().isEmpty() && timers.advance().isEmpty()) { "one-shot timer fired early" }
    check(timers.advance() == listOf("intro")) { "one-shot timer did not fire on its 3rd tick" }
    check(!timers.running("intro")) { "one-shot timer was not removed after firing" }
    check(timers.advance().isEmpty()) { "one-shot timer fired twice" }

    check(timers.start("beat", 2, true)) { "repeating timer rejected" }
    check(timers.advance().isEmpty()) { "repeating timer fired on its 1st tick" }
    check(timers.advance() == listOf("beat")) { "repeating timer did not fire on its 2nd tick" }
    check(timers.running("beat")) { "repeating timer was removed after firing" }
    timers.start("beat", 2, true)
    check(timers.running("beat") && timers.advance().isEmpty()) { "restart did not reset the period" }
    timers.stop("beat")
    check(!timers.running("beat") && timers.advance().isEmpty()) { "stopped timer still fired" }

    check(!timers.start("", 5, false)) { "blank timer id accepted" }
    check(!timers.start("zero", 0, false)) { "non-positive delay accepted" }
    for (i in 0 until GlbScriptTimers.MAX_TIMERS) timers.start("t$i", 10, true)
    check(timers.size == GlbScriptTimers.MAX_TIMERS) { "timer cap not reached: ${timers.size}" }
    check(!timers.start("overflow", 10, true)) { "timer cap not enforced" }
    check(timers.start("t0", 10, true)) { "restart at the cap was rejected" }
    timers.clear()
    check(timers.size == 0) { "clear left timers behind" }

    // Scene timeline (`stage`): one clock per script, advanced exactly once per server tick, not once per NPC.
    val stage = GlbScriptStage()
    val beats = mutableListOf<String>()
    val once = stage.after(3, Runnable { beats += "once" })
    val beat = stage.every(2, Runnable { beats += "beat" })
    check(once != 0 && beat != 0 && stage.size == 2) { "stage rejected a task" }
    check(stage.now() == 0L) { "stage clock did not start at 0" }
    stage.tick()
    check(beats.isEmpty() && stage.now() == 1L) { "stage task fired early: $beats" }
    stage.tick()
    check(beats == listOf("beat")) { "stage period wrong: $beats" }
    stage.tick()
    check(beats == listOf("beat", "once")) { "stage one-shot wrong: $beats" }
    check(stage.size == 1) { "stage kept the finished one-shot: ${stage.size}" }
    check(stage.cancel(beat) && stage.size == 0) { "stage cancel failed" }
    check(!stage.cancel(beat)) { "cancel of a removed task reported success" }
    stage.tick()
    check(beats == listOf("beat", "once")) { "cancelled task fired: $beats" }

    stage.after(1, Runnable { beats += "never" })
    stage.clear()
    stage.tick()
    check(beats == listOf("beat", "once")) { "cleared task fired: $beats" }

    // A throwing callback is dropped and reported once instead of throwing on every period.
    val stageErrors = mutableListOf<Throwable>()
    val throwing = GlbScriptStage { stageErrors += it }
    throwing.every(1, Runnable { throw IllegalStateException("boom") })
    throwing.tick()
    throwing.tick()
    check(stageErrors.size == 1 && throwing.size == 0) { "throwing stage task not dropped: ${stageErrors.size}" }

    for (i in 0 until GlbScriptStage.MAX_TASKS) stage.after(10, Runnable { })
    check(stage.size == GlbScriptStage.MAX_TASKS) { "stage cap not reached: ${stage.size}" }
    check(stage.after(10, Runnable { }) == 0) { "stage cap not enforced" }
    stage.clear()

    // `until`: poll a condition every tick, fire once on the tick it becomes true, then remove itself. This is what
    // lets a scene say "walk to the mark, then bow" without guessing how many ticks the walk takes.
    val untilStage = GlbScriptStage()
    val untilLog = mutableListOf<String>()
    var gate = false
    val wait = untilStage.until(GlbScriptCondition { gate }, Runnable { untilLog += "met@${untilStage.now()}" })
    check(wait != 0 && untilStage.size == 1) { "until rejected a task" }
    untilStage.tick()
    untilStage.tick()
    check(untilLog.isEmpty()) { "until fired before its condition held: $untilLog" }
    gate = true
    untilStage.tick()
    check(untilLog == listOf("met@3")) { "until did not fire when the condition became true: $untilLog" }
    check(untilStage.size == 0) { "until kept the finished task: ${untilStage.size}" }
    untilStage.tick()
    check(untilLog.size == 1) { "until fired twice: $untilLog" }

    // A budget ends the wait and runs the fallback exactly once, so an unreachable mark cannot hang a scene forever.
    val budget = untilStage.until(
        GlbScriptCondition { false },
        Runnable { untilLog += "never" },
        3,
        Runnable { untilLog += "timeout@${untilStage.now()}" },
    )
    check(budget != 0) { "until with a timeout was rejected" }
    repeat(2) { untilStage.tick() }
    check(untilLog.size == 1) { "timeout fired early: $untilLog" }
    untilStage.tick()
    check(untilLog == listOf("met@3", "timeout@7")) { "timeout beat wrong: $untilLog" }
    check(untilStage.size == 0) { "timed-out until kept its task: ${untilStage.size}" }

    // cancel drops a pending wait; a throwing condition is reported once and dropped, like a throwing callback.
    val cancelled = untilStage.until(GlbScriptCondition { true }, Runnable { untilLog += "cancelled" })
    check(untilStage.cancel(cancelled)) { "until could not be cancelled" }
    untilStage.tick()
    check(untilLog.size == 2) { "cancelled until fired: $untilLog" }

    val untilErrors = mutableListOf<Throwable>()
    val badCondition = GlbScriptStage { untilErrors += it }
    badCondition.until(GlbScriptCondition { throw IllegalStateException("cond") }, Runnable { })
    badCondition.tick()
    badCondition.tick()
    check(untilErrors.size == 1 && badCondition.size == 0) { "throwing condition not dropped once: ${untilErrors.size}" }

    // An indefinite wait is only safe behind a scene handle: scene.stop() has to be able to drop it.
    val waitScene = untilStage.scene()
    waitScene.until(GlbScriptCondition { gate }, Runnable { untilLog += "scene-wait" })
    check(waitScene.isPlaying()) { "scene until not registered" }
    waitScene.stop()
    untilStage.tick()
    check(untilLog.none { it == "scene-wait" }) { "stopped scene wait fired: $untilLog" }

    // Scene grouping: `stage.scene()` hands out independent beats, so stopping one scene leaves the clock untouched.
    val sceneStage = GlbScriptStage()
    val sceneLog = mutableListOf<String>()
    val intro = sceneStage.scene()
    val dance = sceneStage.scene()
    check(intro !== dance && !intro.isPlaying()) { "a fresh scene should be idle" }
    intro.after(2, Runnable { sceneLog += "intro@${sceneStage.now()}" })
    dance.every(2, Runnable { sceneLog += "dance@${sceneStage.now()}" })
    check(intro.isPlaying() && dance.isPlaying()) { "a scene rejected a task" }
    sceneStage.tick()
    check(sceneLog.isEmpty()) { "scene task fired early: $sceneLog" }
    sceneStage.tick()
    check(sceneLog == listOf("intro@2", "dance@2")) { "scene beats wrong: $sceneLog" }
    check(!intro.isPlaying() && dance.isPlaying()) { "a finished one-shot scene still reports playing" }
    dance.stop()
    check(!dance.isPlaying() && sceneStage.size == 0) { "scene stop left tasks: ${sceneStage.size}" }
    sceneStage.tick()
    check(sceneLog == listOf("intro@2", "dance@2")) { "stopped scene fired: $sceneLog" }

    // A scene shares the script clock but not its ungrouped tasks: stopping it must not cancel `stage.after(...)`.
    val scoped = sceneStage.scene()
    sceneStage.after(1, Runnable { sceneLog += "free@${sceneStage.now()}" })
    scoped.after(1, Runnable { sceneLog += "scoped@${sceneStage.now()}" })
    scoped.stop()
    sceneStage.tick()
    check(sceneLog.last() == "free@4") { "scene stop touched an ungrouped task: $sceneLog" }
    check(sceneLog.none { it.startsWith("scoped") }) { "stopped scene still fired: $sceneLog" }

    // stage.clear() still ends everything, scene tasks included.
    sceneStage.scene().every(1, Runnable { sceneLog += "cleared" })
    sceneStage.clear()
    sceneStage.tick()
    check(sceneLog.none { it == "cleared" }) { "clear left a scene task behind: $sceneLog" }

    // `stage` is bound into the engine before evaluation, and a callback scheduled from `init` fires on that clock.
    // `until` additionally proves Nashorn coerces a boolean-returning JS function to our own GlbScriptCondition, not
    // just to Runnable — the sandbox rejects every JDK class, so the condition type has to be ours.
    val stageLines = mutableListOf<String>()
    val stageHost = GlbScriptHost(
        "stage.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                print("now " + stage.now());
                var handle = stage.after(2, function () { print("after " + event.getNpc().getDisplayName()); });
                stage.every(3, function () { print("beat " + stage.now()); });
                print("handle " + (handle > 0));
                var ready = false;
                stage.after(2, function () { ready = true; });
                stage.until(function () { return ready; }, function () { print("until " + stage.now()); });
                stage.until(function () { return false; }, function () { print("no-timeout"); },
                            2, function () { print("timeout " + stage.now()); });
            }
            """.trimIndent(),
        ),
    ) { stageLines += it }
    stageHost.fire("init", FakeEvent("Violet"))
    check(stageLines == listOf("now 0", "handle true")) { "stage binding missing: $stageLines" }
    repeat(3) { stageHost.tickStage() }
    check(stageLines == listOf("now 0", "handle true", "after Violet", "until 2", "timeout 2", "beat 3")) {
        "stage callbacks wrong: $stageLines"
    }

    // A scene handle is usable from JS the same way; `stop()` ends that scene and leaves the script clock running.
    val sceneLines = mutableListOf<String>()
    val sceneHost = GlbScriptHost(
        "scene.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                var scene = stage.scene();
                print("fresh " + scene.isPlaying());
                scene.after(2, function () { print("cue " + scene.now()); });
                scene.every(4, function () { print("loop " + scene.now()); });
                print("playing " + scene.isPlaying());
            }
            function interact(event) {
                var scene = stage.scene();
                scene.after(1, function () { print("never"); });
                scene.stop();
                print("stopped " + !scene.isPlaying());
            }
            """.trimIndent(),
        ),
    ) { sceneLines += it }
    sceneHost.fire("init", FakeEvent("Violet"))
    check(sceneLines == listOf("fresh false", "playing true")) { "scene binding missing: $sceneLines" }
    repeat(4) { sceneHost.tickStage() }
    check(sceneLines == listOf("fresh false", "playing true", "cue 2", "loop 4")) { "scene beats wrong: $sceneLines" }
    sceneHost.fire("interact", FakeEvent("Violet"))
    check(sceneLines.last() == "stopped true") { "scene.stop from JS failed: $sceneLines" }
    repeat(4) { sceneHost.tickStage() }
    check(sceneLines.none { it == "never" }) { "stopped scene fired: $sceneLines" }
    check(sceneLines.last() == "loop 8") { "stopping one scene stopped another: $sceneLines" }

    // Extra globals: the host binds caller-supplied objects before evaluation, like the `cast` actor registry.
    val bindingLines = mutableListOf<String>()
    val bindingHost = GlbScriptHost(
        "bindings.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                var actor = cast.named("alice");
                print(actor === null ? "missing" : "found " + actor.getDisplayName());
                print("size " + cast.size());
            }
            """.trimIndent(),
        ),
        mapOf("cast" to FakeCast(listOf(FakeNpc("Alice")))),
    ) { bindingLines += it }
    bindingHost.fire("init", FakeEvent("Violet"))
    check(bindingLines == listOf("found Alice", "size 1")) { "extra global missing: $bindingLines" }

    // The shipped example is the first thing a user copies, so it has to evaluate and run as-is.
    val demoPath = java.nio.file.Paths.get("examples/scripts/stage_demo.js")
    check(java.nio.file.Files.isRegularFile(demoPath)) { "example script missing at ${demoPath.toAbsolutePath()}" }
    val demoLines = mutableListOf<String>()
    val demo = GlbScriptHost(
        "stage_demo.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(demoPath)),
    ) { demoLines += it }
    demo.fire("init", FakeEvent("Violet"))
    val demoNpc = FakeNpc("Violet")
    val demoPlayer = FakePlayer("Steve")
    demo.fire("interact", FakeInteractEvent(demoNpc, demoPlayer))
    repeat(100) { demo.fire("tick", FakeEvent("Violet")) }
    check(!demo.errored) { "example script failed: $demoLines" }
    check(demoLines.contains("init Violet")) { "example init missing: $demoLines" }
    check(demoLines.contains("Steve -> Violet")) { "example interact missing: $demoLines" }
    check(demoLines.any { it.startsWith("Violet at ") && it.endsWith("(100 ticks)") }) { "example tick missing: $demoLines" }
    check(demoNpc.said.single() == "Violet: 你好，Steve！") { "example say missing: ${demoNpc.said}" }
    check(demoPlayer.messages.single().startsWith("[demo] interact fired")) { "example sendMessage missing: ${demoPlayer.messages}" }

    // The per-NPC template users copy from has to run as-is too, including its layer-1 action call.
    val npcExamplePath = java.nio.file.Paths.get("examples/scripts/npc_example.js")
    check(java.nio.file.Files.isRegularFile(npcExamplePath)) {
        "per-NPC example missing at ${npcExamplePath.toAbsolutePath()}"
    }
    val npcExampleLines = mutableListOf<String>()
    val npcExample = GlbScriptHost(
        "npc_example.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(npcExamplePath)),
    ) { npcExampleLines += it }
    val exampleNpc = FakeNpc("Violet")
    val examplePlayer = FakePlayer("Steve")
    npcExample.fire("init", FakeEvent(exampleNpc))
    npcExample.fire("interact", FakeInteractEvent(exampleNpc, examplePlayer))
    check(!npcExample.errored) { "per-NPC example failed: $npcExampleLines" }
    // The template stages its performance behind arrival: the walk goes out at once, the action only once the leg ends.
    check(exampleNpc.actions == listOf("lookAtPlayer(Steve)", "walkTo(1.0,64.0,0.0,1.0,0.3)")) {
        "per-NPC example should walk before performing: ${exampleNpc.actions}"
    }
    check(examplePlayer.messages.single() == "[Violet] 你好，Steve！") {
        "per-NPC example sendMessage missing: ${examplePlayer.messages}"
    }
    repeat(3) {
        exampleNpc.advanceMove()
        npcExample.tickStage()
    }
    check(!npcExample.errored) { "per-NPC example failed while waiting: $npcExampleLines" }
    check(exampleNpc.getMoveState() == "arrived") { "fake leg did not end: ${exampleNpc.getMoveState()}" }
    check(exampleNpc.actions.last() == "perform(attack)") {
        "per-NPC example did not perform on arrival: ${exampleNpc.actions}"
    }

    // Action API: every behavior-vocabulary method is reachable from JS with its documented argument shapes. In
    // particular the optional arguments have to work every way — walkTo takes 3, 4 or 5, followPlayer 2 or 3 —
    // which is why they carry @JvmOverloads.
    val actionNpc = FakeNpc("Violet")
    val partnerNpc = FakeNpc("Rival")
    val actions = GlbScriptHost(
        "actions.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                var npc = event.getNpc();
                var player = event.getPlayer();
                npc.walkTo(1.5, 64, -3.5);
                npc.walkTo(2, 64, 2, 1.5);
                npc.walkTo(2, 64, 2, 1.5, 0.3);
                npc.say("state " + npc.getMoveState() + " " + npc.getMoveError());
                npc.walkToPlayer(player);
                npc.stopMoving();
                npc.lookAt(0, 65, 10);
                npc.lookAtPlayer(player);
                npc.face(180);
                npc.face(90, 20);
                npc.facePoint(4, -3);
                npc.faceActor(cast.named("Rival"), 15);
                npc.facePlayer(player, 0);
                npc.clearFace();
                npc.say("yaw " + npc.getYaw());
                npc.walkToActor(cast.named("Rival"), 1.2, 0.5);
                npc.walkPath([[0,64,0],[5,64,0],[5,64,5]]);
                npc.walkPath([[1,64,1],[2,64,2]], 1.5, "pingpong", 0.4);
                npc.say("path " + npc.getPathIndex());
                npc.stopPath();
                npc.walkForward(3);
                npc.walkRelative(2, 0, -1, 1.0, 0.5);
                npc.jump();
                npc.followActor(cast.named("Rival"), 0.8);
                npc.setFollowDistance(2);
                npc.playClip("Wave");
                npc.clearClip();
                npc.playClip("Wave", "once");
                npc.setClipSpeed(0.5);
                npc.syncClip(0.25);
                npc.setAnimPaused(true);
                npc.setAnimSpeed(0.25);
                npc.setAnimPaused(false);
                npc.perform("dance");
                if (npc.getAction() == "dance") npc.say("action ok");
                npc.perform("attack");
                npc.cancelAction();
                npc.perform("");
                if (npc.getAction() == "") npc.say("cancel ok");
                npc.setTint(16744448);
                npc.clearTint();
                npc.setGlow(true);
                npc.setShading("unlit");
                npc.setScale(1.5);
                npc.clearScale();
                npc.setYawOffset(180);
                npc.setGroundOffset(0.25);
                npc.clearOffsets();
                npc.setVisible(false);
                npc.teleport(4, 70, 4);
                npc.followPlayer(player);
                npc.followPlayer(player, 1.2);
                npc.attack(npc);
                npc.attack(npc, 4.5);
                if (npc.isMoving()) npc.say("move ok");
                npc.releaseMovement();
                if (npc.getHealth() + npc.getMaxHealth() == 37.5) npc.say("hp ok");
                npc.startTimer("intro", 40);
                npc.startTimer("beat", 20, true);
                if (npc.isTimerRunning("beat")) npc.stopTimer("beat");
            }
            """.trimIndent(),
        ),
        mapOf("cast" to FakeCast(listOf(partnerNpc))),
    ) { demoLines += it }
    actions.fire("init", FakeInteractEvent(actionNpc, FakePlayer("Steve")))
    check(!actions.errored) { "action API script failed: $demoLines" }
    check(
        actionNpc.actions == listOf(
            "walkTo(1.5,64.0,-3.5,1.0,1.5)",
            "walkTo(2.0,64.0,2.0,1.5,1.5)",
            "walkTo(2.0,64.0,2.0,1.5,0.3)",
            "walkToPlayer(Steve)",
            "stopMoving()",
            "lookAt(0.0,65.0,10.0)",
            "lookAtPlayer(Steve)",
            "face(180.0,10)",
            "face(90.0,20)",
            "facePoint(4.0,-3.0,10)",
            "faceActor(Rival,15)",
            "facePlayer(Steve,0)",
            "clearFace()",
            "walkToActor(Rival,1.2,0.5)",
            "walkPath(0.0,64.0,0.0;5.0,64.0,0.0;5.0,64.0,5.0,1.0,once,1.5)",
            "walkPath(1.0,64.0,1.0;2.0,64.0,2.0,1.5,pingpong,0.4)",
            "stopPath()",
            "walkForward(3.0,1.0)",
            "walkRelative(2.0,0.0,-1.0,1.0,0.5)",
            "jump()",
            "followActor(Rival,0.8)",
            "setFollowDistance(2.0)",
            "playClip(Wave)",
            "clearClip()",
            "playClip(Wave,once)",
            "setClipSpeed(0.5)",
            "syncClip(0.25)",
            "setAnimPaused(true)",
            "setAnimSpeed(0.25)",
            "setAnimPaused(false)",
            "perform(dance)",
            "perform(attack)",
            "cancelAction()",
            "perform()",
            "setTint(16744448)",
            "clearTint()",
            "setGlow(true)",
            "setShading(unlit)",
            "setScale(1.5)",
            "clearScale()",
            "setYawOffset(180.0)",
            "setGroundOffset(0.25)",
            "clearOffsets()",
            "setVisible(false)",
            "teleport(4.0,70.0,4.0)",
            "followPlayer(Steve,1.0)",
            "followPlayer(Steve,1.2)",
            "attack(Violet,3.0)",
            "attack(Violet,4.5)",
            "releaseMovement()",
            "startTimer(intro,40,false)",
            "startTimer(beat,20,true)",
            "stopTimer(beat)",
        ),
    ) { "action API dispatch wrong: ${actionNpc.actions}" }
    check(
        actionNpc.said == listOf("state walk 0", "yaw 90", "path 0", "action ok", "cancel ok", "move ok", "hp ok"),
    ) { "health/movement getters wrong: ${actionNpc.said}" }

    // Perception API: branches read the world through getters, and the nearby queries come back as JS-indexable
    // arrays (Java arrays, not java.util.List — Nashorn gives those `.length` and `[i]` with no conversion step).
    val perceptNpc = FakeNpc("Violet")
    val perceptLines = mutableListOf<String>()
    val percept = GlbScriptHost(
        "perception.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(
            """
            function init(event) {
                var npc = event.getNpc();
                var player = event.getPlayer();
                npc.say("hp " + npc.getHealthFraction());
                npc.say("faction " + npc.getFactionId() + ":" + npc.getFactionName());
                npc.say("env " + npc.getDimension() + " " + npc.getDayTime() + " " + npc.isDaytime() + " " + npc.isRaining());
                var actors = npc.nearbyActors(8);
                npc.say("actors " + actors.length + " " + actors[0].getDisplayName());
                npc.say("far " + npc.nearbyActors(0 / 0).length + " " + npc.nearbyActors(999).length);
                var players = npc.nearbyPlayers();
                npc.say("players " + players.length + " " + players[0].getName());
                npc.say("dist " + npc.getDistanceTo(player) + " " + npc.getDistanceTo(actors[0]) + " " + npc.canSee(player) + " " + npc.canSee(actors[0]));
                var target = npc.getTarget();
                npc.say("target " + (target === null ? "none" : target.getDisplayName()));
                npc.say("playerHp " + player.getHealthFraction());
            }
            """.trimIndent(),
        ),
    ) { perceptLines += it }
    percept.fire("init", FakeInteractEvent(perceptNpc, FakePlayer("Steve")))
    check(!percept.errored) { "perception script failed: $perceptLines" }
    check(
        perceptNpc.said == listOf(
            "hp 0.875",
            "faction 3:Fighters",
            "env minecraft:overworld 6000 true false",
            "actors 1 Bob",
            "far 0 1",
            "players 1 Alex",
            // Java doubles arrive as JS numbers, so 4.0 prints as "4" — the value is what matters.
            "dist 4 2.5 true true",
            "target Rival",
            "playerHp 0.5",
        ),
    ) { "perception getters wrong: ${perceptNpc.said}" }

    // The duel example ships for the exact request that prompted `attack`: two named actors trade blows with dialogue
    // until one is low, then the winner dances. It has to find its cast, run its rounds, and finish without a leak.
    val duelPath = java.nio.file.Paths.get("examples/scripts/duel_demo.js")
    check(java.nio.file.Files.isRegularFile(duelPath)) { "duel example missing at ${duelPath.toAbsolutePath()}" }
    val duelLines = mutableListOf<String>()
    val actorA = FakeNpc("114514")
    val actorB = FakeNpc("1919810")
    val duelPlayer = FakePlayer("Steve")
    val duelHost = GlbScriptHost(
        "duel_demo.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(duelPath)),
        mapOf("cast" to FakeCast(listOf(actorA, actorB))),
    ) { duelLines += it }
    duelHost.fire("interact", FakeInteractEvent(actorA, duelPlayer))
    check(!duelHost.errored) { "duel script failed: $duelLines" }
    repeat(3000) { duelHost.tickStage() }
    check(!duelHost.errored) { "duel script failed while running: $duelLines" }
    check(duelPlayer.messages.contains("[duel] 114514 vs 1919810，开始！")) {
        "duel opening missing: ${duelPlayer.messages}"
    }
    check(duelPlayer.messages.any { it.startsWith("[duel] 第 ") && it.contains("回合") }) {
        "duel rounds missing: ${duelPlayer.messages}"
    }
    val dancers = listOf(actorA, actorB).filter { "playClip(dance)" in it.actions }
    check(dancers.size == 1) { "duel should end with exactly one dancer: ${actorA.actions} / ${actorB.actions}" }
    val duelWinner = dancers.single()
    val duelLoser = if (duelWinner === actorA) actorB else actorA
    check(duelLoser.hp <= 0.0) { "duel did not fight to the death: winner=${duelWinner.getDisplayName()} loserHp=${duelLoser.hp}" }
    check("releaseMovement()" in duelWinner.actions) { "duel did not hand movement back: ${duelWinner.actions}" }
    check("releaseMovement()" !in duelLoser.actions) { "the dead loser was released: ${duelLoser.actions}" }
    check(listOf(actorA, actorB).all { npc -> npc.actions.any { it.endsWith(",once)") } }) {
        "random strike/reaction clips missing: ${actorA.actions} / ${actorB.actions}"
    }
    check(duelPlayer.messages.any { it.startsWith("[duel] 胜者：") }) { "duel winner line missing: ${duelPlayer.messages}" }
    check(duelPlayer.messages.last().endsWith("可以再来一场。")) { "duel outro missing: ${duelPlayer.messages}" }
    check("stopMoving()" in actorA.actions) { "duel did not take movement at the start: ${actorA.actions}" }

    // Camera example: the verbs are on the player, so the demo runs end to end here to catch a broken API call in the
    // file users copy; the server send itself needs a real ServerPlayer and is only exercised in game.
    val cameraPath = java.nio.file.Paths.get("examples/scripts/camera_demo.js")
    check(java.nio.file.Files.isRegularFile(cameraPath)) { "camera example missing at ${cameraPath.toAbsolutePath()}" }
    val cameraNpc = FakeNpc("Camera")
    val cameraPlayer = FakePlayer("Steve")
    val cameraHost = GlbScriptHost(
        "camera_demo.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(cameraPath)),
        mapOf(),
    ) { }
    cameraHost.fire("interact", FakeInteractEvent(cameraNpc, cameraPlayer))
    check(!cameraHost.errored) { "camera script failed: ${cameraPlayer.cameraCalls}" }
    repeat(200) { cameraHost.tickStage() }
    check(!cameraHost.errored) { "camera script failed while running: ${cameraPlayer.cameraCalls}" }
    check(cameraPlayer.cameraCalls.size == 7) { "camera verbs not dispatched once each: ${cameraPlayer.cameraCalls}" }
    check(cameraPlayer.cameraCalls[0].startsWith("cameraTo(")) { "camera shot missing: ${cameraPlayer.cameraCalls}" }
    check("cameraFov(45.0,30)" in cameraPlayer.cameraCalls) { "camera zoom-in missing: ${cameraPlayer.cameraCalls}" }
    check("cameraRoll(-6.0,30)" in cameraPlayer.cameraCalls) { "camera roll missing: ${cameraPlayer.cameraCalls}" }
    check("cameraClip(true)" in cameraPlayer.cameraCalls) { "camera clip missing: ${cameraPlayer.cameraCalls}" }
    check("cameraFov(65.0,20)" in cameraPlayer.cameraCalls) { "camera zoom-out missing: ${cameraPlayer.cameraCalls}" }
    check("cameraTrack(Camera,10)" in cameraPlayer.cameraCalls) { "camera track missing: ${cameraPlayer.cameraCalls}" }
    check(cameraPlayer.cameraCalls.last() == "cameraReset(20)") { "camera not handed back: ${cameraPlayer.cameraCalls}" }
    check(cameraPlayer.messages.last() == "[camera] 视角已交还。") { "camera outro missing: ${cameraPlayer.messages}" }

    // Effects example: flash/bubble are transient client packets and particles are vanilla, so only the script surface
    // can be exercised here; what they look like needs a live client.
    val effectsPath = java.nio.file.Paths.get("examples/scripts/effects_demo.js")
    check(java.nio.file.Files.isRegularFile(effectsPath)) { "effects example missing at ${effectsPath.toAbsolutePath()}" }
    val effectsNpc = FakeNpc("Effects")
    val effectsPlayer = FakePlayer("Steve")
    val effectsHost = GlbScriptHost(
        "effects_demo.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(effectsPath)),
        mapOf(),
    ) { }
    effectsHost.fire("interact", FakeInteractEvent(effectsNpc, effectsPlayer))
    check(!effectsHost.errored) { "effects script failed: ${effectsNpc.actions}" }
    repeat(120) { effectsHost.tickStage() }
    check(!effectsHost.errored) { "effects script failed while running: ${effectsNpc.actions}" }
    check("flash(0xffffff,8)" in effectsNpc.actions) { "flash missing: ${effectsNpc.actions}" }
    check("bubble(哼，就是你按的我？,60)" in effectsNpc.actions) { "bubble missing: ${effectsNpc.actions}" }
    check("particles(minecraft:flame,24,0.6,0.05)" in effectsNpc.actions) { "particles missing: ${effectsNpc.actions}" }
    check("flash(0xff4040,8)" in effectsNpc.actions) { "delayed red flash missing: ${effectsNpc.actions}" }
    check("particles(minecraft:heart,6,0.4,0.0)" in effectsNpc.actions) {
        "delayed particles missing: ${effectsNpc.actions}"
    }

    // The movement acceptance scene: the world script a user right-clicks to see the movement module work. Every beat
    // is driven by stage.until on the arrival state rather than a guessed delay, so running it end to end here proves
    // the whole chain — turn, tight-radius walk, arrival cue, route, jump, slow motion, freeze, restore, hand back.
    val movePath = java.nio.file.Paths.get("examples/scripts/move_demo.js")
    check(java.nio.file.Files.isRegularFile(movePath)) { "move example missing at ${movePath.toAbsolutePath()}" }
    val moveNpc = FakeNpc("Mover")
    val movePlayer = FakePlayer("Steve")
    val moveHost = GlbScriptHost(
        "move_demo.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(movePath)),
        mapOf(),
    ) { }
    moveHost.fire("interact", FakeInteractEvent(moveNpc, movePlayer))
    check(!moveHost.errored) { "move script failed on interact: ${moveNpc.actions}" }
    check("facePlayer(Steve,15)" in moveNpc.actions) { "move script did not turn: ${moveNpc.actions}" }
    repeat(300) {
        moveNpc.advanceMove()
        moveHost.tickStage()
    }
    check(!moveHost.errored) { "move script failed while running: ${moveNpc.actions}" }
    check(moveNpc.actions.any { it.startsWith("walkTo(") && it.endsWith(",0.3)") }) {
        "tight-radius walk missing: ${moveNpc.actions}"
    }
    check("perform(attack)" in moveNpc.actions) { "arrival did not cue the action: ${moveNpc.actions}" }
    check(moveNpc.actions.any { it.startsWith("walkPath(") }) { "route missing: ${moveNpc.actions}" }
    check("jump()" in moveNpc.actions) { "jump missing: ${moveNpc.actions}" }
    check("setAnimSpeed(0.3)" in moveNpc.actions && "setAnimPaused(true)" in moveNpc.actions) {
        "slow-motion/freeze missing: ${moveNpc.actions}"
    }
    check("setAnimPaused(false)" in moveNpc.actions && "setAnimSpeed(1.0)" in moveNpc.actions) {
        "clock not restored: ${moveNpc.actions}"
    }
    check("releaseMovement()" in moveNpc.actions) { "scene did not hand movement back: ${moveNpc.actions}" }
    check(movePlayer.messages.last() == "[move] 6/6 收场，移动交还 AI。") {
        "scene did not reach its last beat: ${movePlayer.messages}"
    }

    // The 168-million chase: the first world script written as a performance script instead of a feature demo. Running
    // its whole shot list headlessly proves every beat marshals: cross-NPC casting, staging from the audience's yaw,
    // sprint legs, arrival-gated cuts, two blow tempos, the synchronized tackle pair, and handing the camera back.
    val chasePath = java.nio.file.Paths.get("examples/scripts/chase_168.js")
    check(java.nio.file.Files.isRegularFile(chasePath)) { "chase scene missing at ${chasePath.toAbsolutePath()}" }
    val anonNpc = FakeNpc("千早爱音").apply { hp = 1.0e9 }
    val sakikoNpc = FakeNpc("丰川祥子").apply {
        hp = 1.0e9
        posX = 3.0
    }
    val chasePlayer = FakePlayer("Director")
    val chaseHost = GlbScriptHost(
        "chase_168.js",
        GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: error("Nashorn could not create an engine"),
        listOf(java.nio.file.Files.readString(chasePath)),
        mapOf("cast" to FakeCast(listOf(anonNpc, sakikoNpc))),
    ) { }
    chaseHost.fire("interact", FakeInteractEvent(anonNpc, chasePlayer))
    check(!chaseHost.errored) { "chase script failed on interact: ${anonNpc.actions} / ${chasePlayer.messages}" }
    repeat(700) {
        anonNpc.advanceMove()
        sakikoNpc.advanceMove()
        chaseHost.tickStage()
    }
    check(!chaseHost.errored) { "chase script failed while running: ${anonNpc.actions}" }
    check(anonNpc.actions.any { it.startsWith("teleport(") } && sakikoNpc.actions.any { it.startsWith("teleport(") }) {
        "chase did not stage both actors: ${anonNpc.actions} / ${sakikoNpc.actions}"
    }
    check("setSprint(true)" in sakikoNpc.actions && "setSprint(false)" in sakikoNpc.actions) {
        "sakiko never ran: ${sakikoNpc.actions}"
    }
    check("setSprint(true)" in anonNpc.actions) { "anon never ran: ${anonNpc.actions}" }
    check("faceActor(丰川祥子,4)" in anonNpc.actions && "faceActor(千早爱音,4)" in sakikoNpc.actions) {
        "duelists did not square up: ${anonNpc.actions} / ${sakikoNpc.actions}"
    }
    val sakikoHits = sakikoNpc.actions.count { it.startsWith("attack(") }
    val anonHits = anonNpc.actions.count { it.startsWith("attack(") }
    check(sakikoHits >= anonHits * 2 - 1 && anonHits >= 4) {
        "attack cadence is not 2:1 (sakiko=$sakikoHits anon=$anonHits)"
    }
    check("playClip(tackle_face_down,once)" in anonNpc.actions &&
        "playClip(tackled_on_back,once)" in sakikoNpc.actions &&
        "syncClip(0.0)" in anonNpc.actions && "syncClip(0.0)" in sakikoNpc.actions) {
        "the tackle pair never played in sync: ${anonNpc.actions} / ${sakikoNpc.actions}"
    }
    check("setGroundOffset(0.34)" in anonNpc.actions && "setGroundOffset(0.0)" in anonNpc.actions) {
        "the tackler is not stacked on the victim, or the lift was never cleared: ${anonNpc.actions}"
    }
    check("clearClip()" in anonNpc.actions && "clearClip()" in sakikoNpc.actions) {
        "forced clips were not handed back at the end card: ${anonNpc.actions} / ${sakikoNpc.actions}"
    }
    check("perform(dash_leap)" in sakikoNpc.actions) { "the lunge never happened: ${sakikoNpc.actions}" }
    check(sakikoNpc.actions.count { it.startsWith("walkTo(") } >= 8) {
        "the brawl does not push across the stage: ${sakikoNpc.actions}"
    }
    check(anonNpc.actions.count { it.startsWith("walkRelative(") } >= 3) {
        "the brawl does not give ground: ${anonNpc.actions}"
    }
    check(chasePlayer.cameraCalls.size >= 6) { "shot list too short: ${chasePlayer.cameraCalls}" }
    check(chasePlayer.cameraCalls.any { it.startsWith("cameraFrame(") && it.contains("[千早爱音;丰川祥子]") }) {
        "wide shots are not centroid-framed: ${chasePlayer.cameraCalls}"
    }
    check(chasePlayer.cameraCalls.any { it.startsWith("cameraAttach(千早爱音,") }) {
        "POV shots are not possessions: ${chasePlayer.cameraCalls}"
    }
    check(chasePlayer.cameraCalls.last() == "cameraReset(20)") { "camera not handed back: ${chasePlayer.cameraCalls}" }
    check("setAnimPaused(true)" in anonNpc.actions && "releaseMovement()" in sakikoNpc.actions) {
        "tableau/hand-back missing: ${anonNpc.actions} / ${sakikoNpc.actions}"
    }
    // Scene lines are tagged "第 N 场"; only finish() speaks without one, so the end card is "any [168] line that is
    // not a scene header". Wording stays the author's, the check stays about reaching the end.
    val endCard = chasePlayer.messages.last()
    check(endCard.startsWith("[168] ") && "第 " !in endCard) {
        "chase did not reach its end card: ${chasePlayer.messages}"
    }

    // Camera math: the client turns a look point back into the camera's yaw/pitch every frame, so these angles have to
    // match vanilla's convention (yaw 0 = +Z, yaw 90 = -X, pitch positive = down) or every shot is aimed wrong.
    fun anglesTo(dx: Double, dy: Double, dz: Double) = GlbCameraMath.lookAngles(0.0, 0.0, 0.0, dx, dy, dz)
    val south = anglesTo(0.0, 0.0, 1.0)
    check(kotlin.math.abs(south[0]) < 1e-9 && kotlin.math.abs(south[1]) < 1e-9) { "south angles wrong: ${south.toList()}" }
    val west = anglesTo(-1.0, 0.0, 0.0)
    check(kotlin.math.abs(west[0] - 90.0) < 1e-9) { "west yaw wrong: ${west.toList()}" }
    val down = anglesTo(0.0, -1.0, 0.0)
    check(kotlin.math.abs(down[1] - 90.0) < 1e-9) { "straight-down pitch wrong: ${down.toList()}" }
    check(GlbCameraMath.lerp(2.0, 4.0, 0.25) == 2.5) { "camera lerp wrong" }
    check(GlbCameraMath.ease(0.0) == 0.0 && GlbCameraMath.ease(1.0) == 1.0) { "camera ease endpoints wrong" }
    check(kotlin.math.abs(GlbCameraMath.ease(0.5) - 0.5) < 1e-9) { "camera ease midpoint wrong" }

    println(
        "scriptSelfTest PASS: engine=" + GlbScriptEngines.JAVASCRIPT +
            ", events=init/tick/interact/damaged/death/timer, clock=stage+scene+until, sandbox=no-java",
    )
}

/** Stands in for `GlbScriptCast` in the engine-binding test; the real cast needs a running game to hold NPCs. */
class FakeCast(private val actors: List<FakeNpc>) {
    fun named(name: String): FakeNpc? = actors.firstOrNull { it.getDisplayName().equals(name, ignoreCase = true) }

    fun size(): Int = actors.size
}

class FakeEvent(private val npc: FakeNpc) {
    constructor(name: String = "Violet") : this(FakeNpc(name))

    fun getNpc(): FakeNpc = npc
}

class FakeNpc(private val name: String) {
    val said = mutableListOf<String>()
    val actions = mutableListOf<String>()

    /** Mutable so the duel example's `attack` calls can actually drain health on the target. */
    var hp: Double = 17.5

    /** Stage position; mutable so a choreography that branches on the distance between two actors still runs here. */
    var posX: Double = 0.0
    var posZ: Double = 0.0

    // Stands in for the server's locomotion state: a scripted leg runs a few ticks and then ends, so a script's
    // `stage.until(getMoveState() == "arrived", ...)` chain can be exercised end to end without a game.
    private var moveState = "ai"
    private var moveError = 0.0
    private var moveTicks = 0

    fun getUuid(): String = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

    fun getDisplayName(): String = name

    fun getHealth(): Float = hp.toFloat()

    fun getMaxHealth(): Float = 20.0f

    fun getHealthFraction(): Double = 0.875

    fun getFactionId(): Int = 3

    fun getFactionName(): String = "Fighters"

    fun getDimension(): String = "minecraft:overworld"

    fun getDayTime(): Long = 6000L

    fun isDaytime(): Boolean = true

    fun isRaining(): Boolean = false

    fun getDistanceTo(other: FakeNpc): Double = 2.5

    fun getDistanceTo(player: FakePlayer): Double = 4.0

    fun canSee(other: FakeNpc): Boolean = true

    fun canSee(player: FakePlayer): Boolean = true

    @JvmOverloads
    fun nearbyActors(range: Double = 16.0): Array<FakeNpc> =
        if (range.isFinite() && range > 0.0) arrayOf(FakeNpc("Bob")) else emptyArray()

    @JvmOverloads
    fun nearbyPlayers(range: Double = 16.0): Array<FakePlayer> =
        if (range.isFinite() && range > 0.0) arrayOf(FakePlayer("Alex")) else emptyArray()

    fun getTarget(): Any? = FakeNpc("Rival")

    fun getX(): Double = posX

    fun getY(): Double = 64.0

    fun getZ(): Double = posZ

    fun say(text: String) {
        said += text
    }

    @JvmOverloads
    fun flash(color: Int, ticks: Int = 8) {
        actions += "flash(0x" + Integer.toHexString(color and 0xFFFFFF) + ",$ticks)"
    }

    @JvmOverloads
    fun bubble(text: String, ticks: Int = 60) {
        actions += "bubble($text,$ticks)"
    }

    @JvmOverloads
    fun particles(name: String, count: Int = 8, spread: Double = 0.5, speed: Double = 0.0) {
        actions += "particles($name,$count,$spread,$speed)"
    }

    @JvmOverloads
    fun walkTo(x: Double, y: Double, z: Double, speed: Double = 1.0, radius: Double = 1.5) {
        actions += "walkTo($x,$y,$z,$speed,$radius)"
        moveState = "walk"
        moveError = 0.0
        moveTicks = 3
    }

    fun stopMoving() {
        actions += "stopMoving()"
        moveState = "hold"
    }

    fun setSprint(on: Boolean) {
        actions += "setSprint($on)"
    }

    fun releaseMovement() {
        actions += "releaseMovement()"
        moveState = "ai"
    }

    fun lookAt(x: Double, y: Double, z: Double) {
        actions += "lookAt($x,$y,$z)"
    }

    fun lookAtPlayer(player: FakePlayer) {
        actions += "lookAtPlayer(${player.getName()})"
    }

    @JvmOverloads
    fun face(yaw: Double, turnTicks: Int = 10) {
        actions += "face($yaw,$turnTicks)"
    }

    @JvmOverloads
    fun facePoint(x: Double, z: Double, turnTicks: Int = 10) {
        actions += "facePoint($x,$z,$turnTicks)"
    }

    @JvmOverloads
    fun faceActor(actor: FakeNpc, turnTicks: Int = 10) {
        actions += "faceActor(${actor.getDisplayName()},$turnTicks)"
    }

    @JvmOverloads
    fun facePlayer(player: FakePlayer, turnTicks: Int = 10) {
        actions += "facePlayer(${player.getName()},$turnTicks)"
    }

    fun clearFace() {
        actions += "clearFace()"
    }

    fun getYaw(): Double = 90.0

    @JvmOverloads
    fun walkToPlayer(player: FakePlayer, speed: Double = 1.0) {
        actions += "walkToPlayer(${player.getName()})"
    }

    @JvmOverloads
    fun walkToActor(actor: FakeNpc, speed: Double = 1.0, radius: Double = 1.5) {
        actions += "walkToActor(${actor.getDisplayName()},$speed,$radius)"
    }

    /** Takes the same shape the real verb does, so this also proves Nashorn converts a nested JS array to double[][]. */
    @JvmOverloads
    fun walkPath(
        points: Array<DoubleArray>,
        speed: Double = 1.0,
        mode: String = "once",
        radius: Double = 1.5,
    ): Boolean {
        actions += "walkPath(" + points.joinToString(";") { it.joinToString(",") } + ",$speed,$mode,$radius)"
        if (points.isEmpty()) return false
        moveState = "walk"
        moveError = 0.0
        moveTicks = 3
        return true
    }

    fun stopPath() {
        actions += "stopPath()"
        moveState = "hold"
    }

    fun getPathIndex(): Int = 0

    @JvmOverloads
    fun walkForward(blocks: Double, speed: Double = 1.0) {
        actions += "walkForward($blocks,$speed)"
    }

    @JvmOverloads
    fun walkRelative(dx: Double, dy: Double, dz: Double, speed: Double = 1.0, radius: Double = 1.5) {
        actions += "walkRelative($dx,$dy,$dz,$speed,$radius)"
    }

    fun jump(): Boolean {
        actions += "jump()"
        return true
    }

    @JvmOverloads
    fun followActor(actor: FakeNpc, speed: Double = 1.0) {
        actions += "followActor(${actor.getDisplayName()},$speed)"
        moveState = "follow"
    }

    fun setFollowDistance(blocks: Double) {
        actions += "setFollowDistance($blocks)"
    }

    private var currentAction = ""

    fun perform(action: String): Boolean {
        actions += "perform($action)"
        if (action.isBlank()) return false
        currentAction = action
        return true
    }

    fun cancelAction() {
        actions += "cancelAction()"
        currentAction = ""
    }

    fun getAction(): String = currentAction

    fun playClip(name: String) {
        actions += "playClip($name)"
    }

    fun playClip(name: String, mode: String) {
        actions += "playClip($name,$mode)"
    }

    fun clearClip() {
        actions += "clearClip()"
    }

    fun setClipSpeed(speed: Double) {
        actions += "setClipSpeed($speed)"
    }

    fun syncClip(phase: Double) {
        actions += "syncClip($phase)"
    }

    fun setAnimPaused(paused: Boolean) {
        actions += "setAnimPaused($paused)"
    }

    fun setAnimSpeed(scale: Double) {
        actions += "setAnimSpeed($scale)"
    }

    fun setYawOffset(degrees: Double) {
        actions += "setYawOffset($degrees)"
    }

    fun setGroundOffset(blocks: Double) {
        actions += "setGroundOffset($blocks)"
    }

    fun clearOffsets() {
        actions += "clearOffsets()"
    }

    fun setVisible(visible: Boolean) {
        actions += "setVisible($visible)"
    }

    fun setTint(rgb: Int) {
        actions += "setTint($rgb)"
    }

    fun clearTint() {
        actions += "clearTint()"
    }

    fun setGlow(glow: Boolean) {
        actions += "setGlow($glow)"
    }

    fun setShading(mode: String) {
        actions += "setShading($mode)"
    }

    fun setScale(scale: Double) {
        actions += "setScale($scale)"
    }

    fun clearScale() {
        actions += "clearScale()"
    }

    fun teleport(x: Double, y: Double, z: Double) {
        actions += "teleport($x,$y,$z)"
        moveState = "hold"
    }

    @JvmOverloads
    fun followPlayer(player: FakePlayer, speed: Double = 1.0) {
        actions += "followPlayer(${player.getName()},$speed)"
        moveState = "follow"
    }

    @JvmOverloads
    fun attack(target: FakeNpc, range: Double = 3.0): Boolean {
        actions += "attack(${target.getDisplayName()},$range)"
        if (target === this) return false
        target.hp -= 4.0
        return true
    }

    fun isAlive(): Boolean = hp > 0.0

    fun isMoving(): Boolean = true

    fun getMoveState(): String = moveState

    fun getMoveError(): Double = moveError

    /** One server tick of locomotion: the fake leg ends a few ticks after `walkTo`, like a real route running out. */
    fun advanceMove() {
        if (moveState == "walk" && --moveTicks <= 0) {
            moveState = "arrived"
            moveError = 0.25
        }
    }

    @JvmOverloads
    fun startTimer(id: String, ticks: Int, repeat: Boolean = false) {
        actions += "startTimer($id,$ticks,$repeat)"
    }

    fun stopTimer(id: String) {
        actions += "stopTimer($id)"
    }

    fun isTimerRunning(id: String): Boolean = id == "beat"
}

class FakeInteractEvent(private val npc: FakeNpc, private val player: FakePlayer) {
    fun getNpc(): FakeNpc = npc

    fun getPlayer(): FakePlayer = player
}

class FakePlayer(private val name: String) {
    val messages = mutableListOf<String>()
    val cameraCalls = mutableListOf<String>()

    fun getName(): String = name

    fun getX(): Double = 1.0

    fun getY(): Double = 64.0

    fun getZ(): Double = -2.0

    fun getYaw(): Double = 0.0

    fun getHealthFraction(): Double = 0.5

    fun sendMessage(text: String) {
        messages += text
    }

    // Camera verbs are recorded, not sent: the real ones need a ServerPlayer and a client to receive the packet.
    fun cameraTo(x: Double, y: Double, z: Double, lookX: Double, lookY: Double, lookZ: Double, ticks: Int) {
        cameraCalls += "cameraTo(${listOf(x, y, z, lookX, lookY, lookZ, ticks).joinToString(",")})"
    }

    fun cameraTrack(actor: FakeNpc, ticks: Int) {
        cameraCalls += "cameraTrack(${actor.getDisplayName()},$ticks)"
    }

    fun cameraAttach(actor: FakeNpc, ticks: Int) {
        cameraCalls += "cameraAttach(${actor.getDisplayName()},$ticks)"
    }

    fun cameraFrame(x: Double, y: Double, z: Double, actors: Array<FakeNpc>, ticks: Int) {
        cameraCalls += "cameraFrame($x,$y,$z,[" + actors.joinToString(";") { it.getDisplayName() } + "],$ticks)"
    }

    fun cameraReset(ticks: Int) {
        cameraCalls += "cameraReset($ticks)"
    }

    fun cameraFov(fov: Double, ticks: Int) {
        cameraCalls += "cameraFov($fov,$ticks)"
    }

    fun cameraRoll(degrees: Double, ticks: Int) {
        cameraCalls += "cameraRoll($degrees,$ticks)"
    }

    fun cameraClip(enabled: Boolean) {
        cameraCalls += "cameraClip($enabled)"
    }
}
