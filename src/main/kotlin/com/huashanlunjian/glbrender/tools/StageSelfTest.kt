package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.script.GlbNpcScripts
import com.huashanlunjian.glbrender.npc.script.GlbScriptEngines
import com.huashanlunjian.glbrender.npc.script.GlbScriptHost
import com.huashanlunjian.glbrender.npc.script.ScriptEngineProvider
import com.huashanlunjian.glbrender.npc.script.ScriptRuntimeEngine
import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.CameraLensIntent
import com.huashanlunjian.glbrender.stage.model.CameraShot
import com.huashanlunjian.glbrender.stage.model.StageAppearanceSpec
import com.huashanlunjian.glbrender.stage.model.StageClipLoopMode
import com.huashanlunjian.glbrender.stage.model.StageEffectCommand
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import com.huashanlunjian.glbrender.stage.model.StageMath
import com.huashanlunjian.glbrender.stage.model.StageMoveSpec
import com.huashanlunjian.glbrender.stage.model.StagePathRepeat
import com.huashanlunjian.glbrender.stage.model.StagePerceptionSpec
import com.huashanlunjian.glbrender.stage.model.StageShadingMode
import com.huashanlunjian.glbrender.stage.model.StageTimerSpec
import com.huashanlunjian.glbrender.stage.model.StageVec3
import com.huashanlunjian.glbrender.stage.runtime.ActorTimerTable
import com.huashanlunjian.glbrender.stage.runtime.CameraRigState
import com.huashanlunjian.glbrender.stage.runtime.CameraWorldView
import com.huashanlunjian.glbrender.stage.runtime.EntityHeadPose
import com.huashanlunjian.glbrender.stage.runtime.StageCastRegistry
import com.huashanlunjian.glbrender.stage.runtime.StageCondition
import com.huashanlunjian.glbrender.stage.runtime.StageEffectState
import com.huashanlunjian.glbrender.stage.runtime.StageTimeline
import com.huashanlunjian.glbrender.stage.service.StageDiagnosticGate
import com.huashanlunjian.glbrender.stage.service.StagePacketMapper
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.math.abs

/**
 * Headless self-test suite for the S0-S4 staging domain layer:
 * 1. S0 math, perception/move/appearance/camera/effect value objects & single-source validation
 * 2. S1 StageTimeline / StageCueGroup / ActorTimerTable
 * 3. S1 StageCastRegistry (weak-held lookup, removal filtering)
 * 4. S1 CameraRigState (glide, track, attach, frame, reset, lens persistence, obstacle damping, world/death release)
 * 5. S1 StageEffectState (flash blend fade, bubble tail fade, expiration pruning)
 * 6. S2/S3 packet mapping round-trip, diagnostic deduplication, pluggable ScriptRuntimeEngine & global bindings
 * 7. Static architecture boundary checks across stage/, npc/script/, and client/
 *
 * Usage: gradlew stageSelfTest
 */
fun main(args: Array<String>) {
    val projectDir = if (args.isNotEmpty()) Paths.get(args[0]) else Paths.get("").toAbsolutePath()
    val suites = listOf(
        "s0_math_and_specs" to ::testModelMathAndSpecs,
        "s1_timeline_and_timers" to ::testTimelineAndTimers,
        "s1_cast_registry" to ::testCastRegistry,
        "s1_camera_rig_state" to ::testCameraRigStateMachine,
        "s1_effect_state" to ::testEffectStateMachine,
        "s2_s3_packets_and_extensions" to ::testPacketMappingDiagnosticsAndScriptExtensions,
        "static_boundaries" to { testStaticArchitectureBoundaries(projectDir) },
    )
    for ((name, suite) in suites) {
        suite()
        println("[PASS] $name")
    }
    println("stageSelfTest PASS: ${suites.size}/${suites.size} suites")
}

private fun approx(actual: Double, expected: Double, eps: Double = 1e-6, label: String = "") {
    check(abs(actual - expected) <= eps) {
        val prefix = if (label.isEmpty()) "" else "$label: "
        "${prefix}expected $expected ± $eps, got $actual"
    }
}

