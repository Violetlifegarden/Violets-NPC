package com.huashanlunjian.glbrender.npc

import java.util.concurrent.ConcurrentHashMap

/**
 * One performable action: a named one-shot the NPC plays instead of its locomotion clip for [ticks], rooted in place
 * while it plays when [roots] is set.
 *
 * The length lives here rather than being read off the animation because glTF clips are loaded on the client only
 * (`GlbModelRegistry`), so the server has no durations to consult. The built-in numbers are measured from arms.glb,
 * the rig every authored clip is baked on.
 */
data class GlbAction(val id: String, val ticks: Int, val roots: Boolean)

/**
 * The performable action vocabulary.
 *
 * Runtime synced slots (`actionId`, `actionEpoch`) now live centrally on [GlbNpc] / [com.huashanlunjian.glbrender.npc.data.NpcDataStore],
 * leaving this object as a pure, extensible registry with zero Minecraft entity-data coupling.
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

    private val registry = ConcurrentHashMap<String, GlbAction>().apply {
        listOf(ATTACK, DANCE, LEAP, DASH_LEAP, JUMP, LAND).forEach { put(it.id, it) }
    }

    /** Registers or overrides a named action in the vocabulary (normalized to trimmed lowercase). */
    fun register(action: GlbAction) {
        val key = action.id.trim().lowercase()
        require(key.isNotEmpty() && key.length <= MAX_ID_LENGTH) { "Invalid action id: '${action.id}'" }
        require(action.ticks > 0) { "Action ticks must be positive: ${action.ticks}" }
        registry[key] = action.copy(id = key)
    }

    /** Resolves a script/editor-supplied name, or null when it is blank or too long to sync. */
    fun resolve(raw: String): GlbAction? {
        val id = raw.trim().lowercase()
        if (id.isEmpty() || id.length > MAX_ID_LENGTH) return null
        return registry[id] ?: GlbAction(id, DEFAULT_TICKS, false)
    }

    /** Length given to an action with no entry of its own: long enough to read as a gesture, short enough to recover. */
    const val DEFAULT_TICKS = 40

    const val MAX_ID_LENGTH = 64
}
