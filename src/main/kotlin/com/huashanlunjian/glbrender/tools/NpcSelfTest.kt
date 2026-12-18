package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.npc.GlbAction
import com.huashanlunjian.glbrender.npc.GlbNpcActions
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcInventory
import com.huashanlunjian.glbrender.npc.GlbNpcLine
import com.huashanlunjian.glbrender.npc.GlbNpcMark
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.component.DialogueLinePicker
import com.huashanlunjian.glbrender.npc.component.FactionRules
import com.huashanlunjian.glbrender.npc.component.LifecycleRules
import com.huashanlunjian.glbrender.npc.control.ActionController
import com.huashanlunjian.glbrender.npc.control.ActionHost
import com.huashanlunjian.glbrender.npc.control.ControlArbitrator
import com.huashanlunjian.glbrender.npc.control.ControlChannel
import com.huashanlunjian.glbrender.npc.control.ControlPriority
import com.huashanlunjian.glbrender.npc.control.FacingController
import com.huashanlunjian.glbrender.npc.control.FacingHost
import com.huashanlunjian.glbrender.npc.control.FacingMath
import com.huashanlunjian.glbrender.npc.control.FacingTarget
import com.huashanlunjian.glbrender.npc.control.FollowTarget
import com.huashanlunjian.glbrender.npc.control.LocomotionController
import com.huashanlunjian.glbrender.npc.control.LocomotionHost
import com.huashanlunjian.glbrender.npc.control.MoveState
import com.huashanlunjian.glbrender.npc.control.RouteCursor
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.data.NpcAiData
import com.huashanlunjian.glbrender.npc.data.NpcAppearanceData
import com.huashanlunjian.glbrender.npc.data.NpcClipData
import com.huashanlunjian.glbrender.npc.data.NpcCombatData
import com.huashanlunjian.glbrender.npc.data.NpcLootProfile
import com.huashanlunjian.glbrender.npc.data.NpcProfileSnapshot
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.data.NpcSocialData
import net.minecraft.nbt.CompoundTag
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs

/**
 * Headless self-test suite verifying the N0–N4 NPC entity architecture without booting Minecraft:
 * 1. N0 domain validation, coercion, NaN semantics, loot profile, clip epoch/phase, GlbNpcAdvanced equality.
 * 2. N0 NBT v2 round-trip and lossless v1 legacy save migration (including legacy `GlbPbr`).
 * 3. N1 ControlArbitrator multi-channel priority leases.
 * 4. N1 RouteCursor & LocomotionController state machine (GOTO, AI-erased path re-issue, BLOCKED, routes, follow).
 * 5. N1 FacingMath / FacingController & ActionController (shortest-arc turn, snap, rooted action chain, lease safety).
 * 6. N2 pure domain rules (FactionRules, DialogueLinePicker, LifecycleRules, GlbNpcStats resistance).
 * 7. Static architecture boundary checks (zero cross-class `defineId`, zero `npc` -> `npc.script` reverse imports).
 */
fun main(args: Array<String>) {
    val projectRoot = Path.of(args.firstOrNull() ?: ".").toAbsolutePath().normalize()
    testDomainValidation()
    testNbtRoundTripAndLegacyMigration()
    testControlArbitrator()
    testRouteAndLocomotion()
    testFacingAndActions()
    testPureDomainRules()
    testArchitectureBoundaries(projectRoot)
    println("npcSelfTest PASS: 7/7 suites verified (N0 data/NBT, N1 leases/locomotion/facing/action, N2 rules, boundaries)")
}

