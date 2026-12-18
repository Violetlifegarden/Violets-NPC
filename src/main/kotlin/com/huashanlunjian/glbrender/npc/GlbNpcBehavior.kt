package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.npc.control.FacingMath
import com.huashanlunjian.glbrender.npc.control.LocomotionController
import com.huashanlunjian.glbrender.npc.control.MoveState
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

/**
 * Compatibility facade over [GlbNpc.controls] (`NpcControlHub`).
 *
 * All locomotion, look, facing, action, and priority-lease logic now lives in `com.huashanlunjian.glbrender.npc.control.*`.
 * Existing script callers keep working verbatim while new callers can target [GlbNpc.controls] directly.
 */
class GlbNpcBehavior(private val npc: GlbNpc) {
    private val hub get() = npc.controls

    val movementClaimed: Boolean get() = hub.movementClaimed
    val lookClaimed: Boolean get() = hub.lookClaimed
    val facingClaimed: Boolean get() = hub.facingClaimed
    val headClaimed: Boolean get() = hub.headClaimed
    val currentAction: String? get() = hub.action.currentAction
    val moveState: MoveState get() = hub.locomotion.moveState
    val arriveError: Double get() = hub.locomotion.arriveError
    val routeIndex: Int get() = hub.locomotion.routeIndex
    val isMoving: Boolean get() = hub.locomotion.isMoving

    fun moveTo(x: Double, y: Double, z: Double, speed: Double = 1.0, radius: Double = ARRIVE_RADIUS) {
        hub.locomotion.moveTo(x, y, z, speed, radius)
    }

    fun walkPath(
        points: List<Vec3>,
        speed: Double = 1.0,
        mode: Int = PATH_ONCE,
        radius: Double = ARRIVE_RADIUS,
    ): Boolean = hub.locomotion.walkPath(
        points = points.map { Waypoint(it.x, it.y, it.z) },
        speed = speed,
        mode = RouteMode.fromWireId(mode),
        radius = radius,
    )

    fun jump(): Boolean = hub.locomotion.jump()

    fun setFollowDistance(blocks: Double) = hub.locomotion.setFollowDistance(blocks)

    fun follow(entity: Entity, speed: Double = 1.0) {
        hub.locomotion.follow(hub.followTargetOf(entity), speed)
    }

    fun hold() = hub.locomotion.hold()

    fun release() = hub.release()

    fun setSprint(on: Boolean) = hub.locomotion.setSprint(on)

    fun perform(raw: String): Boolean = hub.action.perform(raw)

    fun cancelAction() = hub.action.cancelAction()

    fun lookAt(x: Double, y: Double, z: Double) = hub.look.lookAt(x, y, z)

    fun lookAt(entity: Entity) = hub.look.lookAt(entity)

    fun face(yaw: Double, turnTicks: Int = DEFAULT_FACE_TICKS) = hub.facing.face(yaw, turnTicks)

    fun facePoint(x: Double, z: Double, turnTicks: Int = DEFAULT_FACE_TICKS) = hub.facing.facePoint(x, z, turnTicks)

    fun faceEntity(entity: Entity, turnTicks: Int = DEFAULT_FACE_TICKS) =
        hub.facing.faceEntity(hub.facingTargetOf(entity), turnTicks)

    fun clearFace() = hub.facing.clear()

    fun tick() = hub.tick()

    companion object {
        const val ARRIVE_RADIUS = LocomotionController.ARRIVE_RADIUS
        const val DEFAULT_FACE_TICKS = FacingMath.DEFAULT_FACE_TICKS
        const val PATH_ONCE = 0
        const val PATH_LOOP = 1
        const val PATH_PINGPONG = 2
    }
}
