package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.bridge.ClientUiEvent
import com.huashanlunjian.glbrender.net.core.Subscription
import net.minecraft.client.Minecraft

/**
 * Installs the default client-side consumers onto [ClientEventDispatcher] and coordinates client session cleanup.
 *
 * Replaces the legacy mutable callback wiring in `GlbNpcClientHooks`: installation is idempotent, subscriptions
 * are tracked explicitly for clean teardown, and additional client modules or active UI screens (such as
 * `GlbScriptConsoleScreen`) subscribe directly to [ClientEventDispatcher] without coupling this bridge to concrete
 * editor screens.
 */
object GlbClientBridge {
    private val lock = Any()
    private val subscriptions = ArrayList<Subscription>()
    private var installed = false

    fun install() {
        synchronized(lock) {
            if (installed) return
            installed = true

            subscriptions += ClientEventDispatcher.subscribe<ClientUiEvent.OpenDialog> { event ->
                Minecraft.getInstance().setScreen(GlbDialogScreen(event.npcName, event.lines))
            }
            subscriptions += ClientEventDispatcher.subscribe<ClientUiEvent.OpenDialogChooser> { event ->
                val dialogs = event.dialogIds.mapNotNull { GlbNpcWorldCache.dialog(it) }
                val screen = when {
                    dialogs.isNotEmpty() -> GlbDialogOptionsScreen(event.npcName, dialogs)
                    event.fallbackLines.isNotEmpty() -> GlbDialogScreen(event.npcName, event.fallbackLines)
                    else -> null
                }
                if (screen != null) Minecraft.getInstance().setScreen(screen)
            }
            subscriptions += ClientEventDispatcher.subscribe<ClientNetEvent.WorldDataSynced> { event ->
                GlbNpcWorldCache.apply(event.tag)
            }
            subscriptions += ClientEventDispatcher.subscribe<ClientNetEvent.CameraShotReceived> { event ->
                GlbCameraController.apply(event.packet)
            }
            subscriptions += ClientEventDispatcher.subscribe<ClientNetEvent.CameraLensReceived> { event ->
                GlbCameraController.applyLens(event.packet)
            }
            subscriptions += ClientEventDispatcher.subscribe<ClientNetEvent.StageEffectReceived> { event ->
                GlbNpcEffects.apply(event.packet)
            }
        }
    }

    fun uninstall() {
        synchronized(lock) {
            if (!installed) return
            subscriptions.forEach { it.unsubscribe() }
            subscriptions.clear()
            installed = false
        }
    }

    /** Clears transient client session state when disconnecting from a world/server. */
    fun resetSession() {
        GlbCameraController.release()
        GlbNpcEffects.clear()
        GlbNpcWorldCache.clear()
    }
}