// ---- Suite 1: S0 math & domain specs ----

private fun testModelMathAndSpecs() {
    // Cardinal lookAngles + lookPoint inverse round-trip
    val south = StageMath.lookAngles(StageVec3.ZERO, StageVec3(0.0, 0.0, 1.0))
    approx(south[0], 0.0, label = "south yaw")
    approx(south[1], 0.0, label = "south pitch")
    val west = StageMath.lookAngles(StageVec3.ZERO, StageVec3(-1.0, 0.0, 0.0))
    approx(west[0], 90.0, label = "west yaw")
    val down = StageMath.lookAngles(StageVec3.ZERO, StageVec3(0.0, -1.0, 0.0))
    approx(down[1], 90.0, label = "down pitch")

    val eye = StageVec3(3.0, 65.0, -2.0)
    val lp = StageMath.lookPoint(eye, 135f, -20f)
    val roundTrip = StageMath.lookAngles(eye, lp)
    approx(StageMath.wrapDegrees(roundTrip[0]), 135.0, 1e-4, "roundTrip yaw")
    approx(roundTrip[1], -20.0, 1e-4, "roundTrip pitch")

    val stepSouth = StageMath.forwardStep(1.0, 64.0, 2.0, 0.0, 3.0)
    approx(stepSouth.x, 1.0)
    approx(stepSouth.y, 64.0)
    approx(stepSouth.z, 5.0)
    val stepWest = StageMath.forwardStep(1.0, 64.0, 2.0, 90.0, 4.0)
    approx(stepWest.x, -3.0)
    approx(stepWest.z, 2.0)

    approx(StageMath.wrapDegrees(180.0), -180.0)
    approx(StageMath.wrapDegrees(540.0), -180.0)
    approx(StageMath.wrapDegrees(-185.0), 175.0)
    approx(StageMath.easeSmoothstep(-1.0), 0.0)
    approx(StageMath.easeSmoothstep(0.5), 0.5)
    approx(StageMath.easeSmoothstep(2.0), 1.0)

    // Color blending preserves alpha channel
    val base = 0x80204060.toInt()
    check(StageMath.blendRgb(base, 0xFFFFFF, 0.0) == base) { "0 strength blend should be identity" }
    check(StageMath.blendRgb(base, 0xFF0000, 1.0) == 0x80FF0000.toInt()) { "1 strength blend wrong" }
    check(StageMath.blendRgb(0xFF000000.toInt(), 0xFFFFFF, 0.5) == 0xFF7F7F7F.toInt()) { "half blend wrong" }

    // Perception spec
    approx(StagePerceptionSpec.clampRange(Double.NaN), 0.0)
    approx(StagePerceptionSpec.clampRange(Double.POSITIVE_INFINITY), 0.0)
    approx(StagePerceptionSpec.clampRange(0.2), StagePerceptionSpec.MIN_RANGE)
    approx(StagePerceptionSpec.clampRange(999.0), StagePerceptionSpec.MAX_RANGE)
    approx(StagePerceptionSpec.healthFraction(10f, 20f), 0.5)
    approx(StagePerceptionSpec.healthFraction(10f, 0f), 0.0)
    check(StagePerceptionSpec.timeOfDay(-1L) == 23999L)
    check(StagePerceptionSpec.timeOfDay(24050L) == 50L)

    // Move & path spec
    check(StageMoveSpec.parsePath(emptyArray()) == null)
    check(StageMoveSpec.parsePath(arrayOf(doubleArrayOf(1.0, 2.0))) == null)
    check(StageMoveSpec.parsePath(arrayOf(doubleArrayOf(Double.NaN, 2.0, 3.0))) == null)
    check(StageMoveSpec.parsePath(Array(StageMoveSpec.MAX_PATH_POINTS + 1) { doubleArrayOf(0.0, 64.0, 0.0) }) == null)
    val validPath = StageMoveSpec.parsePath(arrayOf(doubleArrayOf(1.0, 64.0, 2.0), doubleArrayOf(3.0, 64.0, 4.0)))
    check(validPath != null && validPath.size == 2 && validPath[1] == StageVec3(3.0, 64.0, 4.0))
    check(StagePathRepeat.parse("LOOP") == StagePathRepeat.LOOP)
    check(StagePathRepeat.parse("ping-pong") == StagePathRepeat.PING_PONG)
    check(StagePathRepeat.parse("other") == StagePathRepeat.ONCE)
    check(StageMoveSpec.clampAttackRange(Double.NaN) == null)
    approx(StageMoveSpec.clampAttackRange(10.0)!!, StageMoveSpec.MAX_ATTACK_RANGE)

    // Appearance, clip, timer specs
    check(StageShadingMode.parse("PBR") == StageShadingMode.PBR)
    check(StageShadingMode.parse("unlit") == StageShadingMode.UNLIT)
    check(StageShadingMode.parse("invalid") == null)
    check(StageClipLoopMode.parse("hold") == StageClipLoopMode.ONCE)
    check(StageClipLoopMode.parse("once") == StageClipLoopMode.ONCE)
    check(StageClipLoopMode.parse("loop") == StageClipLoopMode.LOOP)
    check(StageAppearanceSpec.opaqueTint(0x123456) == 0xFF123456.toInt())
    check(StageAppearanceSpec.clampScale(Double.NaN) == null)
    check(StageAppearanceSpec.clampScale(100.0) == StageAppearanceSpec.SCALE_MAX)
    check(StageTimerSpec.normalizeId("  ") == null)
    check(StageTimerSpec.normalizeId("a".repeat(100))!!.length == StageTimerSpec.MAX_TIMER_ID)

    // Camera & effect specs
    check(CameraIntentSpec.fixed(Double.NaN, 0.0, 0.0, 1.0, 0.0, 0.0) == null)
    val frame = CameraIntentSpec.frame(1.0, 2.0, 3.0, (1..30).toList(), 500)!!
    check(frame.focusIds.size == CameraIntentSpec.MAX_FOCUS && frame.ticks == CameraIntentSpec.MAX_TICKS)
    check(CameraIntentSpec.frame(1.0, 2.0, 3.0, emptyList()) == null)
    check(CameraIntentSpec.fov(Double.NaN) == null)
    check(CameraIntentSpec.fov(5.0)!!.fov == CameraIntentSpec.MIN_FOV)
    check(CameraIntentSpec.roll(999.0)!!.roll == CameraIntentSpec.MAX_ROLL)

    val bubble = StageEffectSpec.bubble("  " + "x".repeat(200) + "  ", 999)!!
    check(bubble.text.length == StageEffectSpec.MAX_BUBBLE_TEXT && bubble.ticks == StageEffectSpec.MAX_TICKS)
    check(StageEffectSpec.bubble("   ") == null)
    val flame = StageEffectSpec.particles("  Flame ", 999, Double.NaN, -5.0)!!
    check(flame.particleId == "minecraft:flame" && flame.count == StageEffectSpec.MAX_PARTICLES)
    approx(flame.spread, StageEffectSpec.DEFAULT_PARTICLE_SPREAD)
    approx(flame.speed, 0.0)
}

