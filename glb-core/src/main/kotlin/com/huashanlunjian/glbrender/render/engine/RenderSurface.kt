package com.huashanlunjian.glbrender.render.engine

import top.fifthlight.blazerod.gl.FilterMode
import top.fifthlight.blazerod.gl.FramebufferStatus
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlFramebufferOps
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlbSamplers
import top.fifthlight.blazerod.gl.GpuTexture
import top.fifthlight.blazerod.gl.GpuTextureView
import top.fifthlight.blazerod.gl.TextureFormat
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.render.api.render.GlbRenderTarget
import top.fifthlight.blazerod.render.api.render.GpuBackendControl
import java.nio.ByteBuffer

/**
 * Abstraction over a renderable GL color (+ optional depth) surface.
 * Hides raw GL texture adoption, FBO cache lookup, and pixel readbacks from upper layers.
 */
interface RenderSurface : AutoCloseable {
    val width: Int
    val height: Int

    /** Current attachment signature; used by [GlbRenderEngine] to detect target reallocation / resize. */
    fun signature(): SurfaceSignature

    /** Active render target views consumed by BlazeRod renderers. */
    fun target(): GlbRenderTarget

    /** Inspects the underlying FBO id and GL completeness code for diagnostics. */
    fun inspectStatus(): FramebufferStatus {
        val current = target()
        return GpuBackendControl.inspectFramebuffer(current.color, current.depth)
    }

    /** Reads RGBA8 color pixels into [dest] (capacity >= width * height * 4) and rewinds [dest]. */
    fun readColorRgba(dest: ByteBuffer) {
        val current = target()
        GpuBackendControl.readColorRgba(current.color, current.depth, dest)
    }

    /** Reads float32 depth values into [dest] (capacity >= width * height * 4) and rewinds [dest]. */
    fun readDepthFloat(dest: ByteBuffer) {
        val current = target()
        val depth = requireNotNull(current.depth) { "RenderSurface has no depth attachment" }
        GpuBackendControl.readDepthFloat(current.color, depth, dest)
    }
}

/**
 * Wraps externally owned GL textures (such as Minecraft's `mainRenderTarget`) without taking ownership
 * of their lifetime. Call [adopt] before drawing so changes in attachment id or backing dimensions
 * (e.g. window resize / fullscreen toggle) are reflected accurately.
 */
class AdoptedRenderSurface(
    private val colorFormat: TextureFormat = TextureFormat.RGBA8,
    private val depthFormat: TextureFormat = TextureFormat.DEPTH24,
) : RenderSurface {
    private var currentTarget: GlbRenderTarget? = null
    private var currentSignature: SurfaceSignature? = null

    override val width: Int
        get() = currentSignature?.width ?: 0

    override val height: Int
        get() = currentSignature?.height ?: 0

    /**
     * Adopts the live GL texture ids and queries their current dimensions.
     * Returns true if the attachment id or dimensions changed since the previous [adopt] call.
     */
    fun adopt(colorTextureId: Int, depthTextureId: Int?): Boolean {
        val device = Gl.device
        val color = GpuTexture.adopt(colorTextureId, colorFormat)
        val depth = depthTextureId?.takeIf { it > 0 }?.let { GpuTexture.adopt(it, depthFormat) }
        val colorView = device.createTextureView(color)
        val depthView = depth?.let { device.createTextureView(it) }
        val nextSignature = SurfaceSignature(
            colorTextureId = color.id,
            depthTextureId = depth?.id ?: 0,
            width = color.width,
            height = color.height,
        )
        val changed = currentSignature != null && currentSignature != nextSignature
        currentTarget = GlbRenderTarget(colorView, depthView)
        currentSignature = nextSignature
        return changed
    }

    override fun signature(): SurfaceSignature =
        requireNotNull(currentSignature) { "AdoptedRenderSurface.adopt() must be called before use" }

    override fun target(): GlbRenderTarget =
        requireNotNull(currentTarget) { "AdoptedRenderSurface.adopt() must be called before use" }

    override fun close() {
        // Externally owned textures are never deleted here.
        currentTarget = null
        currentSignature = null
    }
}

/**
 * Self-owned offscreen color + optional depth surface backed by GL textures.
 * Used by GUI 3D previews, the standalone animation editor, and offscreen verification tools.
 */