private fun testDomainValidation() {
    // Appearance defaults & coercion
    val defApp = NpcAppearanceData()
    check(defApp.visible && !defApp.glowing && defApp.tint == NpcAppearanceData.NO_TINT)
    check(defApp.scale.isNaN() && defApp.yawOffset.isNaN() && defApp.groundOffsetY.isNaN())
    check(defApp == NpcAppearanceData()) { "Kotlin data class NaN equality failed" }

    val badApp = NpcAppearanceData(
        modelId = "  saki  ",
        scale = 0.0001f,
        yawOffset = 999f,
        groundOffsetY = -99f,
        materialMode = 42,
    ).coerced()
    check(badApp.modelId == "saki")
    check(badApp.scale == NpcAppearanceData.SCALE_MIN)
    check(badApp.yawOffset == NpcAppearanceData.MAX_YAW_OFFSET)
    check(badApp.groundOffsetY == -NpcAppearanceData.MAX_GROUND_OFFSET)
    check(badApp.materialMode == NpcAppearanceData.MATERIAL_UNLIT)

    val infApp = NpcAppearanceData(
        scale = Float.POSITIVE_INFINITY,
        yawOffset = Float.NEGATIVE_INFINITY,
        groundOffsetY = Float.NaN,
    ).coerced()
    check(infApp.scale.isNaN() && infApp.yawOffset.isNaN() && infApp.groundOffsetY.isNaN())

    // Clip epoch, phase wrapping, speed clamping
    val c1 = NpcClipData().forceClip("  wave  ", NpcClipData.CLIP_ONCE)
    check(c1.clip == "wave" && c1.clipMode == NpcClipData.CLIP_ONCE && c1.clipPhase == 0f && c1.clipEpoch == 1)
    val c2 = c1.syncPhase(-0.25f)
    check(abs(c2.clipPhase - 0.75f) < 1e-5f && c2.clipEpoch == 2)
    val c3 = c2.copy(clipSpeed = Float.NaN).coerced()
    check(c3.clipSpeed == 1f)
    check(NpcClipData.coerceSpeed(100f) == NpcClipData.CLIP_SPEED_MAX)
    check(NpcClipData.coerceSpeed(0.001f) == NpcClipData.CLIP_SPEED_MIN)

    // Loot profile
    val loot = NpcLootProfile.fromLegacyString("50 | -10 | 250 | bad")
    check(loot.chances.size == GlbNpcInventory.LOOT_SLOTS)
    check(loot.chance(0) == 50f && loot.chance(1) == 0f && loot.chance(2) == 100f && loot.chance(3) == 100f)
    check(loot.chance(8) == 100f)
    val updatedLoot = loot.withChance(3, 42.5f)
    check(updatedLoot.chance(3) == 42.5f && updatedLoot.chance(0) == 50f)
    check(NpcLootProfile.fromLegacyString(updatedLoot.toLegacyString()) == updatedLoot)

    // Combat / AI / Social / Script clamping
    val combatLow = NpcCombatData(maxHealth = 0f).coerced()
    val combatHigh = NpcCombatData(maxHealth = 9999f).coerced()
    check(combatLow.maxHealth == NpcCombatData.MIN_HEALTH)
    check(combatHigh.maxHealth == NpcCombatData.MAX_HEALTH)
    check(NpcCombatData().effectiveMaxHealth() == NpcCombatData.DEFAULT_HEALTH)

    val ai = NpcAiData(profession = 99, onAttack = -5).coerced()
    check(ai.profession == NpcAiData.PROFESSION_GUARD && ai.onAttack == NpcAiData.RESPONSE_RETALIATE)

    val social = NpcSocialData(dialogsRaw = " hi | | world ").coerced()
    check(social.dialogLines == listOf("hi", "world"))
    val adv1 = GlbNpcAdvanced(faction = 3, linkedName = "alpha").also { it.line(0, 0).text = "yo" }
    val adv2 = adv1.copyAdvanced()
    check(adv1 == adv2) { "GlbNpcAdvanced structural equality failed" }
    adv2.line(0, 0).text = "changed"
    check(adv1 != adv2) { "GlbNpcAdvanced copy was not deep" }

    val script = NpcScriptData(source = "a".repeat(NpcScriptData.MAX_SCRIPT_CHARS + 500), enabled = true).coerced()
    check(script.source.length == NpcScriptData.MAX_SCRIPT_CHARS && script.isActive)
    check(!NpcScriptData.validId("../miner.py") && !NpcScriptData.validId("x".repeat(65)))
    check(NpcScriptData.validId("矿工_01") && NpcScriptData.validId("miner-v2.js"))
}

