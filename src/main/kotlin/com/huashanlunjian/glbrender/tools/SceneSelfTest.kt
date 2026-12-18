package com.huashanlunjian.glbrender.tools

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

fun main(args: Array<String>) {
    require(args.size <= 1) { "Usage: SceneSelfTestKt [repository-root]" }
    val root = (args.firstOrNull()?.let { Paths.get(it) } ?: Paths.get("")).toAbsolutePath().normalize()
    runSceneArtifactSelfTests()
    runPerformanceScriptTests(root)
    verifySceneEventRegistration(root)
    runChaseSceneRegressionTests(root)
    runDialogueSceneRegressionTests(root)
    runSoyoSceneRegressionTests(root)
    runSoyoSeatRegressionTests(root)
    runSoyoCafeRegressionTests(root)
    runAiSummitSceneRegressionTests(root)
    runAiBrawlSceneRegressionTests(root)
    println("sceneSelfTest PASS: artifact safety, scene contracts, cleanup, entry equivalence and negative controls")
}

private fun verifySceneEventRegistration(root: Path) {
    for ((show, part) in listOf("chase_168" to "tackle", "dialogue_sample" to "all", "soyo_route" to "sf04_b03", "soyo_seat_sample" to "all", "soyo_cafe" to "all", "ai_summit" to "all", "ai_brawl" to "all")) {
        val bundle = SceneArtifacts.build(root, show, part)
        val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
        val ordinary = runSceneRegression(bundle, source)
        val strict = runSceneRegression(bundle, "\"use strict\";\n$source")
        val nashornArguments = System.getProperty("nashorn.args")
        val configured = try {
            System.setProperty("nashorn.args", "-strict")
            runSceneRegression(bundle, source)
        } finally {
            if (nashornArguments == null) System.clearProperty("nashorn.args")
            else System.setProperty("nashorn.args", nashornArguments)
        }
        bundle.parts.forEach {
            compareScenePart(ordinary, strict, it)
            compareScenePart(ordinary, configured, it)
        }
        for (handler in listOf("interact", "death")) {
            val declaration = "var $handler;\n"
            check(source.indexOf(declaration) >= 0 && source.indexOf(declaration) == source.lastIndexOf(declaration)) {
                "event declaration mutation anchor changed: $handler"
            }
            val fixture = SceneHarness.create(bundle, "\"use strict\";\n" + source.replace(declaration, ""))
            fixture.expect(fixture.host.errored && fixture.output.any { "ReferenceError" in it && handler in it },
                "undeclared $handler was not rejected during initialization")
            fixture.expect(fixture.calls.isEmpty() && fixture.semantic.isEmpty() && fixture.host.stage.size == 0,
                "failed event registration started a performance")
            val failure = expectSceneFailure("undeclared $handler") { SceneHarness.validate(fixture, bundle.parts) }
            check("host failed" in failure.message.orEmpty()) { "missing event declaration failed for the wrong reason: $failure" }
        }
    }
    println("scene event registration PASS: init/tick before interact, default/directive/nashorn.args=-strict parity, undeclared interact/death rejected")
}