class OffscreenRenderSurface(
    initialWidth: Int,
    initialHeight: Int,
    private val label: String = "glb offscreen",
    private val withDepth: Boolean = true,
    private val linearFilter: Boolean = true,
) : RenderSurface {
    private var color: GpuTexture? = null
    private var depth: GpuTexture? = null
    private var colorView: GpuTextureView? = null
    private var depthView: GpuTextureView? = null
    private var currentWidth: Int = initialWidth
    private var currentHeight: Int = initialHeight
    private var closed: Boolean = false

    override val width: Int get() = currentWidth
    override val height: Int get() = currentHeight

    /** Live GL color texture name for GUI blitting or external sampling. Lazily allocates on first call. */
    val colorTextureId: Int
        get() {
            ensureAllocated()
            return color!!.id
        }

    override fun signature(): SurfaceSignature {
        ensureAllocated()
        return SurfaceSignature(
            colorTextureId = color!!.id,
            depthTextureId = depth?.id ?: 0,
            width = currentWidth,
            height = currentHeight,
        )
    }

    override fun target(): GlbRenderTarget {
        ensureAllocated()
        return GlbRenderTarget(colorView!!, depthView)
    }

    /** Resizes backing textures when dimensions change, dropping stale cached FBOs safely. */
    fun resize(newWidth: Int, newHeight: Int) {
        check(!closed) { "OffscreenRenderSurface is closed" }
        require(newWidth > 0 && newHeight > 0) { "Invalid surface size: ${newWidth}x$newHeight" }
        if (color != null && currentWidth == newWidth && currentHeight == newHeight) return
        releaseTextures()
        currentWidth = newWidth
        currentHeight = newHeight
        ensureAllocated()
    }

    /** Clears this surface while preserving ambient GL state (framebuffer, viewport, scissor, clear color). */
    fun clear(
        color: RgbaColor,
        clearDepth: Double = 1.0,
        clearColorSetter: ((Float, Float, Float, Float) -> Unit)? = null,
    ) {
        ensureAllocated()
        GlFramebufferOps.withOffscreenPass(
            color = colorView!!,
            depth = depthView,
            width = currentWidth,
            height = currentHeight,
            clearColor = floatArrayOf(color.r, color.g, color.b, color.a),
            clearDepth = clearDepth,
            clearColorSetter = clearColorSetter,
        ) {}
    }

    /**
     * Binds and optionally clears this surface, scopes [frameContext]/[samplers], runs [block], and
     * restores all ambient GL state and global frame context/samplers.
     */
    fun renderWithScope(
        frameContext: GlbFrameContext? = null,
        samplers: GlbSamplers? = null,
        clearColor: RgbaColor? = TRANSPARENT,
        clearDepth: Double = 1.0,
        clearColorSetter: ((Float, Float, Float, Float) -> Unit)? = null,
        block: (GlbRenderTarget) -> Unit,
    ) {
        ensureAllocated()
        val renderTarget = GlbRenderTarget(colorView!!, depthView)
        val clearArray = clearColor?.let { floatArrayOf(it.r, it.g, it.b, it.a) }
        GlFramebufferOps.withOffscreenPass(
            color = colorView!!,
            depth = depthView,
            width = currentWidth,
            height = currentHeight,
            clearColor = clearArray,
            clearDepth = clearDepth,
            clearColorSetter = clearColorSetter,
        ) {
            RenderFrameScope.withContext(frameContext, samplers) {
                block(renderTarget)
            }
        }
    }

    private fun ensureAllocated() {
        check(!closed) { "OffscreenRenderSurface is closed" }
        if (color != null) return
        val device = Gl.device
        val newColor = device.createTexture(
            labelGetter = { "$label color" },
            usage = GpuTexture.USAGE_RENDER_TARGET,
            format = TextureFormat.RGBA8,
            width = currentWidth,
            height = currentHeight,
            depth = 1,
            levels = 1,
        )
        if (linearFilter) {
            newColor.setTextureFilter(FilterMode.LINEAR, FilterMode.LINEAR, false)
        }
        val newDepth = if (withDepth) {
            device.createTexture(
                labelGetter = { "$label depth" },
                usage = GpuTexture.USAGE_RENDER_TARGET,
                format = TextureFormat.DEPTH24,
                width = currentWidth,
                height = currentHeight,
                depth = 1,
                levels = 1,
            )
        } else {
            null
        }
        color = newColor
        depth = newDepth
        colorView = device.createTextureView(newColor)
        depthView = newDepth?.let { device.createTextureView(it) }
    }

    private fun releaseTextures() {
        if (color != null || depth != null) {
            GpuBackendControl.invalidateFramebuffers()
        }
        color?.close()
        depth?.close()
        color = null
        depth = null
        colorView = null
        depthView = null
    }

    override fun close() {
        if (closed) return
        closed = true
        releaseTextures()
    }

    companion object {
        val TRANSPARENT = RgbaColor(0f, 0f, 0f, 0f)
    }
}