private fun testNbtRoundTripAndLegacyMigration() {
    // 1. Empty tag must keep safe defaults (visible=true, wander=true, lookPlayer=true, returnToStart=true, canDrown=true)
    val emptyLoaded = NpcProfileSnapshot.loadFrom(CompoundTag())
    check(emptyLoaded == NpcProfileSnapshot()) { "Empty tag did not produce default snapshot: $emptyLoaded" }

    // 2. Legacy v1 entity NBT with every flat Glb* key (including ancient GlbPbr=false)
    val legacy = CompoundTag().apply {
        putString("GlbModelId", "mutsumi")
        putFloat("GlbScale", 1.25f)
        putFloat("GlbYawOffset", 90f)
        putFloat("GlbGroundOffsetY", -0.15f)
        putBoolean("GlbVisible", false)
        putBoolean("GlbGlowing", true)
        putInt("GlbTint", 0xFF112233.toInt())
        putBoolean("GlbPbr", false) // ancient boolean -> MATERIAL_VANILLA
        putBoolean("GlbWander", false)
        putBoolean("GlbFollowOwner", true)
        putBoolean("GlbSit", true)
        putBoolean("GlbLookPlayer", false)
        putInt("GlbProfession", NpcAiData.PROFESSION_GUARD)
        putInt("GlbOnAttack", NpcAiData.RESPONSE_FLEE)
        putFloat("GlbMaxHealth", 80f)
        putString("GlbDialogs", "Line 1|Line 2")
        putString("GlbClip", "sit_idle")
        putInt("GlbClipMode", NpcClipData.CLIP_ONCE)
        putFloat("GlbClipSpeed", 1.5f)
        putFloat("GlbClipPhase", 0.35f)
        putInt("GlbClipEpoch", 7)
        putString("GlbDropChances", "50.0|0.0|12.5")
        putString("GlbScriptSource", "function tick(e) {}")
        putBoolean("GlbScriptEnabled", true)
        put(
            "GlbStats",
            GlbNpcStats(aggroRange = 28, meleeStrength = 12, immuneToFire = true, spawnCycle = GlbNpcStats.SPAWN_NIGHT)
                .toTag(),
        )
        put("GlbAi", GlbNpcAi(doorMode = GlbNpcAi.DOOR_OPEN, walkingRange = 24, moveSpeed = 8).toTag())
        put(
            "GlbAdvanced",
            GlbNpcAdvanced(faction = 4, attackOtherFactions = true, defendFaction = true, linkedName = "guard_1")
                .also {
                    it.line(GlbNpcAdvanced.LINE_INTERACT, 0).text = "Hello @target"
                    it.marks[0] = GlbNpcMark(GlbNpcMark.TYPE_EXCLAMATION, 0xFF0000)
                    it.dialogIds[0] = 42
                }.toTag(),
        )
    }

    val migrated = NpcProfileSnapshot.loadFrom(legacy)
    check(migrated.appearance.modelId == "mutsumi")
    check(migrated.appearance.scale == 1.25f)
    check(migrated.appearance.yawOffset == 90f)
    check(migrated.appearance.groundOffsetY == -0.15f)
    check(!migrated.appearance.visible && migrated.appearance.glowing)
    check(migrated.appearance.tint == 0xFF112233.toInt())
    check(migrated.appearance.materialMode == NpcAppearanceData.MATERIAL_VANILLA) {
        "Legacy GlbPbr=false should migrate to MATERIAL_VANILLA, got ${migrated.appearance.materialMode}"
    }
    check(!migrated.ai.wander && migrated.ai.followOwner && migrated.ai.sit && !migrated.ai.lookPlayer)
    check(migrated.ai.profession == NpcAiData.PROFESSION_GUARD && migrated.ai.onAttack == NpcAiData.RESPONSE_FLEE)
    check(migrated.ai.ai.doorMode == GlbNpcAi.DOOR_OPEN && migrated.ai.ai.walkingRange == 24 && migrated.ai.ai.moveSpeed == 8)
    check(migrated.combat.maxHealth == 80f)
    check(migrated.combat.stats.aggroRange == 28 && migrated.combat.stats.meleeStrength == 12 && migrated.combat.stats.immuneToFire)
    check(migrated.combat.stats.spawnCycle == GlbNpcStats.SPAWN_NIGHT)
    check(migrated.combat.loot.chance(0) == 50f && migrated.combat.loot.chance(1) == 0f && migrated.combat.loot.chance(2) == 12.5f)
    check(migrated.combat.loot.chance(3) == 100f)
    check(migrated.social.dialogLines == listOf("Line 1", "Line 2"))
    check(migrated.social.advanced.faction == 4 && migrated.social.advanced.attackOtherFactions && migrated.social.advanced.defendFaction)
    check(migrated.social.advanced.line(GlbNpcAdvanced.LINE_INTERACT, 0).text == "Hello @target")
    check(migrated.social.advanced.marks[0].type == GlbNpcMark.TYPE_EXCLAMATION)
    check(migrated.social.advanced.boundDialogIds() == listOf(42))
    check(migrated.clip.clip == "sit_idle" && migrated.clip.clipMode == NpcClipData.CLIP_ONCE)
    check(migrated.clip.clipSpeed == 1.5f && abs(migrated.clip.clipPhase - 0.35f) < 1e-5f && migrated.clip.clipEpoch == 7)
    check(migrated.script.source == "function tick(e) {}" && migrated.script.enabled)
    check(migrated.script == NpcScriptData("function tick(e) {}", true))
    check(migrated.script.acceptsWorldScript("any.js"))

    // Verify GlbMaterialMode takes precedence over GlbPbr when both exist
    legacy.putInt("GlbMaterialMode", NpcAppearanceData.MATERIAL_UNLIT)
    check(NpcProfileSnapshot.loadFrom(legacy).appearance.materialMode == NpcAppearanceData.MATERIAL_UNLIT)

    // 3. v2 save + reload round-trip
    val v2Tag = migrated.saveTo(CompoundTag())
    check(v2Tag.getInt(NpcProfileSnapshot.KEY_DATA_VERSION) == NpcProfileSnapshot.CURRENT_DATA_VERSION)
    val reloaded = NpcProfileSnapshot.loadFrom(v2Tag)
    check(reloaded == migrated) { "v2 NBT round-trip mismatch:\nexpected=$migrated\nactual=$reloaded" }

    val assigned = migrated.copy(script = migrated.script.copy(
        nameId = "miner_01", worldScriptId = "mining.js", pythonScriptId = "miner",
    ))
    check(NpcProfileSnapshot.loadFrom(assigned.saveTo(CompoundTag())) == assigned)
    check(assigned.script.acceptsWorldScript("mining.js") && !assigned.script.acceptsWorldScript("Mining.js"))
    check(!assigned.script.acceptsWorldScript("other.js"))
    val oldScript = CompoundTag().apply { putBoolean("Enabled", true); putString("Source", "print(1)") }
    check(NpcScriptData.fromTag(oldScript) == NpcScriptData("print(1)", true))
}

