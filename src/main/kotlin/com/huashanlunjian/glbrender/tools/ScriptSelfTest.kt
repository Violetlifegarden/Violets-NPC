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
    check(exampleNpc.actions == listOf("lookAtPlayer(Steve)")) {
        "per-NPC example lookAtPlayer missing: ${exampleNpc.actions}"
    }
    check(examplePlayer.messages.single() == "[Violet] 你好，Steve！") {
        "per-NPC example sendMessage missing: ${examplePlayer.messages}"
    }

    // Action API: every layer-1 method is reachable from JS with its documented argument shapes. In particular
    // walkTo has to accept both 3 (default speed) and 4 arguments, which is why it carries @JvmOverloads.
    val actionNpc = FakeNpc("Violet")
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
                npc.walkToPlayer(player);
                npc.stopMoving();
                npc.lookAt(0, 65, 10);
                npc.lookAtPlayer(player);
                npc.playClip("Wave");
                npc.clearClip();
                npc.teleport(4, 70, 4);
                npc.releaseMovement();
            }
            """.trimIndent(),
        ),
    ) { demoLines += it }
    actions.fire("init", FakeInteractEvent(actionNpc, FakePlayer("Steve")))
    check(!actions.errored) { "action API script failed: $demoLines" }
    check(
        actionNpc.actions == listOf(
            "walkTo(1.5,64.0,-3.5,1.0)",
            "walkTo(2.0,64.0,2.0,1.5)",
            "walkToPlayer(Steve)",
            "stopMoving()",
            "lookAt(0.0,65.0,10.0)",
            "lookAtPlayer(Steve)",
            "playClip(Wave)",
            "clearClip()",
            "teleport(4.0,70.0,4.0)",
            "releaseMovement()",
        ),
    ) { "action API dispatch wrong: ${actionNpc.actions}" }

    println("scriptSelfTest PASS: engine=" + GlbScriptEngines.JAVASCRIPT + ", events=init/tick/interact, sandbox=no-java")
}

class FakeEvent(private val npc: FakeNpc) {
    constructor(name: String = "Violet") : this(FakeNpc(name))

    fun getNpc(): FakeNpc = npc
}

class FakeNpc(private val name: String) {
    val said = mutableListOf<String>()
    val actions = mutableListOf<String>()

    fun getUuid(): String = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

    fun getDisplayName(): String = name

    fun getX(): Double = 0.0

    fun getZ(): Double = 0.0

    fun say(text: String) {
        said += text
    }

    @JvmOverloads
    fun walkTo(x: Double, y: Double, z: Double, speed: Double = 1.0) {
        actions += "walkTo($x,$y,$z,$speed)"
    }

    fun stopMoving() {
        actions += "stopMoving()"
    }

    fun releaseMovement() {
        actions += "releaseMovement()"
    }

    fun lookAt(x: Double, y: Double, z: Double) {
        actions += "lookAt($x,$y,$z)"
    }

    fun lookAtPlayer(player: FakePlayer) {
        actions += "lookAtPlayer(${player.getName()})"
    }

    @JvmOverloads
    fun walkToPlayer(player: FakePlayer, speed: Double = 1.0) {
        actions += "walkToPlayer(${player.getName()})"
    }

    fun playClip(name: String) {
        actions += "playClip($name)"
    }

    fun clearClip() {
        actions += "clearClip()"
    }

    fun teleport(x: Double, y: Double, z: Double) {
        actions += "teleport($x,$y,$z)"
    }
}

class FakeInteractEvent(private val npc: FakeNpc, private val player: FakePlayer) {
    fun getNpc(): FakeNpc = npc

    fun getPlayer(): FakePlayer = player
}

class FakePlayer(private val name: String) {
    val messages = mutableListOf<String>()

    fun getName(): String = name

    fun getX(): Double = 1.0

    fun getY(): Double = 64.0

    fun getZ(): Double = -2.0

    fun sendMessage(text: String) {
        messages += text
    }
}
