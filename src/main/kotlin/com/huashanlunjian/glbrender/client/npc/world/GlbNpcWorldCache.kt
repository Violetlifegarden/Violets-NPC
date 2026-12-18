package com.huashanlunjian.glbrender.client.npc.world

import com.huashanlunjian.glbrender.net.core.Subscription
import com.huashanlunjian.glbrender.net.core.VersionedChangeNotifier
import com.huashanlunjian.glbrender.npc.world.GlbDialogDef
import com.huashanlunjian.glbrender.npc.world.GlbFaction
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.huashanlunjian.glbrender.npc.world.GlbTransportLocation
import com.mojang.logging.LogUtils
import net.minecraft.nbt.CompoundTag

/**
 * Client-side mirror of [GlbNpcWorldData], refreshed by [com.huashanlunjian.glbrender.npc.net.SyncWorldDataPacket]
 * (login and after every edit). Editors and the talk chooser read it directly without waiting on a round trip, and
 * UI screens may subscribe to reactive snapshot updates via [subscribe].
 */
object GlbNpcWorldCache {
    private val LOGGER = LogUtils.getLogger()

    @Volatile
    private var data = GlbNpcWorldData()

    private val notifier = VersionedChangeNotifier<GlbNpcWorldData> { error ->
        LOGGER.error("glbrender: world cache subscriber failed during update", error)
    }

    fun apply(tag: CompoundTag): Long {
        val next = GlbNpcWorldData.fromTag(tag)
        data = next
        return notifier.notifyChanged(next)
    }

    /** Resets cached world tables on disconnect / session switch and notifies subscribers. */
    fun clear(): Long {
        val empty = GlbNpcWorldData()
        data = empty
        return notifier.notifyChanged(empty)
    }

    fun version(): Long = notifier.version

    fun subscribe(listener: (data: GlbNpcWorldData, version: Long) -> Unit): Subscription =
        notifier.subscribe(listener)

    fun subscriberCount(): Int = notifier.subscriberCount()

    fun current(): GlbNpcWorldData = data

    fun factions(): List<GlbFaction> = data.factions()
    fun dialogs(): List<GlbDialogDef> = data.dialogs()
    fun linkedNames(): List<String> = data.linkedNames()
    fun transport(): List<GlbTransportLocation> = data.transport()

    fun faction(id: Int): GlbFaction? = data.faction(id)
    fun dialog(id: Int): GlbDialogDef? = data.dialog(id)
}