private fun testControlArbitrator() {
    val arb = ControlArbitrator()
    check(!arb.isClaimed(ControlChannel.MOVEMENT) && arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.AI)
    check(!arb.headClaimed)

    arb.acquire(ControlChannel.MOVEMENT, ControlPriority.DIALOG, "talk")
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.DIALOG)
    check(arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.SCRIPT))

    arb.acquire(ControlChannel.MOVEMENT, ControlPriority.SCRIPT, "walkTo")
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT)
    check(!arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.DIALOG))
    check(!arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.ACTION_ROOT))
    check(arb.canDrive(ControlChannel.MOVEMENT, ControlPriority.RIDE))

    // Acquiring & releasing lower ACTION_ROOT leaves SCRIPT intact
    arb.acquire(ControlChannel.MOVEMENT, ControlPriority.ACTION_ROOT, "dance")
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT)
    arb.release(ControlChannel.MOVEMENT, ControlPriority.ACTION_ROOT)
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT)

    // Releasing SCRIPT falls back cleanly to remaining DIALOG lease
    arb.releaseAll(ControlPriority.SCRIPT)
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.DIALOG)
    arb.release(ControlChannel.MOVEMENT, ControlPriority.DIALOG)
    check(arb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.AI)

    // headClaimed tracks LOOK || FACING independently of MOVEMENT
    arb.acquire(ControlChannel.LOOK, ControlPriority.SCRIPT)
    check(arb.headClaimed && !arb.isClaimed(ControlChannel.FACING))
    arb.release(ControlChannel.LOOK, ControlPriority.SCRIPT)
    check(!arb.headClaimed)
    arb.acquire(ControlChannel.FACING, ControlPriority.SCRIPT)
    check(arb.headClaimed)
    arb.clearAll()
    check(!arb.headClaimed && !arb.isClaimed(ControlChannel.MOVEMENT))
}

