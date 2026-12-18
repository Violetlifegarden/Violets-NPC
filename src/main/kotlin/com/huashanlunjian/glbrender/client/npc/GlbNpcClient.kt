package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.GlbRenderContent
import com.huashanlunjian.glbrender.client.npc.editor.session.NpcEditorRegistry
import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import net.minecraft.world.item.CreativeModeTabs
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.client.event.EntityRenderersEvent
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent
import net.neoforged.neoforge.client.event.ViewportEvent
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent
import java.util.function.Consumer

/**
 * Client-only registrations for the NPC: its [GlbNpcRenderer], its spawn egg in the creative Spawning tab, client
 * bridge event bindings ([GlbClientBridge]), and once-per-frame / session-reset hooks. The model-descriptor table
 * itself is common data registered from [GlbRenderContent.register]. References client-only classes, so [register]
 * runs only under the client dist guard.
 */
object GlbNpcClient {
    fun register(bus: IEventBus) {
        GlbClientBridge.install()
        NpcEditorRegistry.registerBuiltins()
        bus.addListener(
            EventPriority.NORMAL,
            EntityRenderersEvent.RegisterRenderers::class.java,
            Consumer { event ->
                event.registerEntityRenderer(GlbRenderContent.GLB_NPC.get(), ::GlbNpcRenderer)
            },
        )
        bus.addListener(
            EventPriority.NORMAL,
            BuildCreativeModeTabContentsEvent::class.java,
            Consumer { event ->
                if (event.tabKey == CreativeModeTabs.SPAWN_EGGS) {
                    event.accept(GlbRenderContent.GLB_NPC_SPAWN_EGG.get())
                }
            },
        )
        // Bind the editor menu to its client screen (the panel opened by NpcInteractionComponent).
        bus.addListener(
            EventPriority.NORMAL,
            RegisterMenuScreensEvent::class.java,
            Consumer { event ->
                event.register(GlbRenderContent.GLB_NPC_MENU.get()) { menu, inv, title ->
                    GlbNpcEditorScreen(menu, inv, title)
                }
            },
        )
        // The scripted lens' FOV half: this event is where the frame's field of view is decided, once per frame.
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ViewportEvent.ComputeFov::class.java,
            Consumer { event -> GlbCameraController.applyFov(event.getFOV())?.let { event.setFOV(it) } },
        )
        // Frame-start instance pruning and session cleanup are driven centrally by MinecraftGlbRenderHost;
        // batched NPC draw tasks flush together with all other WORLD_BATCHED consumers at AFTER_ENTITIES.
        MinecraftGlbRenderHost.registerFrameStartHook { GlbNpcModels.pruneRemoved() }
        MinecraftGlbRenderHost.registerSessionResetHook {
            GlbNpcModels.clearAll()
            GlbClientBridge.resetSession()
        }
    }
}