// ---- Suite 2: S1 timeline & timer table ----

private fun testTimelineAndTimers() {
    val errors = mutableListOf<Throwable>()
    val timeline = StageTimeline { errors += it }
    val log = mutableListOf<String>()
    val groupA = timeline.group()
    val groupB = timeline.group()

    timeline.after(2, Runnable { log += "free@${timeline.now()}" })
    groupA.after(2, Runnable { log += "a@${groupA.now()}" })
    groupB.every(2, Runnable { log += "b@${groupB.now()}" })
    var ready = false
    groupA.until(StageCondition { ready }, Runnable { log += "until@${groupA.now()}" }, 5)

    check(groupA.isPlaying() && groupB.isPlaying())
    timeline.tick()
    check(log.isEmpty())
    groupA.stop()
    check(!groupA.isPlaying() && groupB.isPlaying())
    ready = true
    timeline.tick()
    check(log == listOf("free@2", "b@2")) { "group stop leaked or missed: $log" }

    groupB.after(1, Runnable { throw IllegalStateException("fail-once") })
    timeline.tick()
    timeline.tick()
    check(errors.size == 1) { "expected single error capture, got ${errors.size}" }
    check(log == listOf("free@2", "b@2", "b@4"))

    val timers = ActorTimerTable()
    check(timers.start("first", 2, false))
    check(timers.start("second", 2, true))
    check(timers.advance().isEmpty())
    check(timers.advance() == listOf("first", "second"))
    check(!timers.running("first") && timers.running("second"))
    timers.stop("second")
    check(timers.advance().isEmpty())
}

