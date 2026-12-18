package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.render.entity.BillboardAnchor
import com.huashanlunjian.glbrender.render.entity.EntityRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.world.entity.LivingEntity
import org.joml.Matrix4f

/** One camera-facing glyph plus its RGB colour (alpha is forced opaque). */
class GlyphSpec(val glyph: String, val color: Int)

/**
 * A camera-facing row of glyphs above the name tag (the NPC "marks" row, generalised).
 *
 * The source function decides which glyphs an entity has; the attachment owns layout, so any future
 * consumer (status icons, quest markers) reuses the same code path instead of copying the font math.
 */
class GlyphRowAttachment<L : LivingEntity>(
    private val source: (L) -> List<GlyphSpec>,
    /** Gap above the scaled model top, so the row clears the name tag. */
    private val gapAboveModel: Float,
    private val scale: Float = GLYPH_SCALE,
    private val glyphGap: Int = GLYPH_GAP,
) : MinecraftEntityAttachment<L> {
    override val id: String = "glyph-row"

    private val anchor = Matrix4f()

    override fun render(context: EntityRenderContext<L>, frame: MinecraftAttachmentFrame) {
        val specs = source(context.entity)
        if (specs.isEmpty()) return
        val font = Minecraft.getInstance().font
        var totalWidth = (glyphGap * (specs.size - 1)).toFloat()
        for (spec in specs) {
            totalWidth += font.width(spec.glyph)
        }

        frame.poseStack.pushPose()
        BillboardAnchor.write(context.pose.modelTopHeight, gapAboveModel, scale, frame.cameraOrientation, anchor)
        frame.poseStack.last().pose().mul(anchor)
        val matrix = frame.poseStack.last().pose()
        var x = -totalWidth / 2f
        for (spec in specs) {
            font.drawInBatch(
                spec.glyph,
                x,
                0f,
                OPAQUE or (spec.color and 0xFFFFFF),
                true,
                matrix,
                frame.bufferSource,
                Font.DisplayMode.NORMAL,
                0,
                context.packedLight,
            )
            x += font.width(spec.glyph) + glyphGap
        }
        frame.poseStack.popPose()
    }

    companion object {
        /** Vanilla name-tag text scale; glyph rows use the same size. */
        const val GLYPH_SCALE: Float = 0.025f

        /** Space between adjacent glyphs, in font pixels (before [GLYPH_SCALE] is applied). */
        const val GLYPH_GAP: Int = 4

        private const val OPAQUE = 0xFF000000.toInt()
    }
}
