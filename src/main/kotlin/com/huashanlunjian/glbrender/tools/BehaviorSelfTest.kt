package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.client.npc.editor.RoleJobEditorRegistry
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.behavior.BehaviorDescriptor
import com.huashanlunjian.glbrender.npc.behavior.BehaviorRegistry
import com.huashanlunjian.glbrender.npc.combat.DamageResistanceTable
import com.huashanlunjian.glbrender.npc.combat.HitboxSpec
import com.huashanlunjian.glbrender.npc.combat.LootModes
import com.huashanlunjian.glbrender.npc.combat.NpcPursuitPolicy
import com.huashanlunjian.glbrender.npc.combat.NpcSightPolicy
import com.huashanlunjian.glbrender.npc.combat.NpcThreatTracker
import com.huashanlunjian.glbrender.npc.combat.RespawnClockMath
import com.huashanlunjian.glbrender.npc.combat.RestingCorpsePolicy
import com.huashanlunjian.glbrender.npc.combat.SignedKnockbackMath
import com.huashanlunjian.glbrender.npc.combat.TacticalMath
import com.huashanlunjian.glbrender.npc.combat.TacticalStrategyAdapter
import com.huashanlunjian.glbrender.npc.combat.TacticalStrategyDescriptor
import com.huashanlunjian.glbrender.npc.combat.TacticalStrategyRegistry
import com.huashanlunjian.glbrender.npc.combat.TacticalTypes
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.movement.MovementMedia
import com.huashanlunjian.glbrender.npc.movement.MovementMediumAdapter
import com.huashanlunjian.glbrender.npc.movement.MovementMediumDescriptor
import com.huashanlunjian.glbrender.npc.movement.MovementMediumRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementPatternDescriptor
import com.huashanlunjian.glbrender.npc.movement.MovementPatternRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementPatternStrategy
import com.huashanlunjian.glbrender.npc.movement.MovementPatterns
import com.huashanlunjian.glbrender.npc.movement.NpcInteractPolicy
import com.huashanlunjian.glbrender.npc.movement.NpcMovementService
import com.huashanlunjian.glbrender.npc.movement.PatrolPathConfig
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeAction
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeConfig
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeStateMachine
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeTickInput
import com.huashanlunjian.glbrender.npc.movement.SpeedProfile
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy
import com.huashanlunjian.glbrender.npc.rolejob.FollowerConfig
import com.huashanlunjian.glbrender.npc.rolejob.FollowerFollowAction
import com.huashanlunjian.glbrender.npc.rolejob.FollowerHireDecision
import com.huashanlunjian.glbrender.npc.rolejob.FollowerRole
import com.huashanlunjian.glbrender.npc.rolejob.FollowerRuntimeState
import com.huashanlunjian.glbrender.npc.rolejob.HealerConfig
import com.huashanlunjian.glbrender.npc.rolejob.HealerJob
import com.huashanlunjian.glbrender.npc.rolejob.HealerJobRules
import com.huashanlunjian.glbrender.npc.rolejob.HealerTargetMode
import com.huashanlunjian.glbrender.npc.rolejob.JobIds
import com.huashanlunjian.glbrender.npc.rolejob.NpcJob
import com.huashanlunjian.glbrender.npc.rolejob.NpcJobDescriptor
import com.huashanlunjian.glbrender.npc.rolejob.NpcJobRegistry
import com.huashanlunjian.glbrender.npc.rolejob.NpcRole
import com.huashanlunjian.glbrender.npc.rolejob.NpcRoleDescriptor
import com.huashanlunjian.glbrender.npc.rolejob.NpcRoleRegistry
import com.huashanlunjian.glbrender.npc.rolejob.RoleIds
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.phys.Vec3
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Headless self-test suite for NPC Behavior Waves (B1 movement, B2 combat/stats/hitbox/respawn, B3 roles/jobs).
 */