// ---- Suite 3: S1 cast registry ----

private class StubActor(var name: String?, val uuid: UUID, var removed: Boolean = false)

private fun testCastRegistry() {
    val cast = StageCastRegistry<StubActor>(
        nameOf = { it.name },
        uuidOf = { it.uuid },
        isRemoved = { it.removed },
    )
    val anon = StubActor(" 千早爱音 ", UUID.randomUUID())
    val soyo = StubActor("Soyo", UUID.randomUUID())
    cast.register(anon)
    cast.register(soyo)

    check(cast.size() == 2)
    check(cast.findByName("千早爱音") === anon)
    check(cast.findByName("SOYO") === soyo)
    check(cast.findByUuid(anon.uuid.toString()) === anon)
    check(cast.findByUuid("not-a-uuid") == null)

    soyo.removed = true
    check(cast.size() == 1)
    check(cast.findByName("soyo") == null)
    check(cast.findByUuid(soyo.uuid) == null)
    check(cast.activeActors() == listOf(anon))
}

// ---- Suite 4: S1 CameraRigState ----

private class FakeCameraWorld(var worldToken: Any) : CameraWorldView<Any> {
    var alive = true
    var playerEye = StageVec3(0.0, 65.62, 0.0)
    var liveEye = StageVec3(0.0, 65.62, 0.0)
    var liveLook = StageVec3(0.0, 65.62, 1.0)
    val eyes = HashMap<Int, StageVec3>()
    val heads = HashMap<Int, EntityHeadPose>()
    var obstacleClearFraction = 1.0

    override fun currentWorld(): Any = worldToken
    override fun isPlayerAlive(): Boolean = alive
    override fun playerEyePosition(): StageVec3 = playerEye
    override fun liveCameraPose(): Pair<StageVec3, StageVec3> = liveEye to liveLook
    override fun entityEyePosition(entityId: Int, partialTick: Float): StageVec3? = eyes[entityId]
    override fun entityHeadPose(entityId: Int, partialTick: Float): EntityHeadPose? = heads[entityId]
    override fun clearFraction(anchor: StageVec3, offset: StageVec3, distance: Double): Double = obstacleClearFraction
}

