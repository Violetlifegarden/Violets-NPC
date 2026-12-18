package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.stage.model.StageMath
import com.huashanlunjian.glbrender.stage.model.StageVec3
import com.huashanlunjian.glbrender.stage.runtime.CameraRigState
import com.huashanlunjian.glbrender.stage.runtime.CameraWorldView
import com.huashanlunjian.glbrender.stage.runtime.EntityHeadPose
import com.huashanlunjian.glbrender.stage.service.StagePacketMapper
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/**
 * Thin Minecraft client adapter over [CameraRigState].
 *
 * Translates incoming network packets via [StagePacketMapper], provides live [Minecraft] camera/entity/raycast
 * probes through [CameraWorldView], and hands resolved poses to [com.huashanlunjian.glbrender.mixin.GlbCameraMixin]
 * and `ViewportEvent.ComputeFov`. All interpolation, mode switching, lens persistence, and obstacle-recovery math
 * lives in the pure-JVM [CameraRigState].
 */
object GlbCameraController {
    /** Camera pose consumed by [com.huashanlunjian.glbrender.mixin.GlbCameraMixin]. */
    data class Pose(val position: Vec3, val yaw: Float, val pitch: Float, val roll: Float)

    private val rig = CameraRigState<ClientLevel>()

    private val worldView = object : CameraWorldView<ClientLevel> {
        override fun currentWorld(): ClientLevel? = Minecraft.getInstance().level

        override fun isPlayerAlive(): Boolean = Minecraft.getInstance().player?.isAlive == true

        override fun playerEyePosition(): StageVec3? = Minecraft.getInstance().player?.eyePosition?.toStage()

        override fun liveCameraPose(): Pair<StageVec3, StageVec3> {
            val camera = Minecraft.getInstance().gameRenderer.mainCamera
            val eye = camera.position.toStage()
            val look = StageMath.lookPoint(eye, camera.yRot, camera.xRot)
            return eye to look
        }

        override fun entityEyePosition(entityId: Int, partialTick: Float): StageVec3? {
            val entity = Minecraft.getInstance().level?.getEntity(entityId) ?: return null
            if (entity.isRemoved) return null
            return entity.getEyePosition(partialTick).toStage()
        }

        override fun entityHeadPose(entityId: Int, partialTick: Float): EntityHeadPose? {
            val entity = Minecraft.getInstance().level?.getEntity(entityId) ?: return null
            if (entity.isRemoved) return null
            return EntityHeadPose(
                eye = entity.getEyePosition(partialTick).toStage(),
                viewDirection = entity.getViewVector(partialTick).toStage(),
            )
        }

        override fun clearFraction(anchor: StageVec3, offset: StageVec3, distance: Double): Double {
            val player = Minecraft.getInstance().player ?: return 1.0
            val anchorVec = anchor.toMc()
            val offsetVec = offset.toMc()
            val direction = offsetVec.scale(1.0 / distance)
            val reference = if (abs(direction.y) > 0.99) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
            val side = direction.cross(reference).normalize()
            val up = side.cross(direction).normalize()
            var clear = distance
            val probes = arrayOf(
                Vec3.ZERO,
                side.scale(CAMERA_RADIUS),
                side.scale(-CAMERA_RADIUS),
                up.scale(CAMERA_RADIUS),
                up.scale(-CAMERA_RADIUS),
            )
            for (probe in probes) {
                val origin = anchorVec.add(probe)
                val hit = player.level().clip(
                    ClipContext(origin, origin.add(offsetVec), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player),
                )
                if (hit.type == HitResult.Type.MISS) continue
                val along = hit.location.subtract(anchorVec).dot(direction)
                clear = clear.coerceAtMost(along - OBSTACLE_MARGIN)
            }
            return (clear.coerceAtLeast(MIN_CLEARANCE) / distance).coerceIn(0.0, 1.0)
        }
    }

    fun apply(packet: ScriptCameraPacket) {
        val shot = StagePacketMapper.fromCameraPacket(packet) ?: return
        rig.applyShot(shot, worldView)
    }

    fun applyLens(packet: ScriptCameraLensPacket) {
        rig.applyLens(StagePacketMapper.fromCameraLensPacket(packet))
    }

    fun applyFov(vanillaFov: Double): Double? = rig.evaluateFov(vanillaFov)

    fun render(vanillaPosition: Vec3, vanillaYaw: Float, vanillaPitch: Float, partialTick: Float): Pose? {
        val pose = rig.evaluatePose(vanillaPosition.toStage(), vanillaYaw, vanillaPitch, partialTick, worldView)
            ?: return null
        return Pose(pose.position.toMc(), pose.yaw, pose.pitch, pose.roll)
    }

    fun release() {
        rig.release()
    }

    private fun Vec3.toStage(): StageVec3 = StageVec3(x, y, z)

    private fun StageVec3.toMc(): Vec3 = Vec3(x, y, z)

    /** Probe cross radius: slightly wider than the near plane so corners catch the camera. */
    private const val CAMERA_RADIUS = 0.3

    /** Stop this far short of the hit so the near plane never pokes through the block face. */
    private const val OBSTACLE_MARGIN = 0.25

    private const val MIN_CLEARANCE = 0.1
}