fun runChaseSceneRegressionTests(root: Path = Paths.get("").toAbsolutePath().normalize()) {
    val bundle = SceneArtifacts.build(root, "chase_168")
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val full = runSceneRegression(bundle, source)
    val migrationDurations = linkedMapOf("opening" to 86, "dialogue" to 98, "chase" to 56, "fight" to 428, "tackle" to 136)
    full.expect(full.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == 804,
        "initial migration no longer matches the 804-tick baseline")
    var migrationTick = 0L
    for ((part, duration) in migrationDurations) {
        val enter = full.semantic.single { it.data.sceneText("kind") == "enter" && it.data.sceneText("part") == part }
        full.expect(enter.tick == migrationTick, "migration entry expected $migrationTick, got ${enter.tick}", enter.tick, part)
        migrationTick += duration
    }
    val singles = mutableMapOf<String, SceneFixture>()
    for (part in bundle.definition.entries) {
        val selected = SceneArtifacts.build(root, bundle.show, part)
        val run = runSceneRegression(selected)
        singles[part] = run
        run.expect(run.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == migrationDurations.getValue(part),
            "migration single-part duration changed", part = part)
        compareScenePart(full, run, part)
    }
    for ((first, second) in bundle.definition.parts.zipWithNext()) {
        if (first !in bundle.definition.entries) continue
        val selected = SceneArtifacts.build(root, bundle.show, "$first,$second")
        val run = runSceneRegression(selected)
        compareScenePart(full, run, first)
        compareScenePart(full, run, second)
    }
    verifyChaseVocabulary(full)
    val tackle = SceneArtifacts.build(root, bundle.show, "tackle")
    verifyTackleStateControls(tackle)
    verifyImmediateBeatFailure(tackle)
    verifySceneLifecycle(tackle)
    verifyCastPreflight(tackle)
    val nearby = SceneArtifacts.build(root, bundle.show, "tackle", castMode = "nearby")
    runSceneRegression(nearby, names = listOf("Nearby A", "Nearby B"))
    val performance = SceneArtifacts.build(root, bundle.show, "tackle", rehearsal = false)
    val formal = SceneHarness.create(performance, Files.readString(performance.path))
    formal.interact()
    formal.advance(8)
    formal.interact(formal.actors[1])
    formal.expect(formal.semantic.none { it.data.sceneText("kind") == "finish" }, "formal performance was stopped by a second interact")
    formal.runToFinish()
    SceneHarness.validate(formal, performance.parts)

    val missingClose = source
        .replace("p.close(0, -1.6, 0, 1, 40);", "")
        .replace("p.close(1, 1.6, 0, -1, 40);", "")
    check(missingClose != source && "player.cameraFov(40, 4);" in missingClose) { "missing-close mutation did not retain the ending's 40-degree lens" }
    val missingCloseFailure = expectSceneFailure("missing dialogue closes") { runSceneRegression(bundle, missingClose) }
    check(missingCloseFailure.part == "dialogue" && "close" in missingCloseFailure.message.orEmpty()) { "missing close failed for the wrong reason: $missingCloseFailure" }

    val speedNeedle = "                actors[i].setClipSpeed(1.0);\n                actors[i].setAnimSpeed(clock);"
    check(source.indexOf(speedNeedle) >= 0 && source.indexOf(speedNeedle) == source.lastIndexOf(speedNeedle)) { "pair speed mutation anchor changed" }
    val dirtySpeed = source.replace(speedNeedle,
        "                if (i === 0) actors[i].setClipSpeed(1.0);\n                actors[i].setAnimSpeed(clock);")
    val speedFailure = expectSceneFailure("1.15 x 0.9 speed contamination") { runSceneRegression(bundle, dirtySpeed) }
    check(speedFailure.part == "tackle" && speedFailure.tick == 668L && speedFailure.localTick == 0L &&
        "1.035" in speedFailure.message.orEmpty()) { "speed contamination was not measured at tackle +0 as 1.035: $speedFailure" }

    val broken = SceneHarness.create(bundle, source + "\nfunction syntax_broken( {\n")
    broken.interact()
    val syntaxFailure = expectSceneFailure("syntax error") { SceneHarness.validate(broken, bundle.parts) }
    check(broken.host.errored && "host failed" in syntaxFailure.message.orEmpty()) { "syntax error did not latch the real host" }
    check(broken.calls.none { it.actor != null || it.method.startsWith("camera") }) { "syntax failure wrote to actors or camera" }

    val adjustedLens = source
        .replace("p.close(0, -1.6, 0, 1, 40);", "p.close(0, -1.6, 0, 1, 43);")
        .replace("p.close(1, 1.6, 0, -1, 40);", "p.close(1, 1.6, 0, -1, 43);")
    check(adjustedLens != source) { "lens mutation did not change source" }
    runSceneRegression(bundle, adjustedLens)
    verifySceneProofFailures(tackle)
    println("chase scene PASS: full=804; entries=${singles.keys.joinToString(",")}; adjacent parts, restart/stop/death/cast and mutation controls")
}

