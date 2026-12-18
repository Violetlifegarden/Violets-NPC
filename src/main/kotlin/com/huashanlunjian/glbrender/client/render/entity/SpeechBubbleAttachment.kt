package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.render.entity.BillboardAnchor
import com.huashanlunjian.glbrender.render.entity.EntityRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.LivingEntity
import org.joml.Matrix4f

/** Text plus fade for one frame of a speech bubble. */
class BubbleContent(val text: Component, val alpha: Float)

/**
 * A camera-facing speech bubble above the name tag (and above the glyph row when one is present).
 *
 * The plate comes from the font's own background pass — the same one vanilla name tags use — so no
 * extra texture or geometry format is needed. The source function decides whether an entity is
 * currently speaking, which keeps the store (script packets, timing) outside the render layer.
 */
class SpeechBubbleAttachment<L : LivingEntity>(
    private val source: (L) -> BubbleContent?,
    /** Bubble baseline above the model top, clearing the name tag. */
    private val gapAboveModel: Float,
    /** Bubble baseline when a glyph row already occupies the space above the name tag. */
    private val gapAboveGlyphRow: Float,
    private val hasGlyphRow: (L) -> Boolean,
    private val scale: Float = GlyphRowAttachment.GLYPH_SCALE,
) : MinecraftEntityAttachment<L> {
    override val id: String = "speech-bubble"

    private val anchor = Matrix4f()

    override fun render(context: EntityRenderContext<L>, frame: MinecraftAttachmentFrame) {
        val bubble = source(context.entity) ?: return
        val alpha = (bubble.alpha * 255f).toInt().coerceIn(0, 255)
        if (alpha <= 0) return

        val font = Minecraft.getInstance().font
        val gap = if (hasGlyphRow(context.entity)) gapAboveGlyphRow else gapAboveModel

        frame.poseStack.pushPose()
        BillboardAnchor.write(context.pose.modelTopHeight, gap, scale, frame.cameraOrientation, anchor)
        frame.poseStack.last().pose().mul(anchor)
        val matrix = frame.poseStack.last().pose()
        val textColor = (alpha shl 24) or 0xFFFFFF
        // The background parameter is ARGB black; three quarters of the text alpha keeps the text readable.
        val background = (alpha * 3 / 4) shl 24
        font.drawInBatch(
            bubble.text,
            -font.width(bubble.text) / 2f,
            0f,
            textColor,
            false,
            matrix,
            frame.bufferSource,
            Font.DisplayMode.NORMAL,
            background,
            context.packedLight,
        )
        frame.poseStack.popPose()
    }
}
