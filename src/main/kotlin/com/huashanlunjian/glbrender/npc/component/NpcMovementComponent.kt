package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.ai.GlbDoorGoal
import com.huashanlunjian.glbrender.npc.ai.GlbFollowPlayerGoal
import com.huashanlunjian.glbrender.npc.ai.GlbIndoorShelterGoal
import com.huashanlunjian.glbrender.npc.ai.GlbLookPlayerGoal
import com.huashanlunjian.glbrender.npc.ai.GlbRandomLookGoal
import com.huashanlunjian.glbrender.npc.ai.GlbRestrictSunGoal
import com.huashanlunjian.glbrender.npc.ai.GlbReturnHomeGoal
import com.huashanlunjian.glbrender.npc.ai.GlbSitGoal
import com.huashanlunjian.glbrender.npc.ai.GlbStandingOrientationGoal
import com.huashanlunjian.glbrender.npc.ai.GlbSunShelterGoal
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.ai.NpcGoalRegistrar
import com.huashanlunjian.glbrender.npc.control.ControlChannel
import com.huashanlunjian.glbrender.npc.control.ControlPriority
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import com.huashanlunjian.glbrender.npc.movement.MountInputReader
import com.huashanlunjian.glbrender.npc.movement.MovementMedia
import com.huashanlunjian.glbrender.npc.movement.MovementMediumAdapter
import com.huashanlunjian.glbrender.npc.movement.MovementMediumDescriptor
import com.huashanlunjian.glbrender.npc.movement.MovementMediumRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementPatternRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementSnapshot
import com.huashanlunjian.glbrender.npc.movement.NpcMovementService
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeStateMachine
import com.huashanlunjian.glbrender.npc.movement.SpeedProfile
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy
import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.level.pathfinder.PathType
import net.minecraft.world.phys.Vec3

/**
 * Owns the NPC's universal movement service ([NpcMovementService]), pluggable movement media
 * ([MovementMediumRegistry]), autonomous movement patterns ([MovementPatternRegistry]), smooth return-home
 * state machine, home anchor tracking, dynamic water pathing malus, rider mount steering, and synced facing.
 */
class NpcMovementComponent(private val npc: GlbNpc) : NpcComponent, NpcMovementService {
    override val id: String = ID

    private var homePos: BlockPos = BlockPos.ZERO
    private var homeSet = false
    private var mountStepBoost = false
    private var mountJumpCooldown = 0
    private var appliedWaterMalus = Float.NaN
    private var installedMediumWireId: Int = -1
    private var mediumOverrideOwner: Any? = null
    private var mediumOverride: Int? = null
    private var activeMedium: MovementMediumDescriptor = MovementMediumRegistry.resolve(MovementMedia.GROUND)
    private var movementPaused: Boolean = false
    /** Transient strafe/forward axes in the NPC's local frame. Null leaves pathfinding in charge. */
    internal var manualTravel: Vec3? = null
    private var forcedReturnRequested: Boolean = false
    private var patrolling: Boolean = false
    private var patrolWaypointIndex: Int = -1

    internal val returnHomeMachine = ReturnHomeStateMachine()

    fun homeAnchor(): BlockPos? = if (homeSet) homePos else null

    fun setHomeAnchor(pos: BlockPos) {
        homePos = pos.immutable()
        homeSet = true
    }

    fun distanceToHomeSqr(): Double =
        if (!homeSet) 0.0 else npc.distanceToSqr(homePos.x + 0.5, homePos.y + 0.5, homePos.z + 0.5)

    fun homeRangeSqr(): Double {
        val range = npc.data.ai.ai.walkingRange.toDouble()
        return range * range
    }

    internal fun activeMediumAdapter(): MovementMediumAdapter = activeMedium.adapter

    internal fun hasForcedReturnRequest(): Boolean = forcedReturnRequested

    internal fun clearForcedReturnRequest() {
        forcedReturnRequested = false
    }

    internal fun updatePatrolStatus(active: Boolean, index: Int) {
        patrolling = active
        patrolWaypointIndex = if (active) index else -1
    }

    // ---- NpcMovementService implementation ----

    override fun activeMediumId(): String = activeMedium.id

    override fun activePatternId(): String = MovementPatternRegistry.resolve(npc.data.ai.ai.movingType).id

    override fun standingPolicy(): StandingPolicy = npc.data.ai.ai.standingPolicy()

    override fun speedProfile(): SpeedProfile = npc.data.ai.ai.speedProfile()

    override fun isMovementPaused(): Boolean = movementPaused

