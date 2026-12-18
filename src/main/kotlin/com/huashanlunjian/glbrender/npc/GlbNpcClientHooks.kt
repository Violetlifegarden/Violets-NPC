package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.net.bridge.ClientBridgeEvent
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.bridge.ClientUiEvent
import com.huashanlunjian.glbrender.net.core.Subscription
import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.npc.net.SyncScriptConsolePacket
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component

/**
 * Legacy compatibility shim forwarding assignments to [ClientEventDispatcher].
 *
 * All internal subsystems subscribe to [ClientEventDispatcher] directly; setting any callback property here
 * transparently subscribes (and unsubscribes on replacement or `null`) so older callers continue to work.
 */
@Deprecated("Subscribe to com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher instead")
object GlbNpcClientHooks {
    private class HookSlot<E : ClientBridgeEvent, F>(
        private val eventType: Class<E>,
        private val invoke: (F, E) -> Unit,
    ) {
        private var current: F? = null
        private var subscription: Subscription = Subscription.NOOP

        fun get(): F? = current

        @Synchronized
        fun set(value: F?) {
            subscription.unsubscribe()
            subscription = Subscription.NOOP
            current = value
            if (value != null) {
                subscription = ClientEventDispatcher.subscribe(eventType) { event ->
                    invoke(value, event)
                }
            }
        }
    }

    private val openDialogSlot = HookSlot<ClientUiEvent.OpenDialog, (Component, List<String>) -> Unit>(
        ClientUiEvent.OpenDialog::class.java,
    ) { fn, event -> fn(event.npcName, event.lines) }

    private val openDialogChooserSlot = HookSlot<ClientUiEvent.OpenDialogChooser, (Component, List<Int>, List<String>) -> Unit>(
        ClientUiEvent.OpenDialogChooser::class.java,
    ) { fn, event -> fn(event.npcName, event.dialogIds, event.fallbackLines) }

    private val applyWorldDataSlot = HookSlot<ClientNetEvent.WorldDataSynced, (CompoundTag) -> Unit>(
        ClientNetEvent.WorldDataSynced::class.java,
    ) { fn, event -> fn(event.tag) }

    private val applyScriptConsoleSlot = HookSlot<ClientNetEvent.ScriptConsoleSynced, (SyncScriptConsolePacket) -> Unit>(
        ClientNetEvent.ScriptConsoleSynced::class.java,
    ) { fn, event -> fn(SyncScriptConsolePacket(event.entityId, event.snapshot)) }

    private val applyCameraSlot = HookSlot<ClientNetEvent.CameraShotReceived, (ScriptCameraPacket) -> Unit>(
        ClientNetEvent.CameraShotReceived::class.java,
    ) { fn, event -> fn(event.packet) }

    private val applyCameraLensSlot = HookSlot<ClientNetEvent.CameraLensReceived, (ScriptCameraLensPacket) -> Unit>(
        ClientNetEvent.CameraLensReceived::class.java,
    ) { fn, event -> fn(event.packet) }

    private val applyEffectSlot = HookSlot<ClientNetEvent.StageEffectReceived, (ScriptEffectPacket) -> Unit>(
        ClientNetEvent.StageEffectReceived::class.java,
    ) { fn, event -> fn(event.packet) }

    var openDialog: ((npcName: Component, lines: List<String>) -> Unit)?
        get() = openDialogSlot.get()
        set(value) = openDialogSlot.set(value)

    var openDialogChooser: ((npcName: Component, dialogIds: List<Int>, fallbackLines: List<String>) -> Unit)?
        get() = openDialogChooserSlot.get()
        set(value) = openDialogChooserSlot.set(value)

    var applyWorldData: ((CompoundTag) -> Unit)?
        get() = applyWorldDataSlot.get()
        set(value) = applyWorldDataSlot.set(value)

    var applyScriptConsole: ((SyncScriptConsolePacket) -> Unit)?
        get() = applyScriptConsoleSlot.get()
        set(value) = applyScriptConsoleSlot.set(value)

    var applyCamera: ((ScriptCameraPacket) -> Unit)?
        get() = applyCameraSlot.get()
        set(value) = applyCameraSlot.set(value)

    var applyCameraLens: ((ScriptCameraLensPacket) -> Unit)?
        get() = applyCameraLensSlot.get()
        set(value) = applyCameraLensSlot.set(value)

    var applyEffect: ((ScriptEffectPacket) -> Unit)?
        get() = applyEffectSlot.get()
        set(value) = applyEffectSlot.set(value)
}