private fun testRouteAndLocomotion() {
    // RouteCursor modes
    val pts = listOf(Waypoint(0.0, 0.0, 0.0), Waypoint(5.0, 0.0, 0.0), Waypoint(10.0, 0.0, 0.0))
    val once = RouteCursor()
    check(once.start(pts, 1.0, RouteMode.ONCE, 1.0) == pts[0] && once.index == 0)
    check(once.advance() == pts[1] && once.index == 1)
    check(once.advance() == pts[2] && once.index == 2)
    check(once.advance() == null && once.index == -1 && once.isEmpty)

    val loop = RouteCursor()
    loop.start(pts, 1.0, RouteMode.LOOP, 1.0)
    check(loop.advance() == pts[1] && loop.advance() == pts[2] && loop.advance() == pts[0])

    val ping = RouteCursor()
    ping.start(pts, 1.0, RouteMode.PINGPONG, 1.0)
    check(ping.advance() == pts[1] && ping.advance() == pts[2] && ping.advance() == pts[1] && ping.advance() == pts[0] && ping.advance() == pts[1])

    // LocomotionController full state machine
    val host = FakeLocomotionHost()
    val arb = ControlArbitrator()
    val loco = LocomotionController(host, arb)
    check(loco.moveState == MoveState.AI)

    // 1. Path erased by interrupted AI goal must re-issue, NOT mark ARRIVED
    loco.moveTo(10.0, 0.0, 0.0, speed = 1.0, radius = 1.0)
    check(loco.moveState == MoveState.WALK && loco.isMoving)
    host.inProgress = false
    host.pathToken = null // simulates AI goal stop() wiping navigation path
    loco.tick()
    check(loco.moveState == MoveState.WALK && host.moveToCalls == 2) {
        "Erased path should re-issue instead of completing: state=${loco.moveState}, calls=${host.moveToCalls}"
    }

    // 2. Installed path finishes naturally -> ARRIVED with accurate residual error
    host.x = 8.0
    host.inProgress = false
    loco.tick()
    check(loco.moveState == MoveState.ARRIVED && abs(loco.arriveError - 2.0) < 1e-6)
    check(loco.movementClaimed) { "Claim must survive arrival" }

    // 3. Repeated path failure transitions to BLOCKED after MAX_GOTO_RETRIES
    host.x = 0.0
    host.failPathing = true
    loco.moveTo(20.0, 0.0, 0.0, speed = 1.0, radius = 0.5)
    repeat(LocomotionController.MAX_GOTO_RETRIES * (LocomotionController.GOTO_REPATH_RETRY + 2)) {
        loco.tick()
    }
    check(loco.moveState == MoveState.BLOCKED && abs(loco.arriveError - 20.0) < 1e-6)

    // 4. Multi-point walkPath advances through waypoints
    host.failPathing = false
    check(loco.walkPath(listOf(Waypoint(2.0, 0.0, 0.0), Waypoint(6.0, 0.0, 0.0)), 1.0, RouteMode.ONCE, 1.0))
    check(loco.routeIndex == 0 && loco.moveState == MoveState.WALK)
    host.x = 2.0
    loco.tick()
    check(loco.routeIndex == 1 && loco.moveState == MoveState.WALK)
    host.x = 6.0
    loco.tick()
    check(loco.routeIndex == -1 && loco.moveState == MoveState.ARRIVED)

    // 5. Follow target stops inside follow distance and preserves claim if target dies
    val followTarget = FakeFollowTarget(distSqr = 25.0)
    loco.setFollowDistance(3.0)
    loco.follow(followTarget, 1.2)
    check(loco.moveState == MoveState.FOLLOW && loco.isMoving)
    followTarget.distSqr = 4.0
    loco.tick()
    check(!loco.isMoving && !host.inProgress)
    followTarget.isAlive = false
    loco.tick()
    check(loco.moveState == MoveState.FOLLOW && loco.movementClaimed)

    // 6. Layered release: ACTION_ROOT hold does not release SCRIPT hold
    loco.hold(ControlPriority.SCRIPT)
    loco.hold(ControlPriority.ACTION_ROOT)
    loco.release(ControlPriority.ACTION_ROOT)
    check(loco.moveState == MoveState.HOLD && loco.movementClaimed)
    loco.release(ControlPriority.SCRIPT)
    check(loco.moveState == MoveState.AI && !loco.movementClaimed)

    // 7. Sub-block final approach closes fractional residual error (e.g. 1.34-block short stage mark)
    host.x = 0.0
    host.z = 0.0
    host.supportDirectSteer = true
    host.directSteerStep = 0.25
    loco.moveTo(-1.2, 0.0, -0.6, speed = 1.35, radius = 0.6)
    // Simulate vanilla PathNavigation ending immediately at the start block (short walk)
    host.inProgress = false
    host.done = true
    var approachLoops = 0
    while (loco.moveState == MoveState.WALK && approachLoops < 20) {
        loco.tick()
        approachLoops++
    }
    check(loco.moveState == MoveState.ARRIVED && loco.arriveError <= 0.6 && host.steerCalls > 0) {
        "Sub-block final approach should close short walk inside radius: state=${loco.moveState}, err=${loco.arriveError}, steers=${host.steerCalls}"
    }

    // 8. Sub-block final approach aborts cleanly when stalled against an obstacle (never hangs)
    host.x = 0.0
    host.z = 0.0
    host.directSteerStep = 0.0 // blocked by wall
    host.steerCalls = 0
    loco.moveTo(1.2, 0.0, 0.0, speed = 1.0, radius = 0.3)
    host.inProgress = false
    host.done = true
    var stallTicks = 0
    while (loco.moveState == MoveState.WALK && stallTicks < 30) {
        loco.tick()
        stallTicks++
    }
    check(loco.moveState == MoveState.ARRIVED && abs(loco.arriveError - 1.2) < 1e-6 && stallTicks <= LocomotionController.FINAL_APPROACH_STALL_TICKS + 2) {
        "Stalled final approach must terminate promptly: state=${loco.moveState}, err=${loco.arriveError}, ticks=$stallTicks"
    }
    host.supportDirectSteer = false
}