private fun runDialogueSceneRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "dialogue_sample")
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val arrived = runSceneRegression(bundle, source)
    arrived.expect(arrived.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == 60,
        "second show duration changed")
    val move = arrived.semantic.singleOrNull { it.data.sceneText("kind") == "move" && it.data.sceneText("result") == "arrived" }
        ?: arrived.fail("second show did not observe move arrival")
    arrived.expect(move.tick == 3L, "fixture arrival should be observed at tick 3, got ${move.tick}", move.tick)
    arrived.expect(arrived.calls.any { it.tick == 0L && it.method == "walkTo" }, "second show did not start its gate at tick zero")
    arrived.expect(arrived.semantic.none { it.tick < 3L && it.data.sceneText("kind") == "line" }, "line passed movement gate before actual fixture arrival")
    val actor = arrived.frames.single { it.tick == 3L }.actors[0]
    val destination = arrived.calls.first { it.method == "walkTo" }.arguments.take(3).map { (it as Number).toDouble() }
    arrived.expect(arrived.frames.first().actors[0].position != destination, "movement sample started on its destination")
    arrived.expect(actor.position == destination && actor.moveState == "arrived", "fixture did not update position on arrival", 3)
    for ((scenario, expectedTick, detail) in listOf(
        Triple(SceneMoveScenario.BLOCKED, 3L, "受阻"),
        Triple(SceneMoveScenario.NEVER_ARRIVE, 20L, "超时"),
        Triple(SceneMoveScenario.ARRIVE_SHORT, 3L, "偏差"),
    )) {
        val fixture = SceneHarness.create(bundle, source, scenario = scenario)
        fixture.interact()
        fixture.runToFinish()
        val failure = expectSceneFailure("movement $scenario") { SceneHarness.validate(fixture, bundle.parts) }
        fixture.expect(!fixture.host.errored, "caught movement failure should be detected through finish reason, not host.errored")
        val finish = fixture.semantic.single { it.data.sceneText("kind") == "finish" }
        fixture.expect(finish.tick == expectedTick && finish.data.sceneText("reason") == "error" && finish.data.sceneText("detail").orEmpty().contains(detail),
            "movement failure missing reason/timing: ${finish.data}", finish.tick)
        fixture.expect(failure.part == "dialogue", "movement failure did not identify its part")
        fixture.expect(fixture.semantic.none { it.data.sceneText("kind") == "line" }, "failed gate leaked dialogue")
        fixture.expect(fixture.director.messages.any { detail in it }, "movement failure was not reported to director")
        fixture.expect(fixture.host.stage.size == 0, "movement failure leaked scheduled tasks")
        SceneHarness.validateRestored(fixture)
        SceneHarness.assertQuiescent(fixture, 80)
    }
    println("dialogue sample PASS: shared shots/lines, three-tick fixture arrival, blocked/timeout/short-arrival abort and cleanup")
}

internal fun runSceneRegression(
    bundle: SceneBundle,
    source: String = Files.readString(bundle.path, StandardCharsets.UTF_8),
    names: List<String> = bundle.definition.actors,
): SceneFixture {
    val fixture = SceneHarness.create(bundle, source, names)
    fixture.interact()
    fixture.runToFinish()
    SceneHarness.validate(fixture, bundle.parts)
    SceneHarness.assertQuiescent(fixture)
    return fixture
}

internal fun expectSceneFailure(label: String, action: () -> Unit): SceneCheckFailure {
    try {
        action()
    } catch (failure: SceneCheckFailure) {
        return failure
    }
    error("negative control incorrectly passed: $label")
}

