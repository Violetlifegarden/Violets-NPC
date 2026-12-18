package com.huashanlunjian.glbrender.render.entity

import org.joml.Matrix4f

/**
 * Resolved draw geometry for one entity in one frame, always camera-relative.
 *
 * Owned and reused by [EntityRenderer] (one instance per pooled entity), so callers must treat it as
 * valid only during the frame that produced it — copy anything that needs to outlive that.
 */
class EntityRenderPose {
    /** Camera-relative model matrix, ready to submit as `ModelRenderRequest.modelMatrix`. */
    val bodyMatrix: Matrix4f = Matrix4f()

    /** Final yaw applied to [bodyMatrix], including the model's own yaw offset. */
    var yawRadians: Float = 0f

    var scale: Float = 1f

    /** Model-local vertical offset applied after [scale]. */
    var groundOffsetY: Float = 0f

    /**
     * World height of the scaled model top: `scale * (groundOffsetY + (asset.localTopY ?: bodyHeight))`.
     * The single source of truth for name-tag lift, mark rows, speech bubbles and the blob shadow.
     */
    var modelTopHeight: Float = 0f

    /** Un-scaled vanilla bounding-box height used for [modelTopHeight]. */
    var bodyHeight: Float = 0f

    /** Whether the base clip layer drove the skeleton this frame. */
    var baseClipDriven: Boolean = false

    /** Copies [bodyMatrix] into [out] for callers that must keep it past the frame. */
    fun copyBodyMatrix(out: Matrix4f): Matrix4f = out.set(bodyMatrix)
}