private fun testFacingAndActions() {
    // FacingMath wrap / shortest arc / yawTo
    check(abs(FacingMath.degreesDifference(170f, -170f) - 20f) < 1e-4f)
    check(abs(FacingMath.degreesDifference(-170f, 170f) - (-20f)) < 1e-4f)
    check(abs(FacingMath.yawTo(0.0, 5.0)!! - 0f) < 1e-4f)
    check(abs(FacingMath.yawTo(-5.0, 0.0)!! - 90f) < 1e-4f)
    check(abs(FacingMath.yawTo(5.0, 0.0)!! - (-90f)) < 1e-4f)
    check(FacingMath.yawTo(0.0, 0.0) == null)

    // FacingController smooth turn + snap + LOOK cooperation
    val arb = ControlArbitrator()
    val facingHost = FakeFacingHost(bodyYaw = 170f)
    val facing = FacingController(facingHost, arb)
    facing.face(-170.0, turnTicks = 4)
    repeat(4) { facing.tick() }
    check(abs(FacingMath.wrapDegrees(facingHost.bodyYaw) - (-170f)) < 1e-3f)
    check(facingHost.lastSyncHead) { "Without LOOK lease, FacingController should sync head yaw" }

    arb.acquire(ControlChannel.LOOK, ControlPriority.SCRIPT)
    facing.face(0.0, turnTicks = 0)
    facing.tick()
    check(abs(facingHost.bodyYaw) < 1e-3f && !facingHost.lastSyncHead)

    // Tracking a removed entity auto-clears facing and resets synced facing to NaN
    val trackTarget = FakeFacingTarget(x = 0.0, z = 10.0)
    facing.faceEntity(trackTarget, turnTicks = 0)
    facing.tick()
    check(!facingHost.syncedFacing.isNaN())
    trackTarget.isRemoved = true
    facing.tick()
    check(!facing.isClaimed && facingHost.syncedFacing.isNaN())

    // ActionController + GlbNpcActions registry + rooted chain + lease safety
    GlbNpcActions.register(GlbAction("bow_test", ticks = 3, roots = true))
    val locoHost = FakeLocomotionHost()
    val actionArb = ControlArbitrator()
    val loco = LocomotionController(locoHost, actionArb)
    val actionHost = FakeActionHost()
    val actions = ActionController(actionHost, actionArb, loco)

    // Rooted action from AI acquires ACTION_ROOT and returns to AI upon expiry
    check(actions.perform("bow_test"))
    check(actions.currentAction == "bow_test" && actions.isRooted)
    check(loco.movementClaimed && actionArb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.ACTION_ROOT)
    check(actionHost.startCount == 1)

    // Chaining a non-rooted action keeps ACTION_ROOT until the chain completes
    GlbNpcActions.register(GlbAction("wave_test", ticks = 2, roots = false))
    check(actions.perform("wave_test"))
    check(actions.currentAction == "wave_test" && actions.isRooted && actionHost.startCount == 2)
    actions.tick()
    check(actions.currentAction == "wave_test" && loco.movementClaimed)
    actions.tick()
    check(actions.currentAction == null && !actions.isRooted && !loco.movementClaimed && loco.moveState == MoveState.AI)
    check(actionHost.cleared)

    // Rooted action while SCRIPT holds movement must NOT drop SCRIPT lease when action ends
    loco.hold(ControlPriority.SCRIPT)
    check(actions.perform("bow_test"))
    repeat(3) { actions.tick() }
    check(actions.currentAction == null)
    check(loco.movementClaimed && actionArb.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.SCRIPT)
    check(loco.moveState == MoveState.HOLD)

    // Death cancels an active action on next tick
    check(actions.perform("bow_test"))
    actionHost.isDeadOrDying = true
    actions.tick()
    check(actions.currentAction == null)
}

