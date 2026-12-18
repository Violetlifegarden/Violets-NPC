package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.client.npc.GlbModelRegistry
import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.npc.GlbModels
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.data.NpcAppearanceData
import com.huashanlunjian.glbrender.npc.data.NpcClipData
import com.huashanlunjian.glbrender.render.asset.AssetLoadState
import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.entity.EntityAppearance
import com.huashanlunjian.glbrender.render.entity.EntityPlacement
import com.huashanlunjian.glbrender.render.entity.EntityRenderAdapter
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.LoopMode
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.Mth
import top.fifthlight.blazerod.model.rgbaFromArgb
import top.fifthlight.blazerod.render.api.resource.MaterialMode

/** LightTexture.FULL_BRIGHT, redefined so we don't pull the client class in for the glow light arg. */
private const val FULL_BRIGHT = 15728880

/**
 * [GlbNpc] -> [EntityRenderAdapter]: the whole NPC-specific half of drawing, expressed as config reads.
 *
 * Holds no matrices and no GL state; every geometric decision lives in `:glb-core`'s `EntityRenderer`.
 */
object NpcRenderAdapter : LivingEntityRenderAdapter<GlbNpc>() {
    private val pipeline: PosePipeline = PosePipelines.humanoid(
        table = GlbModelRegistry.animationTable,
        enableProceduralFallback = false,
    )

    override fun modelIdOf(entity: GlbNpc): String? = GlbModels.renderId(entity.modelId) {
        GlbModelRegistry.assetManager.stateOf(it) == AssetLoadState.FAILED
    }

    override fun placementOf(entity: GlbNpc, modelId: String): EntityPlacement {
        val descriptor = GlbModels.descriptor(modelId) ?: return EntityPlacement()
        val appearance = entity.data.appearance
        return EntityPlacement(
            scale = appearance.effectiveScale(descriptor),
            yawOffsetDeg = appearance.effectiveYawOffset(descriptor),
            groundOffsetY = appearance.effectiveGroundOffsetY(descriptor),
        )
    }

    override fun pipelineOf(entity: GlbNpc): PosePipeline = pipeline

    override fun appearanceOf(entity: GlbNpc, packedLight: Int): EntityAppearance {
        val appearance = entity.data.appearance
        return EntityAppearance(
            tint = rgbaFromArgb(appearance.tint),
            materialMode = when (appearance.materialMode) {
                NpcAppearanceData.MATERIAL_VANILLA -> MaterialMode.VANILLA
                NpcAppearanceData.MATERIAL_UNLIT -> MaterialMode.UNLIT
                else -> MaterialMode.DEFAULT
            },
            light = if (appearance.glowing) FULL_BRIGHT else packedLight,
            overlay = OverlayTexture.pack(0.0f, entity.hurtTime > 0 || entity.deathTime > 0),
            depthTest = !GlbRenderTuning.ignoreDepth,
        )
    }

    /**
     * A rig without a head bone has no authored head/body separation, so the head yaw is the only
     * orientation the player perceives; with a head bone the body yaw keeps the head look additive.
     */
    override fun facingYawDegreesOf(
        entity: GlbNpc,
        partialTick: Float,
        asset: ModelAsset?,
        pose: PoseEvalResult?,
    ): Float = if (asset != null && !asset.skeleton.hasHeadBone) {
        Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot)
    } else {
        Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot)
    }

    override fun forcedClipOf(entity: GlbNpc): ClipOverrideIntent? {
        val action = entity.actionId.takeIf { it.isNotEmpty() }
        val clip = entity.data.clip
        return when {
            action != null -> ClipOverrideIntent(
                name = action,
                loop = LoopMode.PLAY_ONCE,
                epoch = entity.actionEpoch,
            )

            clip.clip.isNotEmpty() -> ClipOverrideIntent(
                name = clip.clip,
                loop = if (clip.clipMode == NpcClipData.CLIP_ONCE) LoopMode.PLAY_ONCE else LoopMode.LOOP,
                speed = clip.clipSpeed,
                phase = clip.clipPhase,
                epoch = clip.clipEpoch,
            )

            else -> null
        }
    }

    override fun clockPausedOf(entity: GlbNpc): Boolean = entity.animPaused

    override fun clockSpeedOf(entity: GlbNpc): Float = entity.animSpeed
}
