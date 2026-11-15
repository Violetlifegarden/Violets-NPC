package com.huashanlunjian.glbrender.npc

import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData

/**
 * One performable action: a named one-shot the NPC plays instead of its locomotion clip for [ticks], rooted in place
 * while it plays when [roots] is set.
 *
 * The length lives here rather than being read off the animation because glTF clips are loaded on the client only
 * (`GlbModelRegistry`), so the server has no durations to consult. The built-in numbers are measured from arms.glb,
 * the rig every authored clip is baked on.
 */
class GlbAction(val id: String, val ticks: Int, val roots: Boolean)

/**
 * The action vocabulary, plus the synced slot carrying whichever one is playing.
 *
 * An action is runtime state, not config: it is deliberately absent from NBT so a saved NPC does not resume a
 * half-finished performance on load. CustomNPC's `AnimationType.temp` and TLM's one-shot misc channel are both
 * transient the same way, and both outrank the locomotion selection while they last.
 *
 * An unknown id resolves to "play the clip of that name once", so a newly baked motion is performable without a
 * code change; only an action that needs its own length or needs to root the NPC earns an entry here.
 */
object GlbNpcActions {
    val ATTACK = GlbAction("attack", 35, false)
    val DANCE = GlbAction("dance", 212, true)
    val LEAP = GlbAction("leap", 14, false)
    val DASH_LEAP = GlbAction("dash_leap", 12, false)
    val JUMP = GlbAction("jump", 13, false)
    val LAND = GlbAction("land", 23, false)

    private val known = listOf(ATTACK, DANCE, LEAP, DASH_LEAP, JUMP, LAND).associateBy { it.id }

    /** Resolves a script/editor-supplied name, or null when it is blank or too long to sync. */
    fun resolve(raw: String): GlbAction? {
        val id = raw.trim().lowercase()
        if (id.isEmpty() || id.length > MAX_ID_LENGTH) return null
        return known[id] ?: GlbAction(id, DEFAULT_TICKS, false)
    }

    internal val DATA_ACTION: EntityDataAccessor<String> =
        SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.STRING)

    /**
     * Bumped per performance so repeating the same action restarts its clip. The id alone cannot express that: a
     * client dedupes on clip identity, so an unchanged id would leave a finished one-shot frozen on its last frame.
     */
    internal val DATA_ACTION_EPOCH: EntityDataAccessor<Int> =
        SynchedEntityData.defineId(GlbNpc::class.java, EntityDataSerializers.INT)

    /** Forces the accessor registrations above to run; see [GlbNpcConfig.ensureAccessorsRegistered] for the timing. */
    fun ensureAccessorsRegistered() {}

    fun defineSynchedData(builder: SynchedEntityData.Builder) {
        builder.define(DATA_ACTION, "")
        builder.define(DATA_ACTION_EPOCH, 0)
    }

    /** Length given to an action with no entry of its own: long enough to read as a gesture, short enough to recover. */
    const val DEFAULT_TICKS = 40

    private const val MAX_ID_LENGTH = 64
}