private fun testCameraRigStateMachine() {
    var nowNanos = 1_000_000_000L
    val tickNanos = CameraRigState.NANOS_PER_TICK
    val rig = CameraRigState<Any> { nowNanos }
    val worldA = Any()
    val world = FakeCameraWorld(worldA)

    // 1. Fixed shot smoothstep glide + hold
    world.liveEye = StageVec3(0.0, 65.0, 0.0)
    world.liveLook = StageVec3(0.0, 65.0, 1.0)
    rig.applyShot(CameraShot.Fixed(StageVec3(10.0, 65.0, 0.0), StageVec3(10.0, 65.0, 10.0), ticks = 10), world)
    check(rig.isActive)

    nowNanos += 5 * tickNanos // midpoint: smoothstep(0.5) == 0.5
    val mid = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(mid.position.x, 5.0, 1e-4, "fixed mid x")
    approx(mid.position.y, 65.0, 1e-4, "fixed mid y")

    nowNanos += 10 * tickNanos // past completion: holds at target
    val held = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(held.position.x, 10.0, 1e-4, "fixed held x")
    approx(held.yaw.toDouble(), 0.0, 1e-3, "fixed held yaw")

    // 2. TrackEntity keeps current eye and tracks moving entity
    world.eyes[7] = StageVec3(10.0, 65.0, -5.0) // due north (-Z) -> yaw ±180
    rig.applyShot(CameraShot.TrackEntity(7, StageVec3(10.0, 65.0, -5.0), ticks = 0), world)
    val tracked = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(tracked.position.x, 10.0, 1e-4, "track keeps eye x")
    approx(abs(StageMath.wrapDegrees(tracked.yaw.toDouble())), 180.0, 1e-3, "track aims north")

    world.eyes[7] = StageVec3(0.0, 65.0, 0.0) // west (-X) -> yaw 90
    val trackedMoved = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(StageMath.wrapDegrees(trackedMoved.yaw.toDouble()), 90.0, 1e-3, "track follows moving actor")

    // 3. FrameEntities computes centroid of alive actors and preserves last aim if all vanish
    world.eyes[1] = StageVec3(0.0, 66.0, 4.0)
    world.eyes[2] = StageVec3(0.0, 66.0, 6.0)
    rig.applyShot(CameraShot.FrameEntities(StageVec3(0.0, 66.0, 0.0), listOf(1, 2), ticks = 0), world)
    val framed = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(framed.yaw.toDouble(), 0.0, 1e-3, "frame aims south at centroid")
    world.eyes.remove(1)
    world.eyes.remove(2)
    val framedFallback = rig.evaluatePose(world.liveEye, 0f, 0f, 1f, world)!!
    approx(framedFallback.yaw.toDouble(), 0.0, 1e-3, "frame preserves last aim when all actors missing")

    // 4. Obstacle avoidance snaps in immediately and eases back out at 2.5/s
    rig.applyLens(CameraIntentSpec.obstacleAvoidance(true))
    world.playerEye = StageVec3(0.0, 65.0, 0.0)
    rig.applyShot(CameraShot.Fixed(StageVec3(0.0, 65.0, 10.0), StageVec3(0.0, 65.0, 20.0), ticks = 0), world)
    world.obstacleClearFraction = 0.4
    val clipped = rig.evaluatePose(world.playerEye, 0f, 0f, 1f, world)!!
    approx(clipped.position.z, 4.0, 1e-3, "obstacle snaps inward")
    world.obstacleClearFraction = 1.0
    nowNanos += 200_000_000L // 0.2s * 2.5/s = +0.5 -> 0.9
    val recovering = rig.evaluatePose(world.playerEye, 0f, 0f, 1f, world)!!
    approx(recovering.position.z, 9.0, 1e-3, "obstacle eases outward")

    // 5. AttachEntity offsets eye forward, exempts obstacle clipping, and releases when target disappears
    world.obstacleClearFraction = 0.2
    world.heads[9] = EntityHeadPose(StageVec3(2.0, 66.0, 3.0), StageVec3(0.0, 0.0, 1.0))
    rig.applyShot(CameraShot.AttachEntity(9, ticks = 0), world)
    val attached = rig.evaluatePose(world.playerEye, 0f, 0f, 1f, world)!!
    approx(attached.position.z, 3.0 + CameraRigState.ATTACH_EYE_OFFSET, 1e-4, "attach forward offset")
    world.heads.remove(9)
    check(rig.evaluatePose(world.playerEye, 0f, 0f, 1f, world) == null && !rig.isActive) {
        "attach must release when entity disappears"
    }

    // 6. Zoom-only FOV without active shot + Reset fades FOV back to vanilla
    check(rig.evaluateFov(70.0) == null)
    rig.applyLens(CameraLensIntent(fov = 40f, ticks = 10))
    check(rig.isFovActive)
    nowNanos += 10 * tickNanos
    approx(rig.evaluateFov(70.0)!!, 40.0, 1e-4, "zoom reached target")
    rig.applyShot(CameraShot.Reset(ticks = 10), world)
    nowNanos += 5 * tickNanos
    approx(rig.evaluateFov(70.0)!!, 55.0, 1e-4, "reset eases zoom back")
    nowNanos += 6 * tickNanos
    check(rig.evaluateFov(70.0) == null && !rig.isFovActive) { "fov did not release after reset" }

    // 7. Reset glide hands back to vanilla, and a new shot mid-reset takes over without snapping
    rig.applyShot(CameraShot.Fixed(StageVec3(10.0, 65.0, 0.0), StageVec3(10.0, 65.0, 5.0), ticks = 0), world)
    rig.applyLens(CameraLensIntent(roll = -10f, ticks = 0))
    val beforeReset = rig.evaluatePose(StageVec3(0.0, 65.0, 0.0), 0f, 0f, 1f, world)!!
    approx(beforeReset.roll.toDouble(), -10.0, 1e-4)
    rig.applyShot(CameraShot.Reset(ticks = 10), world)
    nowNanos += 5 * tickNanos
    val midReset = rig.evaluatePose(StageVec3(0.0, 65.0, 0.0), 0f, 0f, 1f, world)!!
    approx(midReset.position.x, 5.0, 1e-3, "mid-reset x")
    approx(midReset.roll.toDouble(), -5.0, 1e-3, "mid-reset roll")
    // Interrupt reset with a new shot starting from midReset (x=5)
    rig.applyShot(CameraShot.Fixed(StageVec3(5.0, 65.0, 10.0), StageVec3(5.0, 65.0, 20.0), ticks = 10), world)
    check(rig.isActive && !rig.isResetting)
    val interrupted = rig.evaluatePose(StageVec3(0.0, 65.0, 0.0), 0f, 0f, 1f, world)!!
    approx(interrupted.position.x, 5.0, 1e-3, "new shot mid-reset must start from current pose")

    // 8. World change & player death release immediately
    world.worldToken = Any()
    check(rig.evaluatePose(StageVec3.ZERO, 0f, 0f, 1f, world) == null && !rig.isActive) {
        "world switch did not release rig"
    }
    rig.applyShot(CameraShot.Fixed(StageVec3(1.0, 65.0, 1.0), StageVec3(1.0, 65.0, 2.0), ticks = 0), world)
    world.alive = false
    check(rig.evaluatePose(StageVec3.ZERO, 0f, 0f, 1f, world) == null && !rig.isActive) {
        "player death did not release rig"
    }
}

