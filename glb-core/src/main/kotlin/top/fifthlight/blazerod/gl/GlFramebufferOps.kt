package top.fifthlight.blazerod.gl

import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.GL30
import java.nio.ByteBuffer

/** Snapshot of a framebuffer's GL object id and completeness code for diagnostics. */
data class FramebufferStatus(
    val framebufferId: Int,
    val statusCode: Int,
) {
    val isComplete: Boolean
        get() = statusCode == GL30.GL_FRAMEBUFFER_COMPLETE
}

/**
 * Controlled public gateway over the internal [GlFramebuffers] cache.
 * Keeps raw FBO cache management, state-preserving offscreen passes, and pixel readbacks inside
 * the GL layer so higher layers never touch [GlFramebuffers] directly.
 */
object GlFramebufferOps {
    val cacheSize: Int
        get() = GlFramebuffers.cacheSize

    fun invalidateAll() {
        GlFramebuffers.invalidateAll()
    }

    fun inspectStatus(color: GpuTextureView, depth: GpuTextureView?): FramebufferStatus {
        val previousBinding = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING)
        val fbo = GlFramebuffers.framebufferFor(color, depth)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo)
        val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, previousBinding)
        return FramebufferStatus(fbo, status)
    }

    /**
     * Binds the FBO for ([color], [depth]), clears it when [clearColor] is non-null, runs [block],
     * and restores the ambient GL framebuffer, viewport, scissor, depth write mask, and clear color.
     *
     * [clearColorSetter] lets hosts with a GL state cache (e.g. Minecraft's `RenderSystem.clearColor`)
     * stay synchronized with raw GL clear-color changes.
     */
    fun withOffscreenPass(
        color: GpuTextureView,
        depth: GpuTextureView?,
        width: Int,
        height: Int,
        clearColor: FloatArray?,
        clearDepth: Double = 1.0,
        clearColorSetter: ((Float, Float, Float, Float) -> Unit)? = null,
        block: () -> Unit,
    ) {
        val savedFramebuffer = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING)
        val savedViewport = IntArray(4).also { GL11.glGetIntegerv(GL11.GL_VIEWPORT, it) }
        val scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)
        val depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
        val savedClear = FloatArray(4).also { GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, it) }
        val applyClearColor = clearColorSetter ?: { r, g, b, a -> GL11.glClearColor(r, g, b, a) }

        if (scissorEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, GlFramebuffers.framebufferFor(color, depth))
        GL11.glViewport(0, 0, width, height)
        if (clearColor != null) {
            GL11.glDepthMask(true)
            applyClearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3])
            var mask = GL11.GL_COLOR_BUFFER_BIT
            if (depth != null) {
                GL11.glClearDepth(clearDepth)
                mask = mask or GL11.GL_DEPTH_BUFFER_BIT
            }
            GL11.glClear(mask)
        }
        try {
            block()
        } finally {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, savedFramebuffer)
            GL11.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3])
            GL11.glDepthMask(depthWrite)
            if (clearColor != null) {
                applyClearColor(savedClear[0], savedClear[1], savedClear[2], savedClear[3])
            }
            if (scissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST)
        }
    }

    /** Reads RGBA8 pixels from ([color], [depth]) into [dest] and rewinds [dest]. */
    fun readColorRgba(color: GpuTextureView, depth: GpuTextureView?, dest: ByteBuffer) {
        val width = color.texture.width
        val height = color.texture.height
        val required = width * height * 4
        require(dest.capacity() >= required) { "RGBA buffer too small: ${dest.capacity()} < $required" }
        val fbo = GlFramebuffers.framebufferFor(color, depth)
        val savedRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
        dest.clear()
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo)
        try {
            withCleanPackState {
                GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, dest)
            }
            Gl.checkError("readColorRgba ${width}x$height")
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, savedRead)
        }
        dest.rewind()
    }

    /** Reads float32 depth values from ([color], [depth]) into [dest] and rewinds [dest]. */
    fun readDepthFloat(color: GpuTextureView, depth: GpuTextureView, dest: ByteBuffer) {
        val width = color.texture.width
        val height = color.texture.height
        val required = width * height * 4
        require(dest.capacity() >= required) { "Depth buffer too small: ${dest.capacity()} < $required" }
        val fbo = GlFramebuffers.framebufferFor(color, depth)
        val savedRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
        dest.clear()
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo)
        try {
            withCleanPackState {
                GL11.glReadPixels(0, 0, width, height, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, dest)
            }
            Gl.checkError("readDepthFloat ${width}x$height")
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, savedRead)
        }
        dest.rewind()
    }

    private inline fun withCleanPackState(block: () -> Unit) {
        val oldPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING)
        val oldAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT)
        val oldRowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH)
        val oldSkipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS)
        val oldSkipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS)
        val oldSwapBytes = GL11.glGetInteger(GL11.GL_PACK_SWAP_BYTES)
        try {
            if (oldPackBuffer != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0)
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4)
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0)
            if (oldSwapBytes != 0) GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, 0)
            block()
        } finally {
            if (oldSwapBytes != 0) GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, oldSwapBytes)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, oldSkipRows)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, oldSkipPixels)
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, oldRowLength)
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, oldAlignment)
            if (oldPackBuffer != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, oldPackBuffer)
        }
    }
}
