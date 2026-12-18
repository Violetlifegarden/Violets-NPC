package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.client.render.entity.BubbleContent
import com.huashanlunjian.glbrender.client.render.entity.GlyphRowAttachment
import com.huashanlunjian.glbrender.client.render.entity.GlyphSpec
import com.huashanlunjian.glbrender.client.render.entity.HeldItemAttachment
import com.huashanlunjian.glbrender.client.render.entity.MinecraftEntityAttachment
import com.huashanlunjian.glbrender.client.render.entity.SpeechBubbleAttachment
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcMark
import com.huashanlunjian.glbrender.render.pose.DefaultRigSocketResolver

/**
 * The [GlbNpc] attachment set: socket-resolved held items, the Advanced-tab mark row, and the scripted
 * speech bubble.
 *
 * Nothing here is NPC matrix math; each entry only supplies "what to draw for this NPC" to the shared
 * R4 attachment renderers, so another entity type can reuse the same classes with different sources.
 */
object GlbNpcAttachments {
    /** Gap above the scaled model top, so the row clears the name tag. */
    private const val MARK_HEIGHT_ABOVE_MODEL = 0.85f

    /** Bubble baseline above the model top, clearing the name tag. */
    private const val BUBBLE_ABOVE_MODEL = 0.95f

    /** Bubble baseline when a mark row already occupies the space above the name tag. */
    private const val BUBBLE_ABOVE_MARKS = 1.35f

    fun create(): List<MinecraftEntityAttachment<GlbNpc>> = buildList {
        if (GlbRenderTuning.heldItems) {
            add(
                HeldItemAttachment(
                    placement = GlbRenderTuning.heldItemPlacement(),
                    resolver = DefaultRigSocketResolver(),
                ),
            )
        }
        add(GlyphRowAttachment(source = ::marksOf, gapAboveModel = MARK_HEIGHT_ABOVE_MODEL))
        add(
            SpeechBubbleAttachment(
                source = ::bubbleOf,
                gapAboveModel = BUBBLE_ABOVE_MODEL,
                gapAboveGlyphRow = BUBBLE_ABOVE_MARKS,
                hasGlyphRow = ::hasMarks,
            ),
        )
    }

    private fun hasMarks(entity: GlbNpc): Boolean =
        entity.data.social.advanced.marks.any { it.type in 1..GlbNpcMark.TYPE_STAR }

    private fun marksOf(entity: GlbNpc): List<GlyphSpec> {
        val marks = entity.data.social.advanced.marks
        if (marks.none { it.type in 1..GlbNpcMark.TYPE_STAR }) return emptyList()
        return marks
            .filter { it.type in 1..GlbNpcMark.TYPE_STAR }
            .map { GlyphSpec(GlbNpcMark.GLYPHS[it.type], it.color) }
    }

    private fun bubbleOf(entity: GlbNpc): BubbleContent? {
        val bubble = GlbNpcEffects.bubble(entity.uuid) ?: return null
        return BubbleContent(bubble.text, bubble.alpha)
    }
}