internal fun compareScenePart(reference: SceneFixture, candidate: SceneFixture, part: String) {
    fun entry(run: SceneFixture): Long = run.semantic.single {
        it.data.sceneText("kind") == "enter" && it.data.sceneText("part") == part
    }.tick
    fun end(run: SceneFixture, entry: Long): Long = run.semantic.first {
        it.tick > entry && it.data.sceneText("kind") in setOf("enter", "finish")
    }.tick
    val referenceStart = entry(reference)
    val candidateStart = entry(candidate)
    val referenceEnd = end(reference, referenceStart)
    val candidateEnd = end(candidate, candidateStart)
    candidate.expect(referenceEnd - referenceStart == candidateEnd - candidateStart, "cold/continuous part durations differ", candidateStart, part)
    val referenceFrame = reference.frames.single { it.tick == referenceStart }
    val candidateFrame = candidate.frames.single { it.tick == candidateStart }
    candidate.expect(referenceFrame.actors == candidateFrame.actors && referenceFrame.camera == candidateFrame.camera,
        "cold/continuous entry states differ: expected=${sceneJson(referenceFrame.actors.map { it.json() })}; actual=${sceneJson(candidateFrame.actors.map { it.json() })}", candidateStart, part)
    fun semantic(run: SceneFixture): List<JsonElement> = run.semantic.filter {
        it.data.sceneText("part") == part && it.data.sceneText("kind") !in setOf("start", "enter", "finish", "scope")
    }.map { kotlinx.serialization.json.JsonObject(it.data - "tick") }
    candidate.expect(semantic(reference) == semantic(candidate), "cold/continuous semantic beats differ", candidateStart, part)
    fun raw(run: SceneFixture, start: Long, end: Long): List<JsonElement> = run.calls.filter {
        it.tick > start && it.tick < end
    }.map { call ->
        buildJsonObject {
            put("local", call.tick - start)
            put("subject", call.subject)
            put("method", call.method)
            put("args", sceneJson(call.arguments))
            call.actor?.let { put("actor", it.json()) }
            call.camera?.let { put("camera", it.json()) }
        }
    }
    val expectedCalls = raw(reference, referenceStart, referenceEnd)
    val actualCalls = raw(candidate, candidateStart, candidateEnd)
    val difference = expectedCalls.zip(actualCalls).indexOfFirst { (a, b) -> a != b }
    candidate.expect(expectedCalls == actualCalls,
        "cold/continuous raw calls differ at $difference: expected=${expectedCalls.getOrNull(difference)}, actual=${actualCalls.getOrNull(difference)}, counts=${expectedCalls.size}/${actualCalls.size}", candidateStart, part)
}

private fun verifyChaseVocabulary(fixture: SceneFixture) {
    val actual = fixture.calls
    fixture.actors.forEach { actor ->
        fixture.expect(actual.any { it.subject == actor.getUuid() && it.method == "teleport" }, "actor was never positioned")
        fixture.expect(actual.any { it.subject == actor.getUuid() && it.method == "setSprint" && it.arguments.firstOrNull() == true }, "actor was never told to sprint")
        fixture.expect(actual.any { it.subject == actor.getUuid() && it.method == "walkToActor" }, "actor never received a partner approach")
        fixture.expect(actual.any { it.subject == actor.getUuid() && it.method == "walkRelative" }, "actor never received a give-ground cue")
    }
    val expectedClips = listOf("fight_stance", "jab", "cross", "hook", "uppercut", "roundhouse", "spin_kick", "block", "dodge", "stagger", "knee")
    fixture.expect(expectedClips.all { name -> actual.any { it.method == "playClip" && it.arguments.firstOrNull() == name } }, "fight skipped a clip cue")
    fixture.expect(actual.count { it.method == "attack" } >= 3, "fight skipped attack requests; no physical hits are inferred")
    fixture.expect(actual.any { it.method == "cameraFrame" && (it.arguments.getOrNull(3) as? List<*>)?.size == 2 }, "two-shot never targeted both actors")
}

private fun verifyTackleStateControls(bundle: SceneBundle) {
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val anchor = "                p.after(33, function () {"
    check(source.indexOf(anchor) >= 0 && source.indexOf(anchor) == source.lastIndexOf(anchor))
    val missed = mutableListOf<String>()
    for ((label, beat, mutation) in listOf(
        Triple("clip changed mid-pair", 20, "a.playClip(\"jab\", \"once\");"),
        Triple("pair phase changed", 20, "b.syncClip(0.5);"),
        Triple("pair restarted", 20, "a.playClip(\"tackle_face_down\", \"once\");"),
        Triple("pair reseeked", 20, "b.syncClip(0.0);"),
        Triple("freeze released early", 90, "a.setAnimPaused(false);"),
        Triple("freeze clip changed", 90, "a.playClip(\"jab\", \"once\");"),
    )) {
        val mutated = source.replace(anchor, "                p.after($beat, function () { $mutation });\n$anchor")
        val failure = try {
            runSceneRegression(bundle, mutated)
            null
        } catch (caught: SceneCheckFailure) {
            caught
        }
        if (failure == null) missed += label else check(failure.part == "tackle" && failure.tick == beat.toLong()) {
            "$label failed at the wrong checkpoint: $failure"
        }
    }
    check(missed.isEmpty()) { "tackle state controls missed mutations: ${missed.joinToString()}" }
    println("tackle state controls PASS: clip/phase continuity and held freeze reject mutations")
}

