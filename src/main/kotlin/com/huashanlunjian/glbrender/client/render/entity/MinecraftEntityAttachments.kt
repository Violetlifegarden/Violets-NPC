package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.render.entity.EntityRenderContext
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.entity.LivingEntity
import org.joml.Matrix4f
import org.joml.Quaternionf

/**
 * Per-frame Minecraft state an attachment needs.
 *
 * [poseStack] is already translated to the entity by the vanilla dispatcher. [modelView] is only set by
 * passes that draw outside the normal entity traversal (the player replacement runs at AFTER_ENTITIES),
 * where item geometry must be re-anchored to the level's model-view.
 */
class MinecraftAttachmentFrame(
    val poseStack: PoseStack,
    val bufferSource: MultiBufferSource,
    val cameraOrientation: Quaternionf,
    val modelView: Matrix4f? = null,
) {
    /** Flushes a batched buffer source; a no-op for sources that are not vanilla's batching one. */
    fun endBatch() {
        (bufferSource as? MultiBufferSource.BufferSource)?.endBatch()
    }
}

/**
 * A Minecraft-side attachment drawn alongside a submitted GLB entity: held items, mark rows, speech
 * bubbles. Attachments never touch pose or instance state — they only read the resolved context.
 */
interface MinecraftEntityAttachment<L : LivingEntity> {
    /** Stable id used in logs and for ordering documentation. */
    val id: String

    fun render(context: EntityRenderContext<L>, frame: MinecraftAttachmentFrame)
}

/** Ordered attachment list for one consumer (e.g. NPC = held items, marks, bubble). */
class MinecraftEntityRenderSession<L : LivingEntity>(
    private val attachments: List<MinecraftEntityAttachment<L>>,
) {
    fun render(context: EntityRenderContext<L>, frame: MinecraftAttachmentFrame) {
        for (attachment in attachments) {
            attachment.render(context, frame)
        }
    }
}
