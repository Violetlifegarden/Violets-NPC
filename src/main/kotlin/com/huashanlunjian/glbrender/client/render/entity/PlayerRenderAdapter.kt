package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.entity.EntityAppearance
import com.huashanlunjian.glbrender.render.entity.EntityPlacement
import com.huashanlunjian.glbrender.render.pose.PoseDiagnostics
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player

/**
 * [Player] -> [EntityRenderAdapter] for the player-model replacement probe.
 *
 * The model itself still comes from `-Dglbrender.model` rather than the NPC model table; unifying the
 * two is a deferred product decision, and this adapter is the only place that knows about it.
 */
class PlayerRenderAdapter(
    private val pipeline: PosePipeline,
    private val tuning: GlbRenderTuning = GlbRenderTuning,
) : LivingEntityRenderAdapter<Player>() {
    override fun modelIdOf(entity: Player): String? = MODEL_ID

    /**
     * The probe has no per-model scale/offset, but `-Dglbrender.yawOffset` (default 180) still rotates the
     * replacement so a model authored facing +Z lines up with the player's facing.
     */
    override fun placementOf(entity: Player, modelId: String): EntityPlacement =
        EntityPlacement(yawOffsetDeg = tuning.yawOffset)

    override fun pipelineOf(entity: Player): PosePipeline = pipeline

    override fun appearanceOf(entity: Player, packedLight: Int): EntityAppearance = EntityAppearance(
        light = packedLight,
        overlay = OverlayTexture.pack(0.0f, entity.hurtTime > 0 || entity.deathTime > 0),
        depthTest = !tuning.ignoreDepth,
    )

    /**
     * The player probe is the one consumer that keys the facing on whether the clip layer actually drove
     * the rig: a clip-driven headless rig follows the head, everything else follows the body.
     */
    override fun facingYawDegreesOf(
        entity: Player,
        partialTick: Float,
        asset: ModelAsset?,
        pose: PoseEvalResult?,
    ): Float = if (pose?.baseClipDriven == true && asset != null && !asset.skeleton.hasHeadBone) {
        Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot)
    } else {
        Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot)
    }

    override fun diagnosticsOf(entity: Player) = PoseDiagnostics.NOOP

    companion object {
        /** Registry id the player replacement registers its descriptor under. */
        const val MODEL_ID: String = "__player__"
    }
}
