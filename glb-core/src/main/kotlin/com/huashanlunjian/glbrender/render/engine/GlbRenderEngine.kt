package com.huashanlunjian.glbrender.render.engine

import org.lwjgl.opengl.GL11
import org.slf4j.LoggerFactory
import top.fifthlight.blazerod.gl.GlbFrameContext
import top.fifthlight.blazerod.gl.GlbSamplers
import top.fifthlight.blazerod.render.api.render.GpuBackendControl
import top.fifthlight.blazerod.render.api.render.Renderer
import top.fifthlight.blazerod.render.api.render.RendererTypeHolder
import top.fifthlight.blazerod.render.api.render.ScheduledRenderer
import top.fifthlight.blazerod.render.api.render.drawScene
import top.fifthlight.blazerod.render.api.resource.RenderTask
import java.util.EnumMap

/**
 * Unified rendering host coordinating frame lifecycle, batched queues, immediate draws, and
 * framebuffer invalidation for all GLB consumers (world entities, player, first-person arm, GUI
 * previews, and offline tools).
 */
interface GlbRenderEngine : AutoCloseable {
    /** Monotonic count of frames started via [beginFrame]. */
    val frameCount: Long

    /**
     * Begins a rendered frame: resets uniform arenas, rotates the renderer's ring-buffer pool,
     * drops any stale un-flushed tasks from an interrupted prior frame, and invalidates cached
     * FBOs if [primarySurface]'s attachment signature changed (e.g. window resize).
     */
    fun beginFrame(primarySurface: RenderSurface? = null)

    /**
     * Ensures [beginFrame] has been called at least once in the current cycle. Useful for GUI
     * screens rendered when no world frame hook (such as AFTER_SKY) is active.
     */
    fun ensureFrameStarted(primarySurface: RenderSurface? = null)

    /** Marks the active frame cycle finished so a subsequent [ensureFrameStarted] starts a new frame. */
    fun endFrame()

    /**
     * Snapshots [request]'s current instance transforms into a [RenderTask] and queues it on [queue].
     * No GL draw commands run until [flush] is called for [queue].
     */
    fun enqueue(queue: RenderQueue, request: ModelRenderRequest)

    /**
     * Executes and releases every task queued on [queue] into [surface], batching same-scene and
     * same-material tasks into instanced draws when the backing renderer supports scheduling.
     */
    fun flush(
        queue: RenderQueue,
        surface: RenderSurface,
        frameContext: GlbFrameContext? = null,
        samplers: GlbSamplers? = null,
    )

    /** Immediately draws [request] into [surface], managing task lifetime and frame context scope. */
    fun drawImmediate(
        request: ModelRenderRequest,
        surface: RenderSurface,
        frameContext: GlbFrameContext? = null,
        samplers: GlbSamplers? = null,
    )

    /** Number of tasks currently queued in [queue]. */
    fun pendingCount(queue: RenderQueue): Int

    /** Drops and releases all queued tasks and clears tracked primary surface state (e.g. world unload). */
    fun resetSession()
}

/**
 * Default [GlbRenderEngine] backed by a single lazily created [Renderer] (typically
 * `VertexShaderTransformRenderer`, which implements [ScheduledRenderer]).
 *
 * Not thread-safe: all methods must run on the thread owning the active OpenGL context.
 */