private fun verifyImmediateBeatFailure(bundle: SceneBundle) {
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val anchor = "                p.after(33, function () {"
    check(source.indexOf(anchor) >= 0 && source.indexOf(anchor) == source.lastIndexOf(anchor))
    val mutated = source.replace(anchor,
        "                p.after(0, function () { throw new Error(\"immediate beat failed\"); });\n" +
        "                p.after(0, function () { p.line(0, \"MUST_NOT_RUN\", 1); });\n" + anchor)
    val fixture = SceneHarness.create(bundle, mutated)
    fixture.interact()
    val failure = expectSceneFailure("immediate beat failure") { SceneHarness.validate(fixture, bundle.parts) }
    fixture.expect(!fixture.host.errored && failure.part == "tackle", "immediate failure escaped the scene guard")
    fixture.expect(fixture.host.stage.size == 0, "a stopped part queued callbacks after an immediate failure")
    fixture.expect(fixture.calls.none { "MUST_NOT_RUN" in it.arguments }, "a stopped part ran another zero-delay beat")
    SceneHarness.validateRestored(fixture)
    SceneHarness.assertQuiescent(fixture, 180)
}

internal fun verifySceneLifecycle(bundle: SceneBundle) {
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val replay = SceneHarness.create(bundle, source)
    replay.interact()
    replay.runToFinish()
    SceneHarness.validate(replay, bundle.parts)
    SceneHarness.assertQuiescent(replay)
    val index = replay.semantic.size
    replay.interact(replay.actors[1])
    replay.runToFinish()
    SceneHarness.validate(replay, bundle.parts, startIndex = index)
    SceneHarness.assertQuiescent(replay)
    replay.expect(replay.semantic.count { it.data.sceneText("kind") == "start" } == 2, "second take did not start exactly once")
    replay.expect(replay.calls.count { it.method == "cameraReset" } == 2, "normal completion did not return camera exactly once per take")

    val stopped = SceneHarness.create(bundle, source)
    stopped.interact()
    stopped.advance(80)
    stopped.interact(stopped.actors[1], stopped.visitor)
    stopped.expect(stopped.semantic.none { it.data.sceneText("kind") == "finish" }, "other player stopped the rehearsal")
    stopped.expect(stopped.semantic.count { it.data.sceneText("kind") == "start" } == 1, "other player restarted the rehearsal")
    stopped.interact(stopped.actors[1])
    SceneHarness.validate(stopped, bundle.parts, "stopped")
    stopped.expect(stopped.calls.count { it.method == "cameraReset" } == 1, "director stop reset camera more than once")
    stopped.actors.forEach { actor ->
        stopped.expect(stopped.calls.count { it.subject == actor.getUuid() && it.method == "releaseMovement" } == 1,
            "director stop did not release actor exactly once")
    }
    SceneHarness.assertQuiescent(stopped, 180)
    val stoppedIndex = stopped.semantic.size
    stopped.interact()
    stopped.runToFinish()
    SceneHarness.validate(stopped, bundle.parts, startIndex = stoppedIndex)
    SceneHarness.assertQuiescent(stopped)

    val died = SceneHarness.create(bundle, source)
    died.interact()
    died.advance(80)
    died.death(died.actors[0])
    SceneHarness.validate(died, bundle.parts, "death")
    died.actors[0].hp = 1.0e9
    SceneHarness.validateRestored(died)
    died.actors[0].hp = 0.0
    val deathCalls = died.calls.size
    died.death(died.actors[0])
    died.expect(died.calls.size == deathCalls, "repeated death cleaned the same take twice")
    SceneHarness.assertQuiescent(died, 180)
    died.actors[0].hp = 1.0e9
    val deathIndex = died.semantic.size
    died.interact()
    died.runToFinish()
    SceneHarness.validate(died, bundle.parts, startIndex = deathIndex)
    SceneHarness.assertQuiescent(died)
}

internal fun verifyCastPreflight(bundle: SceneBundle) {
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val a = bundle.definition.actors[0]
    val b = bundle.definition.actors[1]
    for (names in listOf(listOf(a), listOf(a, b, b), listOf(a, a, b))) {
        val fixture = SceneHarness.create(bundle, source, names)
        fixture.interact()
        fixture.advance(5)
        fixture.expect(!fixture.host.errored, "cast preflight errored instead of reporting failure")
        fixture.expect(fixture.semantic.none { it.data.sceneText("kind") == "start" }, "bad cast started a scene")
        fixture.expect(fixture.calls.none { it.actor != null || it.method.startsWith("camera") }, "bad cast wrote actors or stole camera")
        fixture.expect(fixture.host.stage.size == 0 && fixture.director.messages.isNotEmpty(), "bad cast was not reported without tasks")
    }
}