fun main(args: Array<String>) {
    val projectRoot = Path.of(args.firstOrNull() ?: ".").toAbsolutePath().normalize()
    var passed = 0

    fun suite(name: String, block: () -> Unit) {
        block()
        passed++
        println("[behaviorSelfTest] PASS: $name")
    }

    suite("1. Shared BehaviorRegistry ordering, collision rollback & module lifecycle") { testBehaviorRegistry() }
    suite("2. B1 SpeedProfile, StandingPolicy, PatrolPathConfig & NpcInteractPolicy") { testMovementPolicies() }
    suite("3. B1 ReturnHomeStateMachine smooth approach, retry deferral & timeout snap") { testReturnHomeStateMachine() }
    suite("4. B1 GlbNpcAi NBT compatibility, fractional speed & waypoint clamping") { testGlbNpcAiSerialization() }
    suite("5. B1 MovementMediumRegistry & MovementPatternRegistry extensibility") { testMovementRegistries() }
    suite("6. B2 TacticalStrategyRegistry, ThreatTracker, PursuitPolicy & SightPolicy") { testCombatTacticsAndPolicies() }
    suite("7. B2 47-Type MC 1.21.1 DamageResistanceTable, SignedKnockback, Hitbox & Respawn") { testDamageHitboxRespawn() }
    suite("8. B2 GlbNpcStats NBT compatibility & clamping") { testGlbNpcStatsSerialization() }
    suite("9. B3 NpcRoleRegistry, NpcJobRegistry & RoleJobEditorRegistry extensibility") { testRoleJobRegistries() }
    suite("10. B3 FollowerRole & HealerJob pure-JVM rules and GlbNpcAdvanced NBT") { testFollowerAndHealerBehavior() }
    suite("11. Static zero-MC purity boundaries for behavior core files") { testPureJvmBoundaries(projectRoot) }

    suite("12. Builder defaults, field limits and Advanced config round trip") {
        val descriptor = NpcJobRegistry.resolve(JobIds.BUILDER)
        val original = com.huashanlunjian.glbrender.npc.builder.BuilderConfig.fromTag(descriptor.defaultConfig())
        check(!original.enabled && !original.flying && original.blueprint == "glbrender:workshop")
        val configured = original.copy(enabled = true, flying = true, offsetX = 95, offsetZ = -85, siteRevision = 7)
        val adv = GlbNpcAdvanced(jobId = JobIds.BUILDER, jobConfig = configured.toTag())
        val restored = GlbNpcAdvanced.fromTag(adv.toTag()).coerced()
        check(restored.jobId == JobIds.BUILDER)
        check(com.huashanlunjian.glbrender.npc.builder.BuilderConfig.fromTag(restored.jobConfig) ==
            configured.copy(offsetX = 32, offsetZ = -32))
    }
    println("behaviorSelfTest: ALL $passed/12 suites PASSED.")
}

private data class DummyBehavior(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
) : BehaviorDescriptor

private fun testBehaviorRegistry() {
    val reg = BehaviorRegistry<DummyBehavior>("alpha")
    check(
        reg.registerModule(
            "core",
            listOf(
                DummyBehavior("beta", 1, "Beta", 200),
                DummyBehavior("alpha", 0, "Alpha", 100),
            ),
        ),
    )
    check(reg.registerModule("core", listOf(DummyBehavior("alpha", 0, "Alpha", 100))))
    check(reg.all().map { it.id } == listOf("alpha", "beta"))
    check(reg.resolve("missing")?.id == "alpha")
    check(reg.resolveByWireId(99)?.id == "alpha")
    check(reg.resolveByWireId(1)?.id == "beta")
    check(reg.displayNames().contentEquals(arrayOf("Alpha", "Beta")))

    check(
        !reg.registerModule(
            "bad",
            listOf(
                DummyBehavior("gamma", 2, "Gamma", 300),
                DummyBehavior("dup_wire", 1, "DupWire", 400),
            ),
        ),
    )
    check(reg.get("gamma") == null)

    check(reg.register("addon", DummyBehavior("gamma", 2, "Gamma", 150)))
    check(reg.all().map { it.id } == listOf("alpha", "gamma", "beta"))
    check(reg.unregisterModule("addon"))
    check(reg.all().map { it.id } == listOf("alpha", "beta"))
}