class DefaultGlbRenderEngine(
    private val rendererFactory: () -> Renderer<*, *> = { RendererTypeHolder.vertexShaderTransform.create() },
    private val backendControl: GpuBackendControl = GpuBackendControl,
    private val glDepthControl: (Boolean) -> Unit = { enabled ->
        if (enabled) GL11.glEnable(GL11.GL_DEPTH_TEST) else GL11.glDisable(GL11.GL_DEPTH_TEST)
    },
) : GlbRenderEngine {
    private class QueuedTask(
        val task: RenderTask,
        val depthTest: Boolean,
        val scene: top.fifthlight.blazerod.render.api.resource.RenderScene,
    )

    private val queues = EnumMap<RenderQueue, ArrayList<QueuedTask>>(RenderQueue::class.java).apply {
        for (queue in RenderQueue.entries) {
            put(queue, ArrayList())
        }
    }

    private var renderer: Renderer<*, *>? = null
    private var lastPrimarySignature: SurfaceSignature? = null
    private var frameActive = false
    private var closed = false

    override var frameCount: Long = 0L
        private set

    override fun beginFrame(primarySurface: RenderSurface?) {
        checkNotClosed()
        // Any task left over from an aborted frame holds CowBuffer/ModelInstance refs; release them now.
        clearAllQueuedTasks()
        backendControl.beginFrame()
        renderer?.rotate()
        primarySurface?.let(::trackPrimarySurface)
        frameActive = true
        frameCount++
    }

    override fun ensureFrameStarted(primarySurface: RenderSurface?) {
        if (!frameActive) {
            beginFrame(primarySurface)
        } else if (primarySurface != null) {
            trackPrimarySurface(primarySurface)
        }
    }

    override fun endFrame() {
        frameActive = false
    }

    override fun enqueue(queue: RenderQueue, request: ModelRenderRequest) {
        checkNotClosed()
        val task = request.instance.createRenderTask(
            modelMatrix = request.modelMatrix,
            light = request.light,
            overlay = request.overlay,
            tint = request.tint,
            materialMode = request.materialMode,
        )
        queues.getValue(queue).add(QueuedTask(task, request.depthTest, request.instance.scene))
    }

    override fun flush(
        queue: RenderQueue,
        surface: RenderSurface,
        frameContext: GlbFrameContext?,
        samplers: GlbSamplers?,
    ) {
        checkNotClosed()
        val list = queues.getValue(queue)
        if (list.isEmpty()) return
        val batch = list.toList()
        list.clear()

        val activeRenderer = requireRenderer()
        val target = surface.target()
        val scheduled = activeRenderer as? ScheduledRenderer<*, *>

        var index = 0
        try {
            RenderFrameScope.withContext(frameContext, samplers) {
                if (scheduled != null) {
                    // Fast path: all tasks share the same depthTest flag (normally all true).
                    val allSameDepth = batch.all { it.depthTest == batch[0].depthTest }
                    if (allSameDepth) {
                        for (entry in batch) {
                            scheduled.schedule(entry.task)
                            index++
                        }
                        withDepthTest(batch[0].depthTest) {
                            scheduled.executeTasks(target.color, target.depth)
                        }
                    } else {
                        // Partition cleanly so depthTest=false tasks never mix with depthTest=true tasks.
                        val depthOn = batch.filter { it.depthTest }
                        val depthOff = batch.filter { !it.depthTest }
                        // Mark all as owned by this block's explicit release logic below.
                        index = batch.size
                        try {
                            flushSubset(scheduled, depthOn, target.color, target.depth, true)
                            flushSubset(scheduled, depthOff, target.color, target.depth, false)
                        } catch (error: Throwable) {
                            scheduled.clearScheduled()
                            depthOn.forEach { it.task.release() }
                            depthOff.forEach { it.task.release() }
                            throw error
                        }
                    }
                } else {
                    for (entry in batch) {
                        index++
                        try {
                            withDepthTest(entry.depthTest) {
                                activeRenderer.render(target.color, target.depth, entry.task, entry.scene)
                            }
                        } finally {
                            entry.task.release()
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            scheduled?.clearScheduled()
            for (remaining in index until batch.size) {
                batch[remaining].task.release()
            }
            throw error
        }
    }

    override fun drawImmediate(
        request: ModelRenderRequest,
        surface: RenderSurface,
        frameContext: GlbFrameContext?,
        samplers: GlbSamplers?,
    ) {
        checkNotClosed()
        val activeRenderer = requireRenderer()
        val target = surface.target()
        RenderFrameScope.withContext(frameContext, samplers) {
            withDepthTest(request.depthTest) {
                activeRenderer.drawScene(
                    instance = request.instance,
                    target = target,
                    modelMatrix = request.modelMatrix,
                    light = request.light,
                    overlay = request.overlay,
                    tint = request.tint,
                    materialMode = request.materialMode,
                )
            }
        }
    }

    override fun pendingCount(queue: RenderQueue): Int = queues.getValue(queue).size

    override fun resetSession() {
        clearAllQueuedTasks()
        (renderer as? ScheduledRenderer<*, *>)?.clearScheduled()
        lastPrimarySignature = null
        frameActive = false
    }

    override fun close() {
        if (closed) return
        closed = true
        resetSession()
        renderer?.close()
        renderer = null
    }

    private fun flushSubset(
        scheduled: ScheduledRenderer<*, *>,
        entries: List<QueuedTask>,
        color: top.fifthlight.blazerod.gl.GpuTextureView,
        depth: top.fifthlight.blazerod.gl.GpuTextureView?,
        depthTest: Boolean,
    ) {
        if (entries.isEmpty()) return
        for (entry in entries) {
            scheduled.schedule(entry.task)
        }
        withDepthTest(depthTest) {
            scheduled.executeTasks(color, depth)
        }
    }

    private inline fun withDepthTest(enabled: Boolean, block: () -> Unit) {
        if (enabled) {
            block()
        } else {
            glDepthControl(false)
            try {
                block()
            } finally {
                glDepthControl(true)
            }
        }
    }

    private fun trackPrimarySurface(surface: RenderSurface) {
        val current = surface.signature()
        val previous = lastPrimarySignature
        if (previous != null && previous != current) {
            val dropped = backendControl.framebufferCacheSize()
            backendControl.invalidateFramebuffers()
            LOGGER.info(
                "glbrender: primary surface changed to {}x{} color={} depth={} (was {}x{} color={} depth={}); dropped {} cached framebuffer(s)",
                current.width, current.height, current.colorTextureId, current.depthTextureId,
                previous.width, previous.height, previous.colorTextureId, previous.depthTextureId,
                dropped,
            )
        }
        lastPrimarySignature = current
    }

    private fun clearAllQueuedTasks() {
        for (list in queues.values) {
            if (list.isEmpty()) continue
            for (entry in list) {
                entry.task.release()
            }
            list.clear()
        }
    }

    private fun requireRenderer(): Renderer<*, *> {
        renderer?.let { return it }
        return rendererFactory().also { renderer = it }
    }

    private fun checkNotClosed() {
        check(!closed) { "GlbRenderEngine is closed" }
    }

    private companion object {
        val LOGGER = LoggerFactory.getLogger(DefaultGlbRenderEngine::class.java)
    }
}
