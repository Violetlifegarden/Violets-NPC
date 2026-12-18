package top.fifthlight.blazerod.render.api.render

import top.fifthlight.blazerod.gl.FramebufferStatus
import top.fifthlight.blazerod.gl.GpuTextureView
import java.nio.ByteBuffer

/**
 * Low-level GPU frame & framebuffer lifecycle control exposed by the BlazeRod runtime,
 * so the render engine layer never touches internal `UniformBuffer` or `GlFramebuffers` directly.
 */
interface GpuBackendControl {
    /** Resets per-frame uniform arenas. Must run once at the start of every rendered frame. */
    fun beginFrame()

    /** Drops every cached framebuffer object (e.g. after main target resize / texture reallocation). */
    fun invalidateFramebuffers()

    /** Number of cached framebuffer objects currently held by the GL backend. */
    fun framebufferCacheSize(): Int

    /** Queries the cached FBO id and GL completeness status for ([color], [depth]). */
    fun inspectFramebuffer(color: GpuTextureView, depth: GpuTextureView?): FramebufferStatus

    /** Reads RGBA8 pixels from the framebuffer backing ([color], [depth]) into [dest]. */
    fun readColorRgba(color: GpuTextureView, depth: GpuTextureView?, dest: ByteBuffer)

    /** Reads float32 depth pixels from the framebuffer backing ([color], [depth]) into [dest]. */
    fun readDepthFloat(color: GpuTextureView, depth: GpuTextureView, dest: ByteBuffer)

    companion object : GpuBackendControl {
        var impl: GpuBackendControl? = null

        private fun requireImpl() = requireNotNull(impl) { "GpuBackendControl has no implementation" }

        override fun beginFrame() = requireImpl().beginFrame()
        override fun invalidateFramebuffers() = requireImpl().invalidateFramebuffers()
        override fun framebufferCacheSize(): Int = requireImpl().framebufferCacheSize()
        override fun inspectFramebuffer(color: GpuTextureView, depth: GpuTextureView?): FramebufferStatus =
            requireImpl().inspectFramebuffer(color, depth)

        override fun readColorRgba(color: GpuTextureView, depth: GpuTextureView?, dest: ByteBuffer) =
            requireImpl().readColorRgba(color, depth, dest)

        override fun readDepthFloat(color: GpuTextureView, depth: GpuTextureView, dest: ByteBuffer) =
            requireImpl().readDepthFloat(color, depth, dest)
    }
}
