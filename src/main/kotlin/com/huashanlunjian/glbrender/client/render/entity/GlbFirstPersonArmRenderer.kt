package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.client.render.MinecraftPoseAdapters
import com.huashanlunjian.glbrender.render.asset.ModelAssetManager
import com.huashanlunjian.glbrender.render.asset.ModelInstanceHandle
import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import com.huashanlunjian.glbrender.render.pose.ArmMaskPoseLayer
import com.huashanlunjian.glbrender.render.pose.FirstPersonArmConfig
import com.huashanlunjian.glbrender.render.pose.FirstPersonArmPlacement
import com.huashanlunjian.glbrender.render.pose.HandSide
import com.huashanlunjian.glbrender.render.pose.PoseDiagnostics
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import com.huashanlunjian.glbrender.render.pose.PoseRuntimeState
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.OverlayTexture
import net.neoforged.neoforge.client.event.RenderArmEvent
import org.joml.Matrix4f

/**
 * First-person arm pass: masks the character rig down to one arm and anchors it in the vanilla hand slot.
 *
 * Minecraft plumbing only — the arm mask ([ArmMaskPoseLayer]) and the view-space framing
 * ([FirstPersonArmPlacement]) both live in R3, and the draw goes through the shared R1 engine.
 */
class GlbFirstPersonArmRenderer(
    private val assetManager: ModelAssetManager,
    private val modelId: String,
    private val basePipeline: PosePipeline,
    private val tuning: GlbRenderTuning = GlbRenderTuning,
) {
    private val handle = ModelInstanceHandle(assetManager)
    private val poseRuntime = PoseRuntimeState()
    private val leftPipeline: PosePipeline = PosePipelines.firstPersonArm(basePipeline, HandSide.LEFT)
    private val rightPipeline: PosePipeline = PosePipelines.firstPersonArm(basePipeline, HandSide.RIGHT)
    private val config: FirstPersonArmConfig = MinecraftPoseAdapters.readFirstPersonArmConfig()
    private val placements = arrayOfNulls<Matrix4f>(2)

    private var warnedNoArm = false
    private var broken = false

    /** Whether this pass replaces the vanilla arm at all. */
    val enabled: Boolean
        get() = tuning.firstPersonMode != "off"

    /** True while the player model asset has not finished loading (the vanilla arm is left alone). */
    fun isReady(): Boolean = assetManager.get(modelId) != null

    /**
     * Cancels the vanilla arm and draws the GLB one. Returns true when a model was actually submitted,
     * so the caller can feed the dev capture harness.
     */
    fun onRenderArm(event: RenderArmEvent, partialTick: Float): Boolean {
        if (broken || !enabled) return false
        if (!isReady()) return false
        event.isCanceled = true
        if (tuning.firstPersonMode != "arm") return false
        return draw(event, partialTick)
    }

    private fun draw(event: RenderArmEvent, partialTick: Float): Boolean {
        val (asset, instance) = handle.acquire(modelId) { _, _ ->
            placements[0] = null
            placements[1] = null
            poseRuntime.reset()
        } ?: return false
        val hand = MinecraftPoseAdapters.handSideOf(event.arm)
        try {
            if (!ArmMaskPoseLayer.canMask(asset, hand)) {
                warnNoArm()
                return false
            }
            val gameTick = Minecraft.getInstance().level?.gameTime ?: event.player.tickCount.toLong()
            val poseContext = MinecraftPoseAdapters.buildPoseContext(
                entity = event.player,
                gameTick = gameTick,
                partialTick = partialTick,
                diagnostics = PoseDiagnostics.NOOP,
            )
            val pipeline = if (hand == HandSide.LEFT) leftPipeline else rightPipeline
            pipeline.evaluate(asset, instance, poseRuntime, poseContext)

            val slot = if (hand == HandSide.LEFT) 0 else 1
            val armTransform = placements[slot] ?: Matrix4f().also { computed ->
                if (!FirstPersonArmPlacement.compute(asset, instance, hand, config, computed)) {
                    warnNoArm()
                    return false
                }
                placements[slot] = computed
            }

            val surface = MinecraftGlbRenderHost.adoptMainSurface()
            MinecraftGlbRenderHost.engine.ensureFrameStarted(surface)
            val matrix = Matrix4f(RenderSystem.getModelViewMatrix()).invert().mul(armTransform)
            MinecraftGlbRenderHost.engine.drawImmediate(
                request = ModelRenderRequest(
                    instance = instance,
                    modelMatrix = matrix,
                    light = event.packedLight,
                    overlay = OverlayTexture.pack(
                        0.0f,
                        event.player.hurtTime > 0 || event.player.deathTime > 0,
                    ),
                    depthTest = !tuning.ignoreDepth,
                ),
                surface = surface,
            )
            return true
        } catch (error: RuntimeException) {
            LOGGER.error("glbrender: first-person arm draw failed", error)
            broken = true
            return false
        }
    }

    private fun warnNoArm() {
        if (warnedNoArm) return
        warnedNoArm = true
        LOGGER.warn("glbrender: model has no resolvable arm bones, first-person hand draws nothing")
    }

    private companion object {
        val LOGGER = LogUtils.getLogger()
    }
}