// ---- Suite 5: S1 StageEffectState ----

private fun testEffectStateMachine() {
    var nowNanos = 5_000_000_000L
    val tickNanos = StageEffectState.NANOS_PER_TICK
    val state = StageEffectState { nowNanos }
    val id = UUID.randomUUID()
    val base = 0xFF000000.toInt()

    // Identity when no flash active
    check(state.resolveTint(id, base) == base)

    // Flash: full strength -> linear midpoint -> expired and pruned
    state.apply(id, StageEffectSpec.flash(0xFF8040, ticks = 10))
    check(state.resolveTint(id, base) == 0xFFFF8040.toInt()) { "initial flash strength should be 1.0" }
    nowNanos += 5 * tickNanos
    check(state.resolveTint(id, base) == 0xFF7F4020.toInt()) { "midpoint flash blend wrong" }
    nowNanos += 5 * tickNanos
    check(state.resolveTint(id, base) == base && state.activeFlashCount == 0) { "expired flash not pruned" }

    // Bubble: full opacity -> tail 10 ticks linear fade -> replacement -> expired and pruned
    state.apply(id, StageEffectSpec.bubble("hello", ticks = 20)!!)
    val full = state.resolveBubble(id)!!
    check(full.text == "hello")
    approx(full.alpha.toDouble(), 1.0, 1e-5, "bubble full alpha")

    nowNanos += 15 * tickNanos // 5 ticks left out of 10 fade ticks -> alpha 0.5
    val fading = state.resolveBubble(id)!!
    approx(fading.alpha.toDouble(), 0.5, 1e-5, "bubble tail fade alpha")

    // Replacement resets clock
    state.apply(id, StageEffectSpec.bubble("updated", ticks = 10)!!)
    val replaced = state.resolveBubble(id)!!
    check(replaced.text == "updated")
    approx(replaced.alpha.toDouble(), 1.0, 1e-5, "replaced bubble alpha")

    nowNanos += 10 * tickNanos
    check(state.resolveBubble(id) == null && state.activeBubbleCount == 0) { "expired bubble not pruned" }
}