private fun testMovementPolicies() {
    val def = SpeedProfile(SpeedProfile.DEFAULT_SPEED_UNITS)
    check(abs(def.groundAttributeSpeed - 0.25) < 1e-9)
    check(abs(def.flyingAttributeSpeed - 0.50) < 1e-9)
    check(abs(def.swimSpeedMultiplier - 1.0) < 1e-9)
    check(!def.isStationary)

    val zero = SpeedProfile(0f)
    check(zero.isStationary && zero.groundAttributeSpeed == 0.0 && zero.swimSpeedMultiplier == 0.0)

    check(SpeedProfile(Float.NaN).sanitizedUnits == SpeedProfile.DEFAULT_SPEED_UNITS)
    check(SpeedProfile(999f).sanitizedUnits == SpeedProfile.MAX_SPEED_UNITS)
    check(SpeedProfile(-5f).sanitizedUnits == 0f)

    check(StandingPolicy.ROTATE_BODY.allowsRandomLook())
    check(StandingPolicy.ROTATE_BODY.allowsLookPlayer(true) && !StandingPolicy.ROTATE_BODY.allowsLookPlayer(false))
    check(!StandingPolicy.ROTATE_BODY.locksBodyYaw() && !StandingPolicy.ROTATE_BODY.locksHeadYaw())
    check(!StandingPolicy.FIXED_FACING.allowsRandomLook() && !StandingPolicy.FIXED_FACING.allowsLookPlayer(true))
    check(StandingPolicy.FIXED_FACING.locksBodyYaw() && StandingPolicy.FIXED_FACING.locksHeadYaw())
    check(!StandingPolicy.STALKING.allowsRandomLook() && StandingPolicy.STALKING.allowsLookPlayer(false))
    check(StandingPolicy.STALKING.lookRange() > StandingPolicy.ROTATE_BODY.lookRange())
    check(StandingPolicy.HEAD_ONLY.locksBodyYaw() && !StandingPolicy.HEAD_ONLY.locksHeadYaw())

    check(abs(NpcMovementService.normalizeOrientation(-90f) - 270f) < 1e-3f)
    check(abs(NpcMovementService.normalizeOrientation(450f) - 90f) < 1e-3f)
    check(NpcMovementService.normalizeOrientation(Float.NaN) == 0f)

    check(NpcInteractPolicy.shouldYieldToItemUse(true, isSneaking = false, isEditorItem = false, hasUseAnimation = true))
    check(!NpcInteractPolicy.shouldYieldToItemUse(false, isSneaking = false, isEditorItem = false, hasUseAnimation = true))
    check(!NpcInteractPolicy.shouldYieldToItemUse(true, isSneaking = true, isEditorItem = false, hasUseAnimation = true))

    val rawWaypoints = (0..80).map { Waypoint(it.toDouble(), 64.0, 0.0) } + Waypoint(Double.NaN, 0.0, 0.0)
    val clamped = PatrolPathConfig(rawWaypoints, RouteMode.PINGPONG, pauseTicks = 9999).coerced()
    check(clamped.waypoints.size == PatrolPathConfig.MAX_WAYPOINTS)
    check(clamped.pauseTicks == PatrolPathConfig.MAX_PAUSE_TICKS)
}

private fun testReturnHomeStateMachine() {
    val sm = ReturnHomeStateMachine()
    val cfg = ReturnHomeConfig(smoothArrival = true, timeoutTicks = 40, retryTolerance = 3.0, finalApproachRange = 1.5)
    val dest = Waypoint(10.5, 64.0, 10.5)

    val startAction = sm.begin(dest, forced = true)
    check(startAction is ReturnHomeAction.PathTo && sm.isActive && sm.forced)
    check(sm.shouldDeferStandingLook(StandingPolicy.FIXED_FACING))

    val a1 = sm.tick(
        ReturnHomeTickInput(15.0, 64.0, 10.5, true, false, false, 0.6, false, 0.25, 0.25, true),
        cfg,
    )
    check(a1 == ReturnHomeAction.None && sm.phase == ReturnHomeStateMachine.Phase.PATHING)

    val a2 = sm.tick(
        ReturnHomeTickInput(11.5, 64.0, 10.5, true, false, false, 0.6, true, 0.25, 0.25, true),
        cfg,
    )
    check(a2 is ReturnHomeAction.SteerDirect && a2.speedModifier in 0.08..1.0)
    check(sm.phase == ReturnHomeStateMachine.Phase.FINAL_APPROACH)

    val a3 = sm.tick(
        ReturnHomeTickInput(10.51, 64.0, 10.49, true, false, false, 0.6, true, 0.25, 0.25, true),
        cfg,
    )
    check(a3 == ReturnHomeAction.CompleteArrival && sm.phase == ReturnHomeStateMachine.Phase.ARRIVED)

    sm.reset()
    check(!sm.isActive && sm.target == null && !sm.forced)

    sm.begin(dest, forced = false)
    var snapped = false
    repeat(45) {
        val action = sm.tick(
            ReturnHomeTickInput(20.0, 64.0, 20.0, true, false, false, 0.6, false, 0.25, 0.25, true),
            cfg,
        )
        if (action is ReturnHomeAction.TeleportSnap) snapped = true
    }
    check(snapped)
    check(abs(ReturnHomeStateMachine.wideWaypointOffset(1.4f) - 1.0) < 1e-6)
}

