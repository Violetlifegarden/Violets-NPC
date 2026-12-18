package com.huashanlunjian.glbrender.render.entity

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.pose.DefaultRigSocketResolver
import com.huashanlunjian.glbrender.render.pose.RigSocket
import com.huashanlunjian.glbrender.render.pose.RigSocketResolver
import com.huashanlunjian.glbrender.render.pose.SocketTransform
import org.joml.Matrix4f
import org.joml.Quaternionf
import top.fifthlight.blazerod.render.api.resource.ModelInstance

/**
 * Held-item placement: socket transform -> item matrix, with the per-hand tuning that used to be
 * scattered between the NPC and player draw paths.
 *
 * The generated matrix is camera-relative and replaces (not multiplies) the pose matrix of the
 * item pass, matching how vanilla's `ItemRenderer.renderStatic` expects to be positioned.
 */
data class HeldItemPlacement(
    val scale: Float = DefaultRigSocketResolver.HAND_ITEM_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val offsetZ: Float = 0f,
    val rotXDeg: Float = 0f,
    val rotYDeg: Float = 0f,
    val rotZDeg: Float = 0f,
    /**
     * When true the X offset is mirrored for the left hand, so a positive [offsetX] reads as "outward"
     * on both hands. The default offsets are zero, making this a no-op until tuned.
     */
    val mirrorLeftOffset: Boolean = true,
) {
    /**
     * Writes the item matrix for [socket] into [out] and returns true, or returns false when the rig
     * has no resolvable grip for that socket (nothing should be drawn).
     *
     * [socketScratch] must be caller-owned so a frame with two held items never allocates.
     */
    fun writeMatrix(
        pose: EntityRenderPose,
        asset: ModelAsset,
        instance: ModelInstance,
        resolver: RigSocketResolver,
        socket: RigSocket,
        leftHanded: Boolean,
        socketScratch: SocketTransform,
        out: Matrix4f,
    ): Boolean {
        if (!resolver.resolve(asset, instance, socket, socketScratch)) return false
        out.set(pose.bodyMatrix)
        asset.scene.renderTransform?.applyOnMatrix(out)
        out.translate(socketScratch.position.x, socketScratch.position.y, socketScratch.position.z)
        out.rotate(socketScratch.rotation)
        if (rotXDeg != 0f) out.rotateX(toRadians(rotXDeg))
        if (rotYDeg != 0f) out.rotateY(toRadians(rotYDeg))
        if (rotZDeg != 0f) out.rotateZ(toRadians(rotZDeg))
        if (offsetX != 0f || offsetY != 0f || offsetZ != 0f) {
            val sign = if (leftHanded && mirrorLeftOffset) -1f else 1f
            out.translate(sign * offsetX, offsetY, offsetZ)
        }
        out.scale(scale)
        return true
    }

    private fun toRadians(degrees: Float): Float = Math.toRadians(degrees.toDouble()).toFloat()
}

/**
 * Camera-facing billboard layout above a model: name tag row, mark row and speech bubble all use it.
 *
 * Produces `translate(0, modelTopHeight + gap, 0) * rotate(cameraOrientation) * scale(scale, -scale, scale)`,
 * the exact sequence vanilla name tags use, so glyphs stay upright. Multiply the result onto the
 * entity-positioned pose matrix.
 */
object BillboardAnchor {
    fun write(
        modelTopHeight: Float,
        gap: Float,
        scale: Float,
        cameraOrientation: Quaternionf,
        out: Matrix4f,
    ): Matrix4f {
        out.identity()
            .translation(0f, modelTopHeight + gap, 0f)
            .rotate(cameraOrientation)
            .scale(scale, -scale, scale)
        return out
    }
}