    override fun setMovementPaused(paused: Boolean) {
        if (movementPaused == paused) return
        movementPaused = paused
        if (paused) {
            stopActiveMovement()
        }
    }

    override fun navigateTo(x: Double, y: Double, z: Double, speedScale: Double): Boolean {
        if (npc.level().isClientSide || movementPaused || speedProfile().isStationary) return false
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !speedScale.isFinite()) return false
        return npc.navigation.moveTo(x, y, z, 0, speedScale.coerceIn(0.1, 4.0))
    }

    override fun stopActiveMovement() {
        returnHomeMachine.reset()
        forcedReturnRequested = false
        npc.navigation.stop()
        npc.xxa = 0f
        npc.zza = 0f
    }

    override fun requestReturnHome(forced: Boolean) {
        if (npc.level().isClientSide) return
        if (forced) {
            forcedReturnRequested = true
        }
    }

    override fun cancelReturnHome() {
        forcedReturnRequested = false
        returnHomeMachine.reset()
    }

    override fun isReturningHome(): Boolean = returnHomeMachine.isActive

    override fun standingOrientationYaw(): Float = npc.data.ai.ai.orientation

    override fun snapshot(): MovementSnapshot = MovementSnapshot(
        mediumId = activeMediumId(),
        patternId = activePatternId(),
        standingPolicy = standingPolicy(),
        speedUnits = speedProfile().sanitizedUnits,
        isReturningHome = isReturningHome(),
        isPatrolling = patrolling,
        patrolIndex = patrolWaypointIndex,
        isPaused = movementPaused,
        controlMoveState = npc.controls.locomotion.moveState,
    )

    // ---- NpcComponent lifecycle ----

    override fun registerGoals(npc: GlbNpc, registrar: NpcGoalRegistrar) {
        registrar.addGoal(NpcGoalPriority.SIT, GlbSitGoal(npc))
        registrar.addGoal(NpcGoalPriority.FOLLOW, GlbFollowPlayerGoal(npc))
        registrar.addGoal(NpcGoalPriority.RETURN_HOME, GlbReturnHomeGoal(npc))
        registrar.addGoal(NpcGoalPriority.DOOR, GlbDoorGoal(npc))
        registrar.addGoal(NpcGoalPriority.SHELTER, GlbIndoorShelterGoal(npc))
        registrar.addGoal(NpcGoalPriority.SHELTER, GlbSunShelterGoal(npc))
        registrar.addGoal(NpcGoalPriority.SHELTER, GlbRestrictSunGoal(npc))
        for (descriptor in MovementPatternRegistry.all()) {
            for ((priority, goal) in descriptor.strategy.createGoals(npc)) {
                registrar.addGoal(priority, goal)
            }
        }
        registrar.addGoal(NpcGoalPriority.LOOK_PLAYER, GlbLookPlayerGoal(npc))
        registrar.addGoal(NpcGoalPriority.RANDOM_LOOK, GlbRandomLookGoal(npc))
        registrar.addGoal(NpcGoalPriority.RANDOM_LOOK, GlbStandingOrientationGoal(npc))
    }

    /** Server-only temporary locomotion. Config edits during a scope take effect when its owner releases it. */
    internal fun acquireWorkMedium(owner: Any, wireId: Int): Boolean {
        if (npc.level().isClientSide || (mediumOverrideOwner != null && mediumOverrideOwner !== owner)) return false
        if (mediumOverrideOwner === owner && mediumOverride == wireId) return true
        mediumOverrideOwner = owner
        mediumOverride = wireId
        npc.navigation.stop()
        syncEffectiveMedium()
        return true
    }

    internal fun releaseWorkMedium(owner: Any) {
        if (mediumOverrideOwner !== owner) return
        npc.navigation.stop()
        mediumOverrideOwner = null
        mediumOverride = null
        syncEffectiveMedium()
    }

    override fun onSyncConfig(npc: GlbNpc, domain: NpcDataDomain?) {
        if (domain != null && domain != NpcDataDomain.AI) return
        if (npc.level().isClientSide) return
        syncEffectiveMedium()
        if (!homeSet) {
            homePos = npc.blockPosition()
            homeSet = true
        }
    }

    private fun syncEffectiveMedium() {
        val ai = npc.data.ai.ai
        val resolvedMedium = MovementMediumRegistry.resolve(mediumOverride ?: ai.movementMedium)
        if (resolvedMedium.wireId != installedMediumWireId) {
            returnHomeMachine.reset()
            npc.navigation.stop()
            activeMedium = resolvedMedium
            installedMediumWireId = resolvedMedium.wireId
            resolvedMedium.adapter.install(npc, ai)
        }
        appliedWaterMalus = Float.NaN
        refreshWaterMalus(npc)
        activeMedium.adapter.syncSpeed(npc, ai.speedProfile())
    }

    override fun onServerTick(npc: GlbNpc) {
        if (mountJumpCooldown > 0) mountJumpCooldown--
        if (movementPaused) {
            if (!npc.navigation.isDone) npc.navigation.stop()
            npc.deltaMovement = Vec3(0.0, npc.deltaMovement.y.coerceAtMost(0.0), 0.0)
            return
        }
        if (npc.controls.movementClaimed && returnHomeMachine.isActive) {
            returnHomeMachine.reset()
            forcedReturnRequested = false
        }
        npc.controls.tick()
        refreshWaterMalus(npc)
    }

    override fun onClientTick(npc: GlbNpc) {
        if (mountJumpCooldown > 0) mountJumpCooldown--
        val facing = npc.facingYaw
        if (!facing.isNaN()) {
            npc.setYRot(facing)
            npc.yBodyRot = facing
        }
    }

    fun controllingPassenger(fallback: () -> LivingEntity?): LivingEntity? =
        if (npc.data.ai.ai.mountControl) npc.passengers.firstOrNull() as? LivingEntity
        else fallback()

    fun handleTravel(input: Vec3, superTravel: (Vec3) -> Unit) {
        if (movementPaused) {
            superTravel(Vec3.ZERO)
            return
        }
        val rider = if (npc.data.ai.ai.mountControl) npc.controllingPassenger else null
        if (rider == null) {
            if (mountStepBoost) {
                npc.getAttribute(Attributes.STEP_HEIGHT)?.baseValue = DEFAULT_STEP_HEIGHT
                mountStepBoost = false
            }
            val axes = manualTravel
            if (axes != null && !npc.level().isClientSide && !npc.isPassenger && !npc.isVehicle &&
                npc.controls.arbitrator.ownerPriority(ControlChannel.MOVEMENT) == ControlPriority.EXTERNAL &&
                !npc.controls.action.isRooted
            ) {
                npc.speed = npc.getAttributeValue(Attributes.MOVEMENT_SPEED).toFloat()
                superTravel(axes)
                return
            }
            superTravel(input)
            return
        }
        if (!mountStepBoost) {
            npc.getAttribute(Attributes.STEP_HEIGHT)?.baseValue = MOUNT_STEP_HEIGHT
            mountStepBoost = true
        }
        if (!npc.isControlledByLocalInstance) {
            superTravel(input)
            return
        }
        val riderJumping = MountInputReader.isJumping(rider)
        val medium = if (npc.level().isClientSide) MovementMediumRegistry.resolve(npc.data.ai.ai.movementMedium) else activeMedium
        val jumped = medium.adapter.handleMountTravel(
            npc = npc,
            rider = rider,
            riderJumping = riderJumping,
            jumpReady = mountJumpCooldown == 0,
            input = input,
            superTravel = superTravel,
        )
        if (jumped) {
            mountJumpCooldown = MOUNT_JUMP_COOLDOWN_TICKS
        }
    }

    override fun save(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        if (homeSet) tag.putLong(KEY_HOME, homePos.asLong())
        if (movementPaused) tag.putBoolean(KEY_PAUSED, true)
    }

    override fun load(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        if (tag.contains(KEY_HOME)) {
            homePos = BlockPos.of(tag.getLong(KEY_HOME))
            homeSet = true
        }
        movementPaused = tag.getBoolean(KEY_PAUSED)
    }

    private fun refreshWaterMalus(npc: GlbNpc) {
        val ai = npc.data.ai.ai
        val malus = if (activeMedium.wireId == MovementMedia.SWIMMING) {
            0f
        } else if (ai.avoidsWater && !npc.isInWater && !npc.isInLava) {
            -1f
        } else {
            0f
        }
        if (malus == appliedWaterMalus) return
        npc.setPathfindingMalus(PathType.WATER, malus)
        appliedWaterMalus = malus
    }

    companion object {
        const val ID = "movement"
        private const val KEY_HOME = "GlbHome"
        private const val KEY_PAUSED = "GlbMovePaused"
        private const val DEFAULT_STEP_HEIGHT = 0.6
        private const val MOUNT_STEP_HEIGHT = 1.1
        private const val MOUNT_JUMP_COOLDOWN_TICKS = 10
    }
}