private fun testGlbNpcAiSerialization() {
    val legacyTag = CompoundTag().apply {
        putInt("DoorMode", GlbNpcAi.DOOR_OPEN)
        putInt("WalkingRange", 18)
        putInt("MoveSpeed", 8)
    }
    val legacy = GlbNpcAi.fromTag(legacyTag)
    check(legacy.effectiveMoveSpeed() == 8.0f && legacy.movementMedium == MovementMedia.GROUND)
    check(legacy.smoothReturn && legacy.interactItemPriority)

    val rich = GlbNpcAi(
        movementMedium = MovementMedia.FLYING,
        movingType = MovementPatterns.PATROL_PATH,
        standingType = StandingPolicy.HEAD_ONLY.wireId,
        orientation = 135f,
        movingPattern = RouteMode.PINGPONG.wireId,
        movingPause = 45,
        movingPath = listOf(Waypoint(1.5, 64.0, 2.5), Waypoint(5.5, 66.0, -3.5)),
        smoothReturn = false,
        returnTimeoutSeconds = 90,
        interactItemPriority = false,
    ).apply { setFractionalSpeed(6.5f) }
    val restored = GlbNpcAi.fromTag(rich.toTag()).coerced()
    check(restored == rich)
    check(restored.moveSpeed == 7 && abs(restored.effectiveMoveSpeed() - 6.5f) < 1e-5f)
}

private fun testMovementRegistries() {
    MovementMediumRegistry.registerBuiltins()
    MovementPatternRegistry.registerBuiltins()
    check(MovementMediumRegistry.all().map { it.id } == listOf("ground", "flying", "swimming"))
    check(MovementPatternRegistry.all().map { it.id } == listOf("standing", "wandering", "patrol_path"))

    val extModule = "test:hover_addon"
    val dummyAdapter = object : MovementMediumAdapter {
        override val supportsGroundFinalApproach: Boolean = false
        override fun install(npc: GlbNpc, ai: GlbNpcAi) {}
        override fun syncSpeed(npc: GlbNpc, profile: SpeedProfile) {}
        override fun handleMountTravel(
            npc: GlbNpc,
            rider: LivingEntity,
            riderJumping: Boolean,
            jumpReady: Boolean,
            input: Vec3,
            superTravel: (Vec3) -> Unit,
        ): Boolean = false
    }
    val dummyPattern = object : MovementPatternStrategy {
        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> = emptyList()
    }
    check(MovementMediumRegistry.register(extModule, MovementMediumDescriptor("hover", 10, "Hover", 250, dummyAdapter)))
    check(MovementPatternRegistry.register(extModule, MovementPatternDescriptor("circle", 10, "Circle", 250, dummyPattern)))
    try {
        check(MovementMediumRegistry.resolve(10).id == "hover")
        check(MovementPatternRegistry.resolve(10).id == "circle")
    } finally {
        check(MovementMediumRegistry.unregisterModule(extModule))
        check(MovementPatternRegistry.unregisterModule(extModule))
    }
}