private fun testPureDomainRules() {
    // FactionRules
    check(!FactionRules.sharesFaction(0, 0) && !FactionRules.isRivalFaction(0, 0))
    check(!FactionRules.isRivalFaction(0, 2) && !FactionRules.isRivalFaction(2, 0))
    check(FactionRules.sharesFaction(3, 3) && !FactionRules.isRivalFaction(3, 3))
    check(!FactionRules.sharesFaction(3, 4) && FactionRules.isRivalFaction(3, 4))

    // DialogueLinePicker
    val picker = DialogueLinePicker()
    val lines = listOf(GlbNpcLine("hi @target", "s1"), GlbNpcLine("bye @target", "s2"))
    check(picker.pick(0, lines, ordered = true) { 0 }?.text == "hi @target")
    check(picker.pick(0, lines, ordered = true) { 0 }?.text == "bye @target")
    check(picker.pick(0, lines, ordered = true) { 0 }?.text == "hi @target")
    check(picker.format("hi @target!", "Alex") == "hi Alex!")
    check(picker.pick(0, emptyList(), ordered = true) { 0 } == null)

    // LifecycleRules
    check(LifecycleRules.respawns(GlbNpcStats.SPAWN_YES))
    check(LifecycleRules.respawns(GlbNpcStats.SPAWN_DAY))
    check(LifecycleRules.respawns(GlbNpcStats.SPAWN_NIGHT))
    check(!LifecycleRules.respawns(GlbNpcStats.SPAWN_NO))
    check(!LifecycleRules.respawns(GlbNpcStats.SPAWN_NATURALLY))
    check(LifecycleRules.spawnAllowedNow(GlbNpcStats.SPAWN_DAY, isDay = true))
    check(!LifecycleRules.spawnAllowedNow(GlbNpcStats.SPAWN_DAY, isDay = false))
    check(LifecycleRules.spawnAllowedNow(GlbNpcStats.SPAWN_NIGHT, isDay = false))
    check(LifecycleRules.despawnsNaturally(GlbNpcStats.SPAWN_NATURALLY))

    // GlbNpcStats damage resistance priority
    val stats = GlbNpcStats(resistArrow = 1.5f, resistExplosion = 2.0f, resistMelee = 0.5f)
    check(abs(stats.resistanceMultiplier(isProjectile = true, isExplosion = true, isLivingAttacker = true) - 0.5f) < 1e-5f)
    check(abs(stats.resistanceMultiplier(isProjectile = false, isExplosion = true, isLivingAttacker = true) - 0.0f) < 1e-5f)
    check(abs(stats.resistanceMultiplier(isProjectile = false, isExplosion = false, isLivingAttacker = true) - 1.5f) < 1e-5f)
    check(abs(stats.resistanceMultiplier(isProjectile = false, isExplosion = false, isLivingAttacker = false) - 1.0f) < 1e-5f)
}