private fun verifySceneProofFailures(bundle: SceneBundle) {
    val directory = Files.createTempDirectory("scene-check-proof-")
    try {
        val artifact = directory.resolve("scene.js")
        Files.copy(bundle.path, artifact)
        val isolated = bundle.copy(path = artifact)
        val proof = SceneHarness.check(isolated)
        check(Json.parseToJsonElement(Files.readString(proof)).jsonObject.sceneText("passed") == "true")
        Files.writeString(artifact, "\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND)
        val tamper = expectSceneFailure("tampered checked artifact") { SceneHarness.check(isolated) }
        check(tamper.part == "artifact")
        val failed = Json.parseToJsonElement(Files.readString(proof)).jsonObject
        check(failed.sceneText("passed") == "false" && failed["errors"]!!.jsonArray.isNotEmpty()) { "tampering left a stale passing proof" }
        val undeclared = Files.readString(bundle.path, StandardCharsets.UTF_8).replace("var interact;\n", "")
        Files.writeString(artifact, undeclared, StandardCharsets.UTF_8)
        val undeclaredBundle = isolated.copy(sha256 = sceneSha256(Files.readAllBytes(artifact)))
        val registration = expectSceneFailure("event registration proof") { SceneHarness.check(undeclaredBundle) }
        check("strict-load preflight failed" in registration.message.orEmpty() && "interact" in registration.message.orEmpty()) {
            "undeclared event failed for the wrong reason: $registration"
        }
        val rejected = Json.parseToJsonElement(Files.readString(proof)).jsonObject
        check(rejected.sceneText("passed") == "false" && rejected.sceneText("sha256") == undeclaredBundle.sha256) {
            "event registration failure left a stale passing proof"
        }
        Files.writeString(artifact, "function broken( {", StandardCharsets.UTF_8)
        val invalid = isolated.copy(sha256 = sceneSha256(Files.readAllBytes(artifact)))
        expectSceneFailure("syntax report") { SceneHarness.check(invalid) }
        val syntax = Json.parseToJsonElement(Files.readString(proof)).jsonObject
        check(syntax.sceneText("passed") == "false" && syntax.sceneText("sha256") == invalid.sha256) { "syntax failure did not write a new report" }
        check(Files.isRegularFile(directory.resolve("trace.json"))) { "failure trace was not written" }
    } finally {
        Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
}

private fun runAiSummitSceneRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "ai_summit")
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val full = runSceneRegression(bundle, source)
    val expectedDurations = linkedMapOf("opening" to 110, "stroll" to 150, "showcase" to 160, "dialogue" to 130, "finale" to 110)
    val totalTicks = expectedDurations.values.sum()
    full.expect(full.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == totalTicks,
        "ai_summit total duration changed from $totalTicks")

    // Verify all 12 built-in animations of Kemei/Xiaochai are exercised across the 5 acts
    val playedClips = full.calls.filter { it.method == "playClip" }.mapNotNull { it.arguments.firstOrNull()?.toString() }.toSet()
    val requiredClips = setOf(
        "happy", "head_nod_yes", "idle", "look_around", "sad_idle", "shaking_head_no",
        "sitting_idle", "talking", "thankful", "thinking", "walking", "waving",
    )
    check(requiredClips.all { it in playedClips }) {
        "ai_summit missed built-in clips: missing=${requiredClips - playedClips}, played=$playedClips"
    }

    // Verify every single-part entry runs cleanly and matches its duration
    for ((part, duration) in expectedDurations) {
        val selected = SceneArtifacts.build(root, bundle.show, part)
        val run = runSceneRegression(selected)
        run.expect(run.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == duration,
            "ai_summit single-part $part duration mismatch", part = part)
    }

    // Verify lifecycle (restart, stop mid-show, actor death) and cast preflight
    val showcase = SceneArtifacts.build(root, bundle.show, "showcase")
    verifySceneLifecycle(showcase)
    verifyCastPreflight(showcase)

    // Verify 16-actor full-cast guest interaction (leads + 14 AI guests) and complete visual cleanup
    val all16Names = listOf(
        "克妹", "小柴",
        "DeepSeek 4K", "大肥鱼", "ChatGPT成年", "Claude成年",
        "DeepSeek V7", "Claude V3", "GPT V2", "Gemini V2",
        "GLM V1", "Grok V1", "Qwen V1", "Kimi V1", "MiniMax V2", "豆包 V2",
    )
    val ensemble = runSceneRegression(bundle, source, names = all16Names)
    val ds4kUuid = ensemble.actors.first { it.getDisplayName() == "DeepSeek 4K" }.getUuid()
    val fishUuid = ensemble.actors.first { it.getDisplayName() == "大肥鱼" }.getUuid()
    check(ensemble.calls.any { it.subject == ds4kUuid && it.method == "setGlow" && it.arguments.firstOrNull() == true }) {
        "DeepSeek 4K guest was not spotlighted during showcase"
    }
    check(ensemble.calls.any { it.subject == fishUuid && it.method == "bubble" }) {
        "Dafeiyu guest did not speak during showcase"
    }
    check(ensemble.calls.lastOrNull { it.subject == ds4kUuid && it.method == "setGlow" }?.arguments?.firstOrNull() == false) {
        "DeepSeek 4K guest glow was not restored at finish"
    }
    check(ensemble.calls.lastOrNull { it.subject == fishUuid && it.method in setOf("playClip", "clearClip") }?.method == "clearClip") {
        "Dafeiyu rigged guest clip was not cleared at finish"
    }
    println("ai_summit scene PASS: full=$totalTicks ticks, 12/12 clips covered, 5/5 entries, 16-actor guest ensemble & cleanup")
}