private fun testCombatTacticsAndPolicies() {
    TacticalStrategyRegistry.registerBuiltins()
    check(TacticalStrategyRegistry.all().map { it.id } == listOf("default", "dodge", "orbit"))
    val extMod = "test:ambush_tactic"
    check(
        TacticalStrategyRegistry.register(
            extMod,
            TacticalStrategyDescriptor(
                id = "ambush",
                wireId = 10,
                displayName = "Ambush",
                order = 250,
                adapter = object : TacticalStrategyAdapter {
                    override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> = emptyList()
                },
            ),
        ),
    )
    try {
        check(TacticalStrategyRegistry.resolve(10).id == "ambush")
    } finally {
        check(TacticalStrategyRegistry.unregisterModule(extMod))
    }
    check(TacticalStrategyRegistry.all().size == 3)

    val dodge = TacticalMath.computeDodgePoint(6.0, 64.0, 0.0, 0.0, 0.0, preferredRadius = 6.0, stepDistance = 3.0, strafeSign = 1)
    check(dodge.isFinite() && abs(hypot(dodge.x - 6.0, dodge.z) - 3.0) < 1e-4)

    val orbit = TacticalMath.computeOrbitPoint(6.0, 64.0, 0.0, 0.0, 0.0, orbitRadius = 6.0, clockwise = true, stepDegrees = 15.0)
    check(orbit.isFinite() && abs(hypot(orbit.x, orbit.z) - 6.0) < 1e-4 && orbit.z > 0.0)

    val tracker = NpcThreatTracker()
    val a = UUID.randomUUID()
    val b = UUID.randomUUID()
    tracker.recordDamage(a, 5f, 100L)
    tracker.recordDamage(b, 12f, 102L)
    tracker.recordDamage(a, 10f, 105L)
    check(tracker.inCombat && tracker.threatOf(a) == 15f && tracker.threatOf(b) == 12f)
    check(tracker.tick(105L, hasActiveTarget = true))
    check(!tracker.tick(110L, hasActiveTarget = true))
    check(tracker.tick(115L, hasActiveTarget = true))
    check(tracker.highestThreat { true } == a)
    check(tracker.highestThreat { it != a } == b)
    check(!tracker.tick(150L, hasActiveTarget = false))
    check(!tracker.inCombat && !tracker.hasThreatEntries())

    val pursuit = NpcPursuitPolicy()
    check(!pursuit.isDisengaging(100L))
    pursuit.triggerDisengage(100L, 60L)
    check(pursuit.isDisengaging(159L) && !pursuit.isDisengaging(160L))
    check(NpcPursuitPolicy.isOutsideRadius(true, 10, 0.0, 64.0, 0.0, 11.0, 64.0, 0.0))
    check(!NpcPursuitPolicy.isOutsideRadius(true, 10, 0.0, 64.0, 0.0, 9.0, 64.0, 0.0))

    check(NpcSightPolicy.canTraceSight(0.0, 64.0, 0.0, 10.0, 65.0, 10.0))
    check(!NpcSightPolicy.canTraceSight(Double.NaN, 64.0, 0.0, 10.0, 65.0, 10.0))
    check(!NpcSightPolicy.canTraceSight(0.0, 64.0, 0.0, 200.0, 64.0, 0.0))
}

