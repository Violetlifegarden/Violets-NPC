package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.render.entity.EntityAppearance
import com.huashanlunjian.glbrender.render.entity.VisualModifier
import com.huashanlunjian.glbrender.stage.runtime.StageEffectState
import com.huashanlunjian.glbrender.stage.service.StagePacketMapper
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import top.fifthlight.blazerod.model.rgbaFromArgb
import java.util.UUID

/**
 * Thin Minecraft client adapter over [StageEffectState].
 *
 * Resolves network entity ids to stable UUIDs and wraps bubble strings in [Component] while all expiration,
 * tail-fade, and color-blending state lives in the pure-JVM [StageEffectState].
 */
object GlbNpcEffects {
    /** A bubble as the renderer needs it this frame: text plus the fade applied to text and backdrop. */
    class BubbleView(val text: Component, val alpha: Float)

    private val state = StageEffectState()

    fun apply(packet: ScriptEffectPacket) {
        val uuid = Minecraft.getInstance().level?.getEntity(packet.entityId)?.uuid ?: return
        val command = StagePacketMapper.fromEffectPacket(packet) ?: return
        state.apply(uuid, command)
    }

    fun tint(uuid: UUID, base: Int): Int = state.resolveTint(uuid, base)

    fun bubble(uuid: UUID): BubbleView? {
        val active = state.resolveBubble(uuid) ?: return null
        return BubbleView(Component.literal(active.text), active.alpha)
    }

    fun clear() {
        state.clear()
    }
}

/**
 * Applies the active hit flash as a [VisualModifier] instead of branching inside the draw path.
 */
object NpcFlashModifier : VisualModifier<GlbNpc> {
    override fun apply(entity: GlbNpc, appearance: EntityAppearance): EntityAppearance {
        val base = entity.data.appearance.tint
        val flashed = GlbNpcEffects.tint(entity.uuid, base)
        return if (flashed == base) appearance else appearance.copy(tint = rgbaFromArgb(flashed))
    }
}