/**
 * `ai_brawl` is the zero-damage group-brawl regulation: seven rigged fighters trade random attacks,
 * roll for a defensive stance, and fall back to the `death` clip plus a self-recovery when they fail.
 * These checks pin the three properties that make that claim true rather than merely plausible.
 */
private fun runAiBrawlSceneRegressionTests(root: Path) {
    val bundle = SceneArtifacts.build(root, "ai_brawl")
    val source = Files.readString(bundle.path, StandardCharsets.UTF_8)
    val fighterNames = listOf(
        "千早爱音", "丰川祥子", "长崎素世", "若叶睦", "DeepSeek V7", "DeepSeek 4K", "大肥鱼",
    )
    val brawl = runSceneRegression(bundle, source, names = fighterNames)
    val expectedTicks = 90 + 660 + 130
    brawl.expect(
        brawl.semantic.single { it.data.sceneText("kind") == "finish" }.data.sceneInt("tick") == expectedTicks,
        "ai_brawl total duration changed from $expectedTicks",
    )

    // 1. Pure roleplay: no real attack may ever be issued, so no fighter can lose health.
    val attacks = brawl.calls.filter { it.method == "attack" }
    check(attacks.isEmpty()) { "ai_brawl must never call attack() (zero damage), found ${attacks.size}" }

    // 2. Only the shared 25-clip library vocabulary may be requested, and every fighter must take part.
    val libraryClips = setOf(
        "attack", "dance", "dash_leap", "death", "idle", "jump", "land", "leap", "run", "sleep", "swim",
        "walk", "tackle_face_down", "tackled_on_back", "fight_stance", "jab", "cross", "hook", "uppercut",
        "roundhouse", "spin_kick", "block", "dodge", "stagger", "knee",
    )
    val clipCalls = brawl.calls.filter { it.method == "playClip" }
    val playedClips = clipCalls.mapNotNull { it.arguments.firstOrNull()?.toString() }.toSet()
    check(playedClips.all { it in libraryClips }) {
        "ai_brawl requested clips outside the shared 25-clip library: ${playedClips - libraryClips}"
    }
    val moveClips = setOf("jab", "cross", "hook", "uppercut", "roundhouse", "spin_kick", "knee", "attack")
    check(playedClips.count { it in moveClips } >= 3) {
        "ai_brawl only reached ${playedClips.intersect(moveClips)} attack clips; the random pool is not being sampled"
    }
    val actorUuids = brawl.actors.map { it.getUuid() }.toSet()
    val playedOn = clipCalls.map { it.subject }.toSet()
    check(actorUuids.all { it in playedOn }) {
        "some of the seven fighters never received a clip: ${actorUuids - playedOn}"
    }
    // The shuffled rotation must give every one of the seven an actual attack turn, not just a stance pose.
    val rounds = brawl.semantic.filter { it.data.sceneText("kind") == "round" }
    val charges = brawl.semantic.filter { it.data.sceneText("kind") == "charge" }
    val aborts = brawl.semantic.filter { it.data.sceneText("kind") == "charge_abort" }
    val attackers = rounds.mapNotNull { it.data.sceneText("attacker") }.toSet()
    check(attackers.size >= 5) {
        "the random draw only ever picked ${attackers.size} distinct attackers: $attackers"
    }
    val defenders = rounds.mapNotNull { it.data.sceneText("defender") }.toSet()
    check(defenders.size >= 3) { "attacks only ever landed on ${defenders.size} distinct targets: $defenders" }
    check(charges.size == rounds.size + aborts.size) {
        "every exchange must be preceded by a charge: charges=${charges.size} rounds=${rounds.size} aborts=${aborts.size}"
    }

    // 3b. "Must close in first": at the exact tick an attack lands, the pair has to be inside STRIKE_RANGE.
    val strikeRange = 1.35
    for (event in rounds) {
        val attackerName = event.data.sceneText("attacker") ?: continue
        val defenderName = event.data.sceneText("defender") ?: continue
        val frame = brawl.frames.lastOrNull { it.tick <= event.tick } ?: continue
        val a = frame.actors.first { it.name == attackerName }
        val d = frame.actors.first { it.name == defenderName }
        val dx = a.position[0] - d.position[0]
        val dz = a.position[2] - d.position[2]
        val distance = kotlin.math.sqrt(dx * dx + dz * dz)
        brawl.expect(distance <= strikeRange + 0.02, "$attackerName struck $defenderName from $distance blocks (> $strikeRange)", event.tick)
        val reported = event.data.sceneText("distance")?.toDoubleOrNull()
        brawl.expect(reported != null && reported <= strikeRange + 0.02, "round reported distance $reported", event.tick)
    }

    // 3. Both random branches really fire: a defended exchange, and a knockdown that recovers.
    check("block" in playedClips) { "ai_brawl never reached the defensive branch (no block was played)" }
    val knocks = brawl.semantic.filter { it.data.sceneText("kind") == "knockdown" }
    val revives = brawl.semantic.filter { it.data.sceneText("kind") == "revive" }
    val recovered = brawl.semantic.filter { it.data.sceneText("kind") == "recovered" }
    check(knocks.isNotEmpty()) { "ai_brawl produced no knockdown at all" }
    check("death" in playedClips) { "ai_brawl knockdown did not use the death clip" }
    check(revives.size == knocks.size && recovered.size == knocks.size) {
        "ai_brawl down/up mismatch: knocked=${knocks.size} revived=${revives.size} recovered=${recovered.size}"
    }

    // 4. Every fighter is handed back clean: last clip instruction per actor is a clearClip.
    for (actor in brawl.actors) {
        val last = brawl.calls.lastOrNull { it.subject == actor.getUuid() && it.method in setOf("playClip", "clearClip") }
        check(last?.method == "clearClip") {
            "${actor.getDisplayName()} left a clip behind at finish: ${last?.method} ${last?.arguments}"
        }
    }

    // 5. Stopping mid-brawl must also clean up the guest fighters, not just the two role actors.
    val midStop = SceneHarness.create(bundle, source, fighterNames)
    midStop.interact()
    midStop.advance(90 + 200)
    midStop.interact()
    SceneHarness.validate(midStop, bundle.parts, finishReason = "stopped")
    SceneHarness.assertQuiescent(midStop)
    for (actor in midStop.actors) {
        val last = midStop.calls.lastOrNull { it.subject == actor.getUuid() && it.method in setOf("playClip", "clearClip") }
        check(last?.method == "clearClip") {
            "${actor.getDisplayName()} kept its clip after a mid-brawl stop: ${last?.method} ${last?.arguments}"
        }
    }
    check(midStop.calls.none { it.method == "attack" }) { "ai_brawl mid-stop run issued an attack()" }

    println(
        "ai_brawl scene PASS: $expectedTicks ticks, ${attackers.size}/7 distinct attackers, ${defenders.size} targets, " +
            "${rounds.size} exchanges (${aborts.size} charges fell short), ${knocks.size} knockdown+recovery, " +
            "every strike landed inside $strikeRange blocks, zero attack() calls, guest cleanup verified",
    )
}