// ---- Suite 6: S2/S3 packet mapping, diagnostics & pluggable script extensions ----

private fun testPacketMappingDiagnosticsAndScriptExtensions() {
    // CameraShot <-> ScriptCameraPacket lossless round-trip across all 5 modes
    val shots = listOf(
        CameraShot.Fixed(StageVec3(1.5, 65.0, -3.25), StageVec3(4.0, 66.0, 2.0), 15),
        CameraShot.TrackEntity(42, StageVec3(2.0, 67.0, 3.0), 12),
        CameraShot.AttachEntity(77, 8),
        CameraShot.FrameEntities(StageVec3(0.0, 68.0, 5.0), listOf(1, 2, 3), 20),
        CameraShot.Reset(10),
    )
    for (shot in shots) {
        val packet = StagePacketMapper.toCameraPacket(shot)
        val decoded = StagePacketMapper.fromCameraPacket(packet)
        check(decoded == shot) { "camera packet round-trip mismatch: expected=$shot actual=$decoded" }
    }

    // CameraLensIntent <-> ScriptCameraLensPacket lossless round-trip
    val lenses = listOf(
        CameraLensIntent(fov = 45f, ticks = 30),
        CameraLensIntent(roll = -12.5f, ticks = 15),
        CameraLensIntent(obstacleAvoidance = true, ticks = 0),
        CameraLensIntent(fov = 90f, roll = 5f, obstacleAvoidance = false, ticks = 20),
    )
    for (lens in lenses) {
        val packet = StagePacketMapper.toCameraLensPacket(lens)
        val decoded = StagePacketMapper.fromCameraLensPacket(packet)
        check(decoded == lens) { "lens packet round-trip mismatch: expected=$lens actual=$decoded" }
    }

    // StageEffectCommand <-> ScriptEffectPacket round-trip
    val flash = StageEffectSpec.flash(0xFF4040, 8)
    check(StagePacketMapper.fromEffectPacket(StagePacketMapper.toEffectPacket(9, flash)!!) == flash)
    val bubble = StageEffectSpec.bubble("hi there", 40)!!
    check(StagePacketMapper.fromEffectPacket(StagePacketMapper.toEffectPacket(9, bubble)!!) == bubble)
    check(StagePacketMapper.toEffectPacket(9, StageEffectSpec.particles("flame")!!) == null)

    // Diagnostic deduplication gate
    val gate = StageDiagnosticGate<Any>()
    val npcA = Any()
    val npcB = Any()
    check(gate.shouldWarn(npcA, "BadParticle"))
    check(!gate.shouldWarn(npcA, "badparticle"))
    check(gate.shouldWarn(npcB, "badparticle"))

    // Pluggable ScriptEngineProvider + GlbScriptHost(ScriptRuntimeEngine)
    val provider = object : ScriptEngineProvider {
        override val languageIds: Set<String> = setOf("test-dsl")
        override val available: Boolean = true
        override fun create(): ScriptRuntimeEngine = object : ScriptRuntimeEngine {
            override val languageId: String = "test-dsl"
            private val globals = HashMap<String, Any>()
            private var out: Writer? = null
            private var evaluatedSource = ""
            override fun bind(name: String, value: Any) { globals[name] = value }
            override fun setWriters(output: Writer, error: Writer) { out = output }
            override fun eval(source: String) { evaluatedSource = source }
            override fun invokeFunction(name: String, vararg args: Any?): Any? {
                if (name == "missing") throw NoSuchMethodException(name)
                out?.write("$name:${evaluatedSource.trim()}:hasStage=${"stage" in globals}:extra=${globals["extra"]}\n")
                return null
            }
        }
    }
    GlbScriptEngines.registerProvider(provider)
    try {
        val runtime = GlbScriptEngines.createRuntime("test-dsl") ?: error("custom provider not resolved")
        val lines = mutableListOf<String>()
        val host = GlbScriptHost("custom.dsl", runtime, listOf("hello"), mapOf("extra" to 42)) { lines += it }
        host.fire("init", Any())
        host.fire("missing", Any())
        check(!host.errored) { "custom engine latched error unexpectedly: $lines" }
        check(lines == listOf("init:hello:hasStage=true:extra=42")) { "custom engine output wrong: $lines" }
    } finally {
        GlbScriptEngines.unregisterProvider(provider)
    }

    // GlbNpcScripts extensible global bindings
    check(!GlbNpcScripts.registerGlobalBinding("stage") { "nope" })
    check(!GlbNpcScripts.registerGlobalBinding("cast") { "nope" })
    check(!GlbNpcScripts.registerGlobalBinding("   ") { "nope" })
    check(GlbNpcScripts.registerGlobalBinding("audio") { "audio-service" })
    try {
        val resolved = GlbNpcScripts.resolveGlobalBindings()
        check("cast" in resolved && resolved["audio"] == "audio-service") { "global binding missing: $resolved" }
    } finally {
        GlbNpcScripts.unregisterGlobalBinding("audio")
    }
}

