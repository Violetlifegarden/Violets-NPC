package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.GlbScriptEngines
import com.huashanlunjian.glbrender.npc.script.GlbScriptHost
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

    println("scriptSelfTest PASS: engine=" + GlbScriptEngines.JAVASCRIPT + ", events=init/tick/interact, sandbox=no-java")
}

class FakeEvent(private val npc: FakeNpc) {
    constructor(name: String = "Violet") : this(FakeNpc(name))

    fun getNpc(): FakeNpc = npc
}

class FakeNpc(private val name: String) {
    val said = mutableListOf<String>()

    fun getUuid(): String = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

    fun getDisplayName(): String = name

    fun getX(): Double = 0.0

    fun getZ(): Double = 0.0

    fun say(text: String) {
        said += text
    }
}

class FakeInteractEvent(private val npc: FakeNpc, private val player: FakePlayer) {
    fun getNpc(): FakeNpc = npc

    fun getPlayer(): FakePlayer = player
}

class FakePlayer(private val name: String) {
    val messages = mutableListOf<String>()

    fun getName(): String = name

    fun sendMessage(text: String) {
        messages += text
    }
}
