package com.huashanlunjian.glbrender.net.bridge

import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSnapshot
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component

/**
 * Common-side event contract bridging server-safe code and client-only handlers without referencing
 * `net.minecraft.client`.
 *
 * Open top-level interface so future feature modules can publish custom client events on [ClientEventDispatcher]
 * while built-in network and UI events remain exhaustively grouped under [ClientNetEvent] and [ClientUiEvent].
 */
interface ClientBridgeEvent

/** Events delivered from server->client network payloads on the client main thread. */
sealed interface ClientNetEvent : ClientBridgeEvent {
    data class WorldDataSynced(val tag: CompoundTag) : ClientNetEvent

    data class ScriptConsoleSynced(
        val entityId: Int,
        val snapshot: GlbScriptConsoleSnapshot,
    ) : ClientNetEvent

    data class CameraShotReceived(val packet: ScriptCameraPacket) : ClientNetEvent

    data class CameraLensReceived(val packet: ScriptCameraLensPacket) : ClientNetEvent

    data class StageEffectReceived(val packet: ScriptEffectPacket) : ClientNetEvent
}

/** Local client-side UI requests raised from common entity interaction code (no server round trip). */
sealed interface ClientUiEvent : ClientBridgeEvent {
    data class OpenDialog(
        val npcName: Component,
        val lines: List<String>,
    ) : ClientUiEvent

    data class OpenDialogChooser(
        val npcName: Component,
        val dialogIds: List<Int>,
        val fallbackLines: List<String>,
    ) : ClientUiEvent
}
