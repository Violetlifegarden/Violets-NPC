package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.npc.script.PerformanceScripts
import java.nio.file.Files
import java.nio.file.Path

internal fun runPerformanceScriptTests(root: Path) {
    val show = "last_train"
    val folder = root.resolve("examples/performances/$show")
    val full = SceneArtifacts.build(root, show)
    val packed = runSceneRegression(full)
    val source = PerformanceScripts.read(folder)
    check(full.version == source.version && full.parts == source.selected)
    val native = SceneFixture(source.actors, repository = root, show = show, durations = source.durations).load(source.program)
    native.interact()
    native.runToFinish()
    SceneHarness.validate(native, full.parts)
    check(native.tick == 340L && native.semantic == packed.semantic && native.calls == packed.calls)
    SceneHarness.assertQuiescent(native)
    verifySceneLifecycle(full)
    verifyCastPreflight(full)
    val adjacent = SceneArtifacts.build(root, show, "signal,departure")
    val cold = runSceneRegression(adjacent)
    for (part in adjacent.parts) compareScenePart(packed, cold, part)
    for (selection in listOf("departure", "signal,platform", "platform,departure", "signal,signal", "missing")) {
        check(runCatching { PerformanceScripts.read(folder, selection) }.isFailure) { "Accepted selection: $selection" }
    }
    val temporary = Files.createTempDirectory("performance-test-")
    try {
        testPerformanceDiscovery(temporary)
        val proof = SceneHarness.check(full)
        val target = temporary.resolve("conflict")
        Files.createDirectories(target.resolve("active"))
        Files.writeString(target.resolve("active/performance.json"), "{}")
        val conflict = runCatching { SceneArtifacts.deploy(full, target, proof) }.exceptionOrNull()
        check("Other enabled scene scripts" in conflict?.message.orEmpty() && !Files.exists(target.resolve("scene.active.js")))
        val active = SceneArtifacts.deploy(full, temporary.resolve("release"), proof)
        check(Files.mismatch(active, full.path) == -1L)
    } finally {
        Files.walk(temporary).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
    println("performance scripts PASS: native/packed parity, handoff, partial rehearsal, malformed packages, reload, long clock")
}

private fun testPerformanceDiscovery(directory: Path) {
    val folder = directory.resolve("long_show")
    val scripts = Files.createDirectories(folder.resolve("parts"))
    val manifest = folder.resolve("performance.json")
    val definition = """{"title":"Long show","actors":["A","B"],"parts":[{"id":"z","ticks":2},{"id":"a","ticks":20001}]}"""
    for ((bad, reason) in listOf(
        definition.replace("\"a\"", "\"Z\"") to "Duplicate or reserved part",
        definition.replace("\"z\"", "\"../z\"") to "Invalid parts",
        definition.replace(":2}", ":0}") to "ticks must be positive",
        definition.replace("\"B\"", "\"a\"") to "two distinct actor names",
    )) {
        Files.writeString(manifest, bad)
        val failure = runCatching { PerformanceScripts.read(folder) }.exceptionOrNull()
        check(reason in failure?.message.orEmpty()) { "Expected '$reason' for $bad, got $failure" }
    }
    Files.writeString(manifest, definition)
    Files.writeString(scripts.resolve("z.js"), """
        if (p.state.clue) throw new Error('stale state');
        var local = 'first';
        p.after(1, function () { p.state.clue = local; });
        p.after(3, function () { throw new Error('old callback'); });
    """.trimIndent())
    check(PerformanceScripts.read(folder, "z").selected == listOf("z"))
    check(runCatching { PerformanceScripts.read(folder) }.exceptionOrNull()?.message?.contains("a.js") == true)
    val last = scripts.resolve("a.js")
    Files.writeString(last, """
        if (typeof local !== 'undefined' || p.state.clue !== 'first') throw new Error('bad handoff');
        if (typeof Java !== 'undefined') throw new Error('sandbox disabled');
        p.after(20000, function () { p.line(1, 'arrived', 1); });
    """.trimIndent())
    val show = PerformanceScripts.read(folder)
    val fixture = SceneFixture(show.actors, repository = directory, show = "long_show", durations = show.durations).load(show.program)
    repeat(2) {
        val start = fixture.tick
        val index = fixture.semantic.size
        fixture.interact()
        fixture.runToFinish()
        SceneHarness.validate(fixture, show.selected, startIndex = index)
        check(fixture.tick == start + 20003 && fixture.calls.any { it.method == "bubble" && it.tick == start + 20002 })
        check(fixture.frames.size < 12) { "Idle ticks were unnecessarily captured" }
    }
    Files.writeString(last, "p.after(4, function () { throw new Error('bad cue'); });")
    val changed = PerformanceScripts.read(folder)
    check(changed.version != show.version)
    val failed = SceneFixture(show.actors, repository = directory, show = "long_show").load(changed.program)
    failed.interact()
    failed.runToFinish()
    SceneHarness.validate(failed, show.selected, "error")
    check(failed.tick == 6L && "bad cue" in failed.semantic.last().data.sceneText("detail").orEmpty())
    SceneHarness.assertQuiescent(failed)

    Files.writeString(scripts.resolve("draft.js"), "broken(")
    Files.writeString(Files.createDirectories(directory.resolve("helpers")).resolve("unused.js"), "broken(")
    val broken = directory.resolve("bad_show")
    Files.createDirectories(broken.resolve("parts"))
    Files.writeString(broken.resolve("performance.json"), definition)
    Files.writeString(broken.resolve("parts/z.js"), "p.line(0, 'must not start', 1);")
    Files.writeString(broken.resolve("parts/a.js"), "var broken = ;")
    val invalid = SceneFixture(show.actors, repository = directory, show = "bad_show").load(PerformanceScripts.read(broken).program)
    check(invalid.host.errored && invalid.output.single().contains("bad_show/parts/a.js") && invalid.calls.isEmpty())
    Files.writeString(directory.resolve("legacy.js"), "function interact(e) { print('legacy'); }")
    val hosts = GlbNpcScripts.loadWorldScripts(directory)
    check(hosts.map { it.name } == listOf("legacy.js", "long_show"))
    val event = SceneEvent(fixture.actors.first(), fixture.director)
    hosts.forEach { it.fire("interact", event) }
    check(hosts.first().console() == listOf("legacy") && hosts.last().stage.size > 0)
    hosts.forEach { it.close() }
    val old = hosts.last()
    check(old.stage.size == 0 && old.console().last().contains("stopped"))
    SceneHarness.validateRestored(fixture)
    val calls = fixture.calls.size
    old.fire("interact", event)
    old.tickStage()
    check(fixture.calls.size == calls)
}
