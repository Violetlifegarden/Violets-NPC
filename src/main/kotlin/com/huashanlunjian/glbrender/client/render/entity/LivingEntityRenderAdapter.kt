package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.client.render.MinecraftPoseAdapters
import com.huashanlunjian.glbrender.render.entity.EntityBody
import com.huashanlunjian.glbrender.render.entity.EntityRenderAdapter
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseDiagnostics
import net.minecraft.world.entity.LivingEntity

/**
 * Shared [EntityRenderAdapter] base for every Minecraft living entity.
 *
 * Owns the single `LivingEntity -> PoseContext` mapping (via [MinecraftPoseAdapters]) plus the bounding
 * box / position reads, so consumers only answer the genuinely different questions: which model, what
 * placement, what appearance, which yaw.
 */
abstract class LivingEntityRenderAdapter<L : LivingEntity> : EntityRenderAdapter<L> {
    final override fun keyOf(entity: L): Any = entity.uuid

    final override fun poseOf(entity: L, gameTick: Long, partialTick: Float): PoseContext =
        MinecraftPoseAdapters.buildPoseContext(
            entity = entity,
            gameTick = gameTick,
            partialTick = partialTick,
            forcedClip = forcedClipOf(entity),
            clockPaused = clockPausedOf(entity),
            clockSpeed = clockSpeedOf(entity),
            diagnostics = diagnosticsOf(entity),
        )

    final override fun bodyOf(entity: L, partialTick: Float, out: EntityBody): EntityBody {
        val position = entity.getPosition(partialTick)
        out.x = position.x
        out.y = position.y
        out.z = position.z
        out.width = entity.bbWidth
        out.height = entity.bbHeight
        return out
    }

    final override fun isRemoved(entity: L): Boolean = entity.isRemoved

    /** Scripted one-shot / forced clip for this frame, or null to let the locomotion table decide. */
    protected open fun forcedClipOf(entity: L): ClipOverrideIntent? = null

    /** Freezes clip playback while keeping overlays responsive (NPC tableau beats). */
    protected open fun clockPausedOf(entity: L): Boolean = false

    /** Global clip playback scale on top of any forced-clip speed. */
    protected open fun clockSpeedOf(entity: L): Float = 1f

    /** Where unresolved forced clips are reported; defaults to the entity-deduplicated chat/log channel. */
    protected open fun diagnosticsOf(entity: L): PoseDiagnostics = MinecraftPoseAdapters.entityDiagnostics(entity)
}