private fun testArchitectureBoundaries(projectRoot: Path) {
    val mainKotlin = projectRoot.resolve("src/main/kotlin/com/huashanlunjian/glbrender")
    check(Files.isDirectory(mainKotlin)) { "Expected source directory at $mainKotlin" }

    val defineIdFiles = ArrayList<String>()
    val reverseScriptImports = ArrayList<String>()

    Files.walk(mainKotlin).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.forEach { file ->
            val rel = mainKotlin.relativize(file).toString().replace('\\', '/')
            if (rel == "tools/NpcSelfTest.kt") return@forEach
            val nonCommentCode = Files.readAllLines(file)
                .filterNot { line ->
                    val trimmed = line.trim()
                    trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")
                }
                .joinToString("\n")
            if (nonCommentCode.contains("SynchedEntityData.defineId(")) {
                defineIdFiles += rel
            }
            val inCoreNpc = rel.startsWith("npc/") &&
                !rel.startsWith("npc/script/") &&
                !rel.startsWith("npc/net/")
            if (inCoreNpc && nonCommentCode.contains("import com.huashanlunjian.glbrender.npc.script.")) {
                reverseScriptImports += rel
            }
        }
    }

    check(defineIdFiles == listOf("npc/GlbNpc.kt")) {
        "Only npc/GlbNpc.kt may call SynchedEntityData.defineId (prevents vanilla cross-class WARN); found: $defineIdFiles"
    }
    check(reverseScriptImports.isEmpty()) {
        "Core npc/ entity & component packages must not import npc.script.*; found: $reverseScriptImports"
    }
}

private class FakeLocomotionHost : LocomotionHost {
    var x = 0.0
    var y = 0.0
    var z = 0.0
    override var isClientSide = false
    override var isDeadOrDying = false
    override var onGround = true
    var failPathing = false
    var inProgress = false
    var done = false
    var pathToken: Any? = null
    var moveToCalls = 0
    var sprintingState = false
    var supportDirectSteer = false
    var directSteerStep = 0.0
    var steerCalls = 0

    override fun distanceToSqr(x: Double, y: Double, z: Double): Double {
        val dx = this.x - x
        val dy = this.y - y
        val dz = this.z - z
        return dx * dx + dy * dy + dz * dz
    }

    override fun jump() {}
    override fun setSprinting(sprinting: Boolean) {
        sprintingState = sprinting
    }

    override fun moveToPoint(x: Double, y: Double, z: Double, speed: Double): Any? {
        moveToCalls++
        if (failPathing) {
            inProgress = false
            done = false
            pathToken = null
            return null
        }
        val token = Any()
        pathToken = token
        inProgress = true
        done = false
        return token
    }

    override fun moveToTarget(target: FollowTarget, speed: Double) {
        inProgress = !failPathing
    }

    override val isNavigationInProgress: Boolean get() = inProgress
    override val isNavigationDone: Boolean get() = done
    override val currentPathToken: Any? get() = pathToken
    override fun stopNavigation() {
        inProgress = false
        pathToken = null
    }

    override fun steerDirectlyTo(x: Double, y: Double, z: Double, speed: Double): Boolean {
        if (!supportDirectSteer) return false
        steerCalls++
        if (directSteerStep > 0.0) {
            val dx = x - this.x
            val dz = z - this.z
            val dist = kotlin.math.hypot(dx, dz)
            if (dist > 1e-6) {
                val step = minOf(dist, directSteerStep)
                this.x += dx / dist * step
                this.z += dz / dist * step
            }
        }
        return true
    }
}

private class FakeFollowTarget(var distSqr: Double) : FollowTarget {
    override var isRemoved = false
    override var isAlive = true
    override fun sameLevelAsHost(): Boolean = true
    override fun isSelf(): Boolean = false
    override fun distanceSqrFromHost(): Double = distSqr
}

private class FakeFacingHost(var bodyYaw: Float) : FacingHost {
    override var isClientSide = false
    override var x = 0.0
    override var z = 0.0
    override val currentBodyYaw: Float get() = bodyYaw
    var lastSyncHead = false
    var syncedFacing = Float.NaN

    override fun applyBodyYaw(yaw: Float, syncHead: Boolean) {
        bodyYaw = yaw
        lastSyncHead = syncHead
    }

    override fun writeSyncedFacing(yaw: Float) {
        syncedFacing = yaw
    }
}

private class FakeFacingTarget(override var x: Double, override var z: Double) : FacingTarget {
    override var isRemoved = false
    override var isAlive = true
    override fun isSelf(): Boolean = false
    override fun sameLevelAsHost(): Boolean = true
}

private class FakeActionHost : ActionHost {
    override var isClientSide = false
    override var isDeadOrDying = false
    var startCount = 0
    var lastId = ""
    var cleared = false

    override fun writeStartedAction(id: String) {
        startCount++
        lastId = id
        cleared = false
    }

    override fun writeClearedAction() {
        cleared = true
    }
}
