package com.huashanlunjian.glbrender.npc.control

import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

/**
 * Head-look controller owning [ControlChannel.LOOK] claims (fixed world point or tracked entity).
 */
class LookController(
    private val npc: GlbNpc,
    private val arbitrator: ControlArbitrator,
) {
    private var lookPoint: Vec3? = null
    private var lookEntity: Entity? = null

    val isClaimed: Boolean
        get() = arbitrator.isClaimed(ControlChannel.LOOK)

    fun lookAt(x: Double, y: Double, z: Double, priority: ControlPriority = ControlPriority.SCRIPT) {
        if (npc.level().isClientSide || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        arbitrator.acquire(ControlChannel.LOOK, priority, "lookAtPoint")
        lookEntity = null
        lookPoint = Vec3(x, y, z)
        npc.lookControl.setLookAt(x, y, z)
    }

    fun lookAt(entity: Entity, priority: ControlPriority = ControlPriority.SCRIPT) {
        if (npc.level().isClientSide) return
        arbitrator.acquire(ControlChannel.LOOK, priority, "lookAtEntity")
        lookPoint = null
        lookEntity = entity
        npc.lookControl.setLookAt(entity, LOOK_SPEED, LOOK_SPEED)
    }

    fun clear(priority: ControlPriority = ControlPriority.SCRIPT) {
        arbitrator.release(ControlChannel.LOOK, priority)
        if (!arbitrator.isClaimed(ControlChannel.LOOK)) {
            lookPoint = null
            lookEntity = null
        }
    }

    fun clearAll() {
        lookPoint = null
        lookEntity = null
        for (priority in ControlPriority.entries) {
            if (priority != ControlPriority.AI) arbitrator.release(ControlChannel.LOOK, priority)
        }
    }

    fun tick() {
        val entity = lookEntity
        if (entity != null) {
            if (entity.isRemoved) {
                lookEntity = null
                clearAll()
            } else {
                npc.lookControl.setLookAt(entity, LOOK_SPEED, LOOK_SPEED)
            }
            return
        }
        val point = lookPoint ?: return
        npc.lookControl.setLookAt(point.x, point.y, point.z)
    }

    companion object {
        const val LOOK_SPEED = 30f
    }
}
