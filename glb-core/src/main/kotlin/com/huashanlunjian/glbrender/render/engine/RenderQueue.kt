package com.huashanlunjian.glbrender.render.engine

import org.joml.Matrix4fc
import top.fifthlight.blazerod.gl.GlbOverlay
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.render.api.resource.MaterialMode
import top.fifthlight.blazerod.render.api.resource.ModelInstance

/**
 * Logical submission channel inside [GlbRenderEngine].
 * Separates world-space batched draws from immediate, first-person, and offscreen passes.
 */
enum class RenderQueue {
    /** Collected during entity traversal and flushed together as instanced draws at AFTER_ENTITIES. */
    WORLD_BATCHED,

    /** World-space immediate draw channel. */
    WORLD_IMMEDIATE,

    /** First-person hand/arm pass. */
    FIRST_PERSON,

    /** GUI preview and standalone offscreen rendering. */
    OFFSCREEN,
}

/**
 * Immutable submission parameters for drawing a single posed [ModelInstance].
 * Callers must finish updating the instance's pose (`updateRenderData`) before enqueuing or drawing.
 */
data class ModelRenderRequest(
    val instance: ModelInstance,
    val modelMatrix: Matrix4fc,
    val light: Int,
    val overlay: Int = GlbOverlay.NO_OVERLAY,
    val tint: RgbaColor = WHITE_TINT,
    val materialMode: Int = MaterialMode.DEFAULT,
    val depthTest: Boolean = true,
) {
    companion object {
        val WHITE_TINT = RgbaColor(1f, 1f, 1f, 1f)
    }
}

/** Snapshot of a render surface's backing GL attachment ids and dimensions. */
data class SurfaceSignature(
    val colorTextureId: Int,
    val depthTextureId: Int,
    val width: Int,
    val height: Int,
)
