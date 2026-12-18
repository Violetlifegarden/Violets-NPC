package com.huashanlunjian.glbrender.npc.combat

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData

/**
 * Per-dimension monotonic game-tick clock persisted via MC 1.21.1 `SavedData.Factory`.
 *
 * Advances once per `LevelTickEvent.Post` regardless of `doDaylightCycle`, chunk unloading, or wall-clock drift,
 * giving dead NPCs reliable respawn deadlines across chunk unloads and server restarts.
 */
class NpcRespawnClock(initialTicks: Long = 1L) : SavedData() {
    var ticks: Long = initialTicks.coerceAtLeast(1L)
        private set

    fun advance() {
        ticks++
        setDirty()
    }

    override fun save(tag: CompoundTag, registries: HolderLookup.Provider): CompoundTag {
        tag.putLong(KEY_TICKS, ticks)
        return tag
    }

    companion object {
        private const val DATA_NAME = "glbrender_respawn_clock"
        private const val KEY_TICKS = "MonotonicTicks"

        private val FACTORY: Factory<NpcRespawnClock> = Factory(
            { NpcRespawnClock(1L) },
            { tag, _ -> NpcRespawnClock(tag.getLong(KEY_TICKS).coerceAtLeast(1L)) },
        )

        fun get(level: ServerLevel): NpcRespawnClock =
            level.dataStorage.computeIfAbsent(FACTORY, DATA_NAME)

        fun currentTick(level: ServerLevel): Long = get(level).ticks

        fun onLevelTickPost(level: ServerLevel) {
            get(level).advance()
        }
    }
}