private fun testDamageHitboxRespawn() {
    check(DamageResistanceTable.VANILLA_1_21_1_TYPES.size == 47)
    check(DamageResistanceTable.isKnownVanillaType("wind_charge"))
    check(DamageResistanceTable.isKnownVanillaType("campfire"))
    check(DamageResistanceTable.isKnownVanillaType("spit"))
    check(DamageResistanceTable.groupOf("wind_charge") == DamageResistanceTable.GROUP_ARROW)
    check(DamageResistanceTable.groupOf("spit") == DamageResistanceTable.GROUP_ARROW)

    val overrides = mapOf("magic" to 100f, "sonic_boom" to -100f, "wind_charge" to 50f)
    check(DamageResistanceTable.multiplierFor("magic", false, false, true, 1f, 1f, 1f, overrides) == 0f)
    check(abs(DamageResistanceTable.multiplierFor("sonic_boom", false, false, true, 1f, 1f, 1f, overrides) - 2f) < 1e-5f)
    check(abs(DamageResistanceTable.multiplierFor("wind_charge", true, false, true, 1f, 2f, 1f, overrides) - 0.5f) < 1e-5f)
    check(abs(DamageResistanceTable.multiplierFor("wind_charge", true, false, true, 1f, 1.5f, 1f, emptyMap()) - 0.5f) < 1e-5f)
    check(DamageResistanceTable.percentToMultiplier(1000f) == 0f)
    check(abs(DamageResistanceTable.percentToMultiplier(-1000f) - 11f) < 1e-5f)

    val push = SignedKnockbackMath.computeImpulse(3, 0.0, 0.0, 2.0, 0.0)!!
    check(push.vx > 0.0 && push.vy > 0.1)
    val pull = SignedKnockbackMath.computeImpulse(-3, 0.0, 0.0, 2.0, 0.0)!!
    check(pull.vx < 0.0 && pull.vy > 0.0)
    check(SignedKnockbackMath.computeImpulse(0, 0.0, 0.0, 2.0, 0.0) == null)

    val rect = HitboxSpec(HitboxSpec.STATE_SOLID, width = 5.0f, length = 2.0f, height = 3.6f).resolve(0.6f, 1.8f, 1.0f)
    check(abs(rect.dimensionsWidth - 5.0f) < 1e-5f && abs(rect.dimensionsHeight - 3.6f) < 1e-5f)
    check(abs(rect.halfX - 2.5) < 1e-5 && abs(rect.halfZ - 1.0) < 1e-5)
    check(rect.pickable && rect.pushable && abs(rect.requiredEntityRadius - 2.5) < 1e-5)

    val disabled = HitboxSpec(HitboxSpec.STATE_NONE).resolve(0.6f, 1.8f, 1.0f)
    check(!disabled.pickable && !disabled.pushable && disabled.dimensionsWidth <= 1e-4f)

    check(RestingCorpsePolicy.isRestingCorpse(isDead = true, respawns = true, corpseNoCollision = true))
    check(!RestingCorpsePolicy.isRestingCorpse(isDead = true, respawns = false, corpseNoCollision = true))
    check(!RestingCorpsePolicy.shouldHideCorpse(true, deathTicks = 10, hideDelayTicks = 20))
    check(RestingCorpsePolicy.shouldHideCorpse(true, deathTicks = 20, hideDelayTicks = 20))

    val due = RespawnClockMath.computeDueTick(diedAtTick = 1000L, respawnSeconds = 15)
    check(due == 1300L)
    check(RespawnClockMath.isReadyToRespawn(1300L, due, spawnAllowedNow = true))
}

private fun testGlbNpcStatsSerialization() {
    val legacy = GlbNpcStats.fromTag(CompoundTag().apply { putInt("MeleeStrength", 9) })
    check(legacy.meleeStrength == 9 && legacy.tacticalType == TacticalTypes.DEFAULT)
    check(legacy.corpseNoCollision && !legacy.realArmorEnabled && legacy.hitboxState == HitboxSpec.STATE_NORMAL)

    val rich = GlbNpcStats(
        meleeKnockback = -4,
        tacticalType = TacticalTypes.ORBIT,
        tacticalRadius = 8,
        pursuitLimited = true,
        pursuitRadius = 48,
        untargetable = true,
        realArmorEnabled = true,
        damageTypeOverrides = mapOf("magic" to 75f, "wind_charge" to -50f),
        hitboxState = HitboxSpec.STATE_SOLID,
        hitboxWidth = 1.4f,
        hitboxLength = 2.2f,
        hitboxHeight = 2.6f,
        corpseNoCollision = false,
        corpseHideDelay = 60,
        lootMode = LootModes.BURST,
    )
    val restored = GlbNpcStats.fromTag(rich.toTag()).coerced()
    check(restored == rich)
    check(restored.meleeKnockback == -4)
    check(restored.damageTypeOverride("minecraft:magic") == 75f)
}

