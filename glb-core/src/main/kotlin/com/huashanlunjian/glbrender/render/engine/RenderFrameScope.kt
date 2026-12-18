package com.huashanlunjian.glbrender.render.engine

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlbSamplers

/**
 * Scoped override helper for [Gl.frameContext] and [Gl.samplers].
 * Guarantees restoration even when a draw throws, replacing ad-hoc global mutation across consumers.
 */
object RenderFrameScope {
    inline fun <T> withContext(
        frameContext: GlbFrameContext? = null,
        samplers: GlbSamplers? = null,
        block: () -> T,
    ): T {
        val prevContext = Gl.frameContext
        val prevSamplers = Gl.samplers
        if (frameContext != null) Gl.frameContext = frameContext
        if (samplers != null) Gl.samplers = samplers
        return try {
            block()
        } finally {
            Gl.frameContext = prevContext
            Gl.samplers = prevSamplers
        }
    }
}

/**
 * Reusable explicit [GlbFrameContext] backed by caller-supplied projection/view matrices and optional fog.
 * Used by GUI previews, the standalone animation editor, and offscreen renders.
 */
class SimpleFrameContext(
    val projection: Matrix4f = Matrix4f(),
    val view: Matrix4f = Matrix4f(),
    fogR: Float = 0f,
    fogG: Float = 0f,
    fogB: Float = 0f,
    var fogShapeValue: Float = 0f,
    var fogStartValue: Float = Float.MAX_VALUE,
    var fogEndValue: Float = Float.MAX_VALUE,
) : GlbFrameContext {
    private val fog = Vector3f(fogR, fogG, fogB)

    fun setCamera(projection: Matrix4fc, view: Matrix4fc): SimpleFrameContext {
        this.projection.set(projection)
        this.view.set(view)
        return this
    }

    fun setFog(r: Float, g: Float, b: Float, start: Float, end: Float, shape: Float = 0f): SimpleFrameContext {
        fog.set(r, g, b)
        fogStartValue = start
        fogEndValue = end
        fogShapeValue = shape
        return this
    }

    override fun projectionMatrix(): Matrix4fc = projection
    override fun modelViewMatrix(): Matrix4fc = view

    override fun fogColor(dest: Vector3f) {
        dest.set(fog)
    }

    override fun fogShape(): Float = fogShapeValue
    override fun fogStart(): Float = fogStartValue
    override fun fogEnd(): Float = fogEndValue
}