// ---- Suite 7: Static architecture boundary enforcement ----

private fun testStaticArchitectureBoundaries(projectDir: Path) {
    val root = projectDir.resolve("src/main/kotlin/com/huashanlunjian/glbrender")
    check(Files.isDirectory(root)) { "source root not found: $root" }

    fun ktFilesUnder(subpath: String): List<Path> {
        val dir = root.resolve(subpath)
        check(Files.isDirectory(dir)) { "expected package directory missing: $dir" }
        return Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.toList()
        }
    }

    fun importsOf(file: Path): List<String> = Files.readAllLines(file)
        .map { it.trim() }
        .filter { it.startsWith("import ") }
        .map { it.removePrefix("import ").trim() }

    // S0 + S1 must have zero Minecraft / NeoForge / npc / client imports
    val pureForbidden = listOf(
        "net.minecraft.",
        "net.neoforged.",
        "com.huashanlunjian.glbrender.npc.",
        "com.huashanlunjian.glbrender.client.",
    )
    for (sub in listOf("stage/model", "stage/runtime")) {
        for (file in ktFilesUnder(sub)) {
            for (imp in importsOf(file)) {
                check(pureForbidden.none { imp.startsWith(it) }) {
                    "boundary violation in ${root.relativize(file)}: forbidden import $imp"
                }
            }
        }
    }

    // S2 stage/service must never depend on npc.script or client
    val serviceForbidden = listOf(
        "com.huashanlunjian.glbrender.npc.script.",
        "com.huashanlunjian.glbrender.client.",
    )
    for (file in ktFilesUnder("stage/service")) {
        for (imp in importsOf(file)) {
            check(serviceForbidden.none { imp.startsWith(it) }) {
                "boundary violation in ${root.relativize(file)}: forbidden import $imp"
            }
        }
    }

    // S4 client must not depend back on npc.script.GlbCameraMath
    for (file in ktFilesUnder("client")) {
        for (imp in importsOf(file)) {
            check(imp != "com.huashanlunjian.glbrender.npc.script.GlbCameraMath") {
                "boundary violation in ${root.relativize(file)}: client still imports npc.script.GlbCameraMath"
            }
        }
    }

    // S3 GlbScriptApi must stay a thin adapter with zero direct transport/registry/world-data/legacy-facade access
    val scriptApi = root.resolve("npc/script/GlbScriptApi.kt")
    val apiForbidden = listOf(
        "net.neoforged.neoforge.network.PacketDistributor",
        "net.minecraft.core.registries.BuiltInRegistries",
        "com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData",
        "com.huashanlunjian.glbrender.npc.GlbNpcConfig",
        "com.huashanlunjian.glbrender.npc.GlbNpcBehavior",
    )
    for (imp in importsOf(scriptApi)) {
        check(imp !in apiForbidden) {
            "boundary violation in GlbScriptApi.kt: forbidden direct dependency $imp"
        }
    }
}
