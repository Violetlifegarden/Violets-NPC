package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.render.entity.NpcRenderAdapter
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.render.entity.EntityPlacement
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.AABB

/**
 * Vanilla integration for [GlbNpc]: draws the GLB through [GlbNpcModels] and adjusts the vanilla-side
 * extras (name tag lift, blob shadow, frustum test) to the scaled model.
 *
 * All geometry comes from the resolved R4 placement ([NpcRenderAdapter]); this class owns no model math.
 */
class GlbNpcRenderer(context: EntityRendererProvider.Context) : EntityRenderer<GlbNpc>(context) {

    override fun render(
        entity: GlbNpc,
        entityYaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int,
    ) {
        // entityYaw is intentionally ignored: vanilla always hands the renderer 0.0F and expects it to read rotation
        // off the entity itself (see NpcRenderAdapter.facingYawDegreesOf).
        // Vanilla hides the body of an invisible living entity (LivingEntityRenderer.isBodyVisible); without this the
        // GLB keeps rendering through invisibility effects.
        if (!entity.isInvisible) {
            GlbNpcModels.draw(entity, partialTick, packedLight, poseStack, bufferSource)
        }
        // EntityRenderer.render's whole body is leash forwarding + shouldShowName/renderNameTag, so skipping it (as a
        // pure GLB renderer naturally would) silently drops the name tag. Call it after the model so the name tag
        // composites on top; the poseStack is already positioned at the entity by EntityRenderDispatcher.
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight)
    }

    /**
     * EntityRenderer leaves [getShadowRadius] at 0, and a GLB NPC has no vanilla model constructor to set it, so it
     * would cast no blob shadow at all. Vanilla draws that shadow from this radius; scale it with the NPC's visible
     * size so an enlarged model gets a proportionally larger shadow.
     */
    override fun getShadowRadius(entity: GlbNpc): Float = DEFAULT_SHADOW_RADIUS * placementOf(entity).scale

    /**
     * Vanilla places the name tag from the entity's bounding box (EntityAttachment.NAME_TAG), which knows nothing
     * about the GLB's render scale, so a scaled model's tag ends up inside its chest. Lift it by the extra height the
     * model gained; the pose stack is already translated to the entity, and the offset is along world Y.
     */
    override fun renderNameTag(
        entity: GlbNpc,
        displayName: Component,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int,
        partialTick: Float,
    ) {
        val extraHeight = modelTopHeight(entity, partialTick) - entity.bbHeight
        if (extraHeight == 0f) {
            super.renderNameTag(entity, displayName, poseStack, bufferSource, packedLight, partialTick)
            return
        }
        poseStack.pushPose()
        poseStack.translate(0.0, extraHeight.toDouble(), 0.0)
        super.renderNameTag(entity, displayName, poseStack, bufferSource, packedLight, partialTick)
        poseStack.popPose()
    }

    /**
     * A scene can stage an actor out with `config.visible = false`. Returning false here (rather than only skipping
     * the model in [render]) also suppresses the dispatcher's blob shadow and the name tag/marks, and does it without
     * touching AI, targeting or interaction the way vanilla invisibility would.
     *
     * The base implementation frustum-tests the entity's vanilla bounding box, but the GLB is drawn scaled about its
     * feet (plus the per-model ground offset), so an enlarged model gets culled while still on screen. Test a box
     * grown the same way, keeping the base method's distance check and `noCulling` escape hatch.
     */
    override fun shouldRender(entity: GlbNpc, frustum: Frustum, camX: Double, camY: Double, camZ: Double): Boolean {
        if (!entity.data.appearance.visible) return false
        if (!entity.shouldRender(camX, camY, camZ)) return false
        if (entity.noCulling) return true
        if (NpcRenderAdapter.modelIdOf(entity) == null) {
            return frustum.isVisible(entity.getBoundingBoxForCulling().inflate(0.5))
        }
        val placement = placementOf(entity)
        val halfWidth = maxOf(entity.bbWidth * 0.5f * placement.scale, 0.5f)
        val bottom = minOf(entity.y, entity.y + placement.scale * placement.groundOffsetY)
        val top = entity.y + maxOf(modelTopHeight(entity, 0f), entity.bbHeight)
        val aabb = AABB(
            entity.x - halfWidth, bottom, entity.z - halfWidth,
            entity.x + halfWidth, top, entity.z + halfWidth,
        )
        return frustum.isVisible(aabb.inflate(0.5))
    }

    override fun getTextureLocation(entity: GlbNpc): ResourceLocation = TEXTURE

    private fun placementOf(entity: GlbNpc): EntityPlacement {
        val modelId = NpcRenderAdapter.modelIdOf(entity) ?: return EntityPlacement()
        return NpcRenderAdapter.placementOf(entity, modelId)
    }

    private fun modelTopHeight(entity: GlbNpc, partialTick: Float): Float {
        GlbNpcModels.placementOf(entity, partialTick)?.let { return it.modelTopHeight }
        // Not drawn yet (culled/just spawned): fall back to asset localTopY (or vanilla bbHeight) without a pool entry.
        val modelId = NpcRenderAdapter.modelIdOf(entity) ?: return entity.bbHeight
        val placement = placementOf(entity)
        val rawTopY = GlbModelRegistry.assetFor(modelId)?.localTopY ?: entity.bbHeight
        return placement.scale * (placement.groundOffsetY + rawTopY)
    }

    companion object {
        /** Vanilla's usual entity shadow radius (LivingEntityRenderer's default). */
        private const val DEFAULT_SHADOW_RADIUS = 0.5f
        private val TEXTURE = ResourceLocation.fromNamespaceAndPath("glbrender", "npc")
    }
}
