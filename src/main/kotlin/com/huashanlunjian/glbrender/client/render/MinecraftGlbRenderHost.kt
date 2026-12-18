package com.huashanlunjian.glbrender.client.render

import com.huashanlunjian.glbrender.render.MinecraftSamplers
import com.huashanlunjian.glbrender.render.RenderSystemFrameContext
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetLoader
import com.huashanlunjian.glbrender.render.asset.ModelAssetLoader
import com.huashanlunjian.glbrender.render.engine.AdoptedRenderSurface
import com.huashanlunjian.glbrender.render.engine.DefaultGlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.GlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.CoroutineDispatcher
import net.minecraft.client.Minecraft
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.common.NeoForge
import org.joml.Matrix4f
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.render.common.BlazeRod
import java.util.function.Consumer
import kotlin.coroutines.CoroutineContext

/**
 * Single authoritative Minecraft client host for the R1 [GlbRenderEngine].
 *
 * Responsibilities:
 * - Wires the Minecraft GL bridge (`BlazeRod.mainDispatcher`, `Gl.frameContext`, `Gl.samplers`) once.
 * - Owns the single shared [GlbRenderEngine] and [AdoptedRenderSurface] for the main game target.
 * - Drives the strict per-frame sequence on NeoForge's event bus:
 *   - `AFTER_SKY`: adopt main render target -> `engine.beginFrame(mainSurface)` (uniform reset, ring-buffer
 *     rotation, target resize/reallocation FBO invalidation) -> frame-start maintenance hooks.
 *   - `AFTER_ENTITIES`: invoke after-entities submission hooks (e.g. player replacement) -> flush
 *     [RenderQueue.WORLD_BATCHED] with the level model-view matrix.
 *   - `LoggingOut`: `engine.resetSession()` + session-reset hooks.
 */
object MinecraftGlbRenderHost {
    val engine: GlbRenderEngine = DefaultGlbRenderEngine()

    /** Single shared R2 asset loader for all client consumers (NPCs, player, previews). */
    val assetLoader: ModelAssetLoader = DefaultModelAssetLoader()

    /** Dispatcher executing coroutines on Minecraft's client render thread. */
    val renderDispatcher: CoroutineDispatcher = RenderThreadDispatcher

    private val mainSurface = AdoptedRenderSurface()
    private val frameStartHooks = mutableListOf<() -> Unit>()
    private val afterEntitiesHooks = mutableListOf<(RenderLevelStageEvent) -> Unit>()
    private val sessionResetHooks = mutableListOf<() -> Unit>()

    private var initialized = false

    fun init(modEventBus: IEventBus) {
        if (initialized) return
        initialized = true
        BlazeRod.mainDispatcher = RenderThreadDispatcher
        Gl.frameContext = RenderSystemFrameContext
        Gl.samplers = MinecraftSamplers

        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            RenderLevelStageEvent::class.java,
            Consumer { event -> onRenderLevelStage(event) },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ClientTickEvent.Post::class.java,
            Consumer { engine.endFrame() },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ClientPlayerNetworkEvent.LoggingOut::class.java,
            Consumer { resetSession() },
        )
    }

    fun registerFrameStartHook(hook: () -> Unit) {
        frameStartHooks += hook
    }

    fun registerAfterEntitiesHook(hook: (RenderLevelStageEvent) -> Unit) {
        afterEntitiesHooks += hook
    }

    fun registerSessionResetHook(hook: () -> Unit) {
        sessionResetHooks += hook
    }

    /** Adopts Minecraft's current `mainRenderTarget` into the shared [AdoptedRenderSurface]. */
    fun adoptMainSurface(): AdoptedRenderSurface {
        val target = Minecraft.getInstance().mainRenderTarget
        mainSurface.adopt(target.colorTextureId, target.depthTextureId)
        return mainSurface
    }

    /** Runs [block] with Minecraft's model-view stack temporarily set to [modelView]. */
    inline fun withModelView(modelView: Matrix4f, block: () -> Unit) {
        val stack = RenderSystem.getModelViewStack()
        stack.pushMatrix()
        stack.set(modelView)
        RenderSystem.applyModelViewMatrix()
        try {
            block()
        } finally {
            stack.popMatrix()
            RenderSystem.applyModelViewMatrix()
        }
    }

    private fun onRenderLevelStage(event: RenderLevelStageEvent) {
        when (event.stage) {
            RenderLevelStageEvent.Stage.AFTER_SKY -> {
                val surface = adoptMainSurface()
                engine.beginFrame(surface)
                for (hook in frameStartHooks) {
                    hook()
                }
            }

            RenderLevelStageEvent.Stage.AFTER_ENTITIES -> {
                val surface = adoptMainSurface()
                engine.ensureFrameStarted(surface)
                for (hook in afterEntitiesHooks) {
                    hook(event)
                }
                if (engine.pendingCount(RenderQueue.WORLD_BATCHED) > 0) {
                    withModelView(event.modelViewMatrix) {
                        engine.flush(RenderQueue.WORLD_BATCHED, surface)
                    }
                }
            }

            else -> Unit
        }
    }

    private fun resetSession() {
        engine.resetSession()
        for (hook in sessionResetHooks) {
            hook()
        }
    }

    private object RenderThreadDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            Minecraft.getInstance().execute(block)
        }
    }
}
