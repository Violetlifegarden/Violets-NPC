package com.huashanlunjian.glbrender.npc.control

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.world.entity.Entity

/**
 * Aggregates the NPC's four orthogonal control channels behind a single [ControlArbitrator]:
 * [locomotion], [look], [facing], and [action].
 */
class NpcControlHub(private val npc: GlbNpc) {
    val arbitrator = ControlArbitrator()

    val locomotion: LocomotionController = LocomotionController(
        host = MinecraftLocomotionHost(npc),
        arbitrator = arbitrator,
    )

    val look: LookController = LookController(npc, arbitrator)

    val facing: FacingController = FacingController(
        host = MinecraftFacingHost(npc),
        arbitrator = arbitrator,
    )

    val action: ActionController = ActionController(
        host = MinecraftActionHost(npc),
        arbitrator = arbitrator,
        locomotion = locomotion,
    )

    val movementClaimed: Boolean get() = arbitrator.isClaimed(ControlChannel.MOVEMENT)
    val lookClaimed: Boolean get() = arbitrator.isClaimed(ControlChannel.LOOK)
    val facingClaimed: Boolean get() = arbitrator.isClaimed(ControlChannel.FACING)
    val headClaimed: Boolean get() = arbitrator.headClaimed

    /** Called once per server tick right after `super.tick()` so active claims override AI goals cleanly. */
    fun tick() {
        action.tick()
        locomotion.tick()
        look.tick()
        facing.tick()
    }

    /** Hands locomotion, look, facing, and any active action back to autonomous AI. */
    fun release() {
        action.clearWithoutLocomotionRelease()
        locomotion.releaseAll()
        look.clearAll()
        facing.clearAll()
        arbitrator.clearAll()
    }

    /** Wraps a Minecraft [Entity] as a [FollowTarget] for [LocomotionController.follow]. */
    fun followTargetOf(entity: Entity): FollowTarget = MinecraftFollowTarget(npc, entity)

    /** Wraps a Minecraft [Entity] as a [FacingTarget] for [FacingController.faceEntity]. */
    fun facingTargetOf(entity: Entity): FacingTarget = MinecraftFacingTarget(npc, entity)
}

private class MinecraftFollowTarget(
    private val npc: GlbNpc,
    val entity: Entity,
) : FollowTarget {
    override val isRemoved: Boolean get() = entity.isRemoved
    override val isAlive: Boolean get() = entity.isAlive
    override fun sameLevelAsHost(): Boolean = entity.level() === npc.level()
    override fun isSelf(): Boolean = entity === npc
    override fun distanceSqrFromHost(): Double = npc.distanceToSqr(entity)
}

private class MinecraftFacingTarget(
    private val npc: GlbNpc,
    private val entity: Entity,
) : FacingTarget {
    override val isRemoved: Boolean get() = entity.isRemoved
    override val isAlive: Boolean get() = entity.isAlive
    override val x: Double get() = entity.x
    override val z: Double get() = entity.z
    override fun isSelf(): Boolean = entity === npc
    override fun sameLevelAsHost(): Boolean = entity.level() === npc.level()
}

private class MinecraftLocomotionHost(private val npc: GlbNpc) : LocomotionHost {
    override val isClientSide: Boolean get() = npc.level().isClientSide
    override val isDeadOrDying: Boolean get() = npc.isDeadOrDying
    override val onGround: Boolean get() = npc.onGround()
    override fun distanceToSqr(x: Double, y: Double, z: Double): Double = npc.distanceToSqr(x, y, z)
    override fun jump() = npc.jumpControl.jump()
    override fun setSprinting(sprinting: Boolean) {
        npc.isSprinting = sprinting
    }

    override fun moveToPoint(x: Double, y: Double, z: Double, speed: Double): Any? =
        // Vanilla's 4-arg moveTo(x,y,z,speed) hardcodes accuracy=1, which stops 1 block short (or finishes
        // immediately on short <=1.4-block stage walks). Pass accuracy=0 so A* routes into the exact target block.
        if (npc.navigation.moveTo(x, y, z, 0, speed)) npc.navigation.path else null

    override fun moveToTarget(target: FollowTarget, speed: Double) {
        val entity = (target as? MinecraftFollowTarget)?.entity ?: return
        npc.navigation.moveTo(entity, speed)
    }

    override val isNavigationInProgress: Boolean get() = npc.navigation.isInProgress
    override val isNavigationDone: Boolean get() = npc.navigation.isDone
    override val currentPathToken: Any? get() = npc.navigation.path
    override fun stopNavigation() = npc.navigation.stop()

    override fun steerDirectlyTo(x: Double, y: Double, z: Double, speed: Double): Boolean {
        npc.moveControl.setWantedPosition(x, y, z, speed)
        return true
    }
}

private class MinecraftFacingHost(private val npc: GlbNpc) : FacingHost {
    override val isClientSide: Boolean get() = npc.level().isClientSide
    override val x: Double get() = npc.x
    override val z: Double get() = npc.z
    override val currentBodyYaw: Float get() = npc.yBodyRot

    override fun applyBodyYaw(yaw: Float, syncHead: Boolean) {
        npc.setYRot(yaw)
        npc.yBodyRot = yaw
        if (syncHead) npc.setYHeadRot(yaw)
    }

    override fun writeSyncedFacing(yaw: Float) {
        npc.data.facingYaw = yaw
    }
}

private class MinecraftActionHost(private val npc: GlbNpc) : ActionHost {
    override val isClientSide: Boolean get() = npc.level().isClientSide
    override val isDeadOrDying: Boolean get() = npc.isDeadOrDying
    override fun writeStartedAction(id: String) = npc.data.startRuntimeAction(id)
    override fun writeClearedAction() = npc.data.clearRuntimeAction()
}