private fun testRoleJobRegistries() {
    NpcRoleRegistry.registerBuiltins()
    NpcJobRegistry.registerBuiltins()
    RoleJobEditorRegistry.registerBuiltins()

    check(NpcRoleRegistry.all().map { it.id } == listOf(RoleIds.NONE, RoleIds.FOLLOWER))
    check(NpcJobRegistry.all().map { it.id } == listOf(JobIds.NONE, JobIds.HEALER, JobIds.BUILDER))
    check(JobIds.BUILDER in RoleJobEditorRegistry.registeredJobEditorIds())
    check(RoleIds.FOLLOWER in RoleJobEditorRegistry.registeredRoleEditorIds())
    check(JobIds.HEALER in RoleJobEditorRegistry.registeredJobEditorIds())

    // Dynamic third-party role/job extension & clean teardown
    val ext = "test:merchant_pack"
    check(
        NpcRoleRegistry.register(
            ext,
            NpcRoleDescriptor(
                id = "custom_trader",
                wireId = 20,
                displayName = "Trader",
                order = 200,
                hasEditor = true,
                factory = {
                    object : NpcRole {
                        override val id: String = "custom_trader"
                    }
                },
            ),
        ),
    )
    check(
        NpcJobRegistry.register(
            ext,
            NpcJobDescriptor(
                id = "custom_bard",
                wireId = 20,
                displayName = "Bard",
                order = 200,
                hasEditor = true,
                factory = {
                    object : NpcJob {
                        override val id: String = "custom_bard"
                    }
                },
            ),
        ),
    )
    try {
        check(NpcRoleRegistry.resolve("custom_trader").displayName == "Trader")
        check(NpcJobRegistry.resolve("custom_bard").displayName == "Bard")
        check(NpcRoleRegistry.resolve("unknown_role").id == RoleIds.NONE)
        check(NpcJobRegistry.resolve("unknown_job").id == JobIds.NONE)
    } finally {
        check(NpcRoleRegistry.unregisterModule(ext))
        check(NpcJobRegistry.unregisterModule(ext))
    }
    check(NpcRoleRegistry.all().size == 2 && NpcJobRegistry.all().size == 3)
}

private fun testFollowerAndHealerBehavior() {
    // FollowerRole pure-JVM state machine
    val fCfg = FollowerConfig(hireItemId = "minecraft:emerald", hireCost = 2, hireDurationMinutes = 1, teleportRange = 12, maxFollowersPerPlayer = 5).coerced()
    check(FollowerRuntimeState.evaluateHire(false, 0, fCfg, hasPayment = true) == FollowerHireDecision.ALLOW)
    check(FollowerRuntimeState.evaluateHire(true, 0, fCfg, hasPayment = true) == FollowerHireDecision.DENY_ALREADY_OWNED)
    check(FollowerRuntimeState.evaluateHire(false, 5, fCfg, hasPayment = true) == FollowerHireDecision.DENY_LIMIT_REACHED)
    check(FollowerRuntimeState.evaluateHire(false, 0, fCfg, hasPayment = false) == FollowerHireDecision.DENY_INSUFFICIENT_PAYMENT)
    val freeCfg = fCfg.copy(hireCost = 0).coerced()
    check(freeCfg.isFreeHire && FollowerRuntimeState.evaluateHire(false, 0, freeCfg, hasPayment = false) == FollowerHireDecision.ALLOW)

    val state = FollowerRuntimeState()
    val playerId = UUID.randomUUID()
    state.hire(playerId, fCfg)
    check(state.hasOwner && state.ownerUuid == playerId && state.following && state.remainingTicks == fCfg.durationTicks)
    check(!state.toggleFollowing() && !state.following)
    check(FollowerRuntimeState.evaluateFollowAction(false, 100.0, 12) == FollowerFollowAction.NONE)
    check(state.toggleFollowing() && state.following)
    check(FollowerRuntimeState.evaluateFollowAction(true, 4.0, 12) == FollowerFollowAction.STOP_NEAR_OWNER)
    check(FollowerRuntimeState.evaluateFollowAction(true, 64.0, 12) == FollowerFollowAction.MOVE_TO_OWNER)
    check(FollowerRuntimeState.evaluateFollowAction(true, 225.0, 12) == FollowerFollowAction.TELEPORT_TO_OWNER)
    check(FollowerRuntimeState.evaluateFollowAction(true, 225.0, 0) == FollowerFollowAction.MOVE_TO_OWNER)

    // Countdown expiry
    val shortState = FollowerRuntimeState().apply {
        ownerUuid = playerId
        remainingTicks = 2L
    }
    check(!shortState.tickCountdown(infiniteDuration = false))
    check(shortState.tickCountdown(infiniteDuration = false))
    check(!shortState.hasOwner)

    // HealerJob pure-JVM targeting rules
    check(!HealerJobRules.shouldAffect(HealerTargetMode.ALL, isSelf = true, isOwner = false, isSameFaction = false, isRivalFaction = false, isPlayer = false, isHostileMob = false))
    check(HealerJobRules.shouldAffect(HealerTargetMode.ALLIES, isSelf = false, isOwner = true, isSameFaction = false, isRivalFaction = false, isPlayer = true, isHostileMob = false))
    check(HealerJobRules.shouldAffect(HealerTargetMode.ALLIES, isSelf = false, isOwner = false, isSameFaction = true, isRivalFaction = false, isPlayer = false, isHostileMob = false))
    check(!HealerJobRules.shouldAffect(HealerTargetMode.ALLIES, isSelf = false, isOwner = false, isSameFaction = false, isRivalFaction = true, isPlayer = false, isHostileMob = false))
    check(!HealerJobRules.shouldAffect(HealerTargetMode.ALLIES, isSelf = false, isOwner = false, isSameFaction = false, isRivalFaction = false, isPlayer = false, isHostileMob = true))
    check(HealerJobRules.shouldAffect(HealerTargetMode.ENEMIES, isSelf = false, isOwner = false, isSameFaction = false, isRivalFaction = true, isPlayer = false, isHostileMob = false))
    check(HealerJobRules.shouldAffect(HealerTargetMode.ENEMIES, isSelf = false, isOwner = false, isSameFaction = false, isRivalFaction = false, isPlayer = false, isHostileMob = true))
    check(!HealerJobRules.shouldAffect(HealerTargetMode.ENEMIES, isSelf = false, isOwner = true, isSameFaction = false, isRivalFaction = false, isPlayer = true, isHostileMob = false))

    // GlbNpcAdvanced Role & Job NBT round-trip, deep copy isolation & unknown fallback
    val adv = GlbNpcAdvanced(
        roleId = RoleIds.FOLLOWER,
        roleConfig = FollowerRole.writeConfig(fCfg),
        jobId = JobIds.HEALER,
        jobConfig = HealerJob.writeConfig(HealerConfig(range = 12, intervalTicks = 40, targetMode = HealerTargetMode.ENEMIES.wireId, effectId = "minecraft:weakness", durationSeconds = 8, amplifier = 1, healAmount = 0f)),
    )
    val copy = adv.copyAdvanced()
    copy.roleConfig.putInt(FollowerRole.KEY_HIRE_COST, 99)
    check(FollowerRole.readConfig(adv.roleConfig).hireCost == 2) // deep-copy isolation

    val restored = GlbNpcAdvanced.fromTag(adv.toTag()).coerced()
    check(restored == adv)
    check(FollowerRole.readConfig(restored.roleConfig).hireCost == 2)
    check(HealerJob.readConfig(restored.jobConfig).range == 12)

    val unknown = GlbNpcAdvanced(roleId = "deleted_addon:role", jobId = "deleted_addon:job").coerced()
    check(unknown.roleId == RoleIds.NONE && unknown.jobId == JobIds.NONE)
    check(unknown.roleConfig.isEmpty && unknown.jobConfig.isEmpty)
}

private fun testPureJvmBoundaries(projectRoot: Path) {
    val root = projectRoot.resolve("src/main/kotlin/com/huashanlunjian/glbrender")
    val pureCoreFiles = listOf(
        "npc/behavior/BehaviorRegistry.kt",
        "npc/movement/NpcMovementCore.kt",
        "npc/movement/ReturnHomeStateMachine.kt",
        "npc/combat/NpcCombatCore.kt",
        "npc/combat/DamageResistanceTable.kt",
        "npc/rolejob/RoleJobCore.kt",
    )
    val forbidden = listOf("net.minecraft.", "net.neoforged.", "com.mojang.", "org.lwjgl.")
    for (rel in pureCoreFiles) {
        val file = root.resolve(rel)
        check(Files.isRegularFile(file)) { "Missing expected pure-JVM core file: $rel" }
        for (line in Files.readAllLines(file)) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("import ")) continue
            val imp = trimmed.removePrefix("import ").trim()
            check(forbidden.none { imp.startsWith(it) }) {
                "Pure-JVM boundary violation in $rel: forbidden import $imp"
            }
        }
    }
}
