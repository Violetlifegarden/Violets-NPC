package com.huashanlunjian.glbrender.client

import com.huashanlunjian.glbrender.client.dev.DevCaptureHarness
import com.huashanlunjian.glbrender.client.dev.ProbeModelRenderer
import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.client.render.entity.GlbFirstPersonArmRenderer
import com.huashanlunjian.glbrender.client.render.entity.HeldItemAttachment
import com.huashanlunjian.glbrender.client.render.entity.MinecraftAttachmentFrame
import com.huashanlunjian.glbrender.client.render.entity.MinecraftEntityRenderSession
import com.huashanlunjian.glbrender.client.render.entity.PlayerRenderAdapter
import com.huashanlunjian.glbrender.render.asset.ClipBindingPolicy
import com.huashanlunjian.glbrender.render.asset.DefaultModelAssetManager
import com.huashanlunjian.glbrender.render.asset.DefaultModelDescriptorRegistry
import com.huashanlunjian.glbrender.render.asset.FileModelSource
import com.huashanlunjian.glbrender.render.asset.ModelDescriptor
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.huashanlunjian.glbrender.render.entity.EntityRenderer
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import com.huashanlunjian.glbrender.render.pose.ProceduralHumanoidPoseLayer
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.logging.LogUtils
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.player.Player
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import net.neoforged.neoforge.client.event.RenderArmEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.client.event.RenderPlayerEvent
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.common.NeoForge
import org.lwjgl.glfw.GLFW
import org.joml.Vector3d
import java.nio.file.Path
import java.util.function.Consumer

/**
 * Client entry point: registration and wiring only.
 *
 * It builds the player-replacement consumers out of the R4 adapters and forwards NeoForge events;
 * entity drawing, attachments, first-person arm placement, dev capture and the debug probe all live in
 * their own classes.
 */
object GlbrenderClient {
    private val LOGGER = LogUtils.getLogger()

    private val tuning = GlbRenderTuning

    /** Dedicated R2 registry + manager for the player model (`-Dglbrender.model`), kept out of the NPC table. */
    private val playerDescriptors = DefaultModelDescriptorRegistry()
    private val playerAssets = DefaultModelAssetManager(
        descriptors = playerDescriptors,
        loader = MinecraftGlbRenderHost.assetLoader,
        renderDispatcher = MinecraftGlbRenderHost.renderDispatcher,
        clipLibraryProvider = GlbClipLibrary,
    )

    private val bodyPipeline: PosePipeline = if (tuning.clipsEnabled) {
        PosePipelines.humanoid(enableProceduralFallback = true)
    } else {
        PosePipeline(listOf(ProceduralHumanoidPoseLayer()))
    }

    private val playerRenderer = EntityRenderer(
        assets = playerAssets,
        adapter = PlayerRenderAdapter(bodyPipeline, tuning),
        engine = MinecraftGlbRenderHost.engine,
        queue = RenderQueue.WORLD_BATCHED,
    )

    private val playerAttachments = MinecraftEntityRenderSession<Player>(
        buildList {
            if (tuning.heldItems) {
                add(HeldItemAttachment(placement = tuning.heldItemPlacement(), seedOf = { 0 }))
            }
        },
    )

    private val firstPersonArm = GlbFirstPersonArmRenderer(
        assetManager = playerAssets,
        modelId = PlayerRenderAdapter.MODEL_ID,
        basePipeline = bodyPipeline,
        tuning = tuning,
    )

    private val capture = DevCaptureHarness(tuning)
    private val probe = ProbeModelRenderer(playerAssets, PlayerRenderAdapter.MODEL_ID, tuning)

    private val TOGGLE_MODEL = KeyMapping(
        "key.glbrender.toggleModel",
        KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_U,
        "key.categories.misc",
    )

    private class PendingPlayer(
        val player: Player,
        val partialTick: Float,
        val packedLight: Int,
    )

    private val pendingPlayers = mutableListOf<PendingPlayer>()
    private val heldItemPose = PoseStack()
    private val cameraOrigin = Vector3d()

    private var loadStarted = false
    private var broken = false
    private var drawEnabled = true
    private var lastPartialTick = 0f

    fun init(modEventBus: IEventBus) {
        modEventBus.addListener(
            EventPriority.NORMAL,
            RegisterKeyMappingsEvent::class.java,
            Consumer { it.register(TOGGLE_MODEL) },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            RenderLevelStageEvent::class.java,
            Consumer { onRenderLevelStage(it) },
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ClientTickEvent.Post::class.java,
            Consumer { onClientTick() },
        )
        if (tuning.replacePlayer) {
            MinecraftGlbRenderHost.registerAfterEntitiesHook { event ->
                if (!broken) {
                    drawPendingPlayers(event)
                }
            }
            NeoForge.EVENT_BUS.addListener(
                EventPriority.NORMAL,
                RenderPlayerEvent.Pre::class.java,
                Consumer { onRenderPlayerPre(it) },
            )
            if (firstPersonArm.enabled) {
                NeoForge.EVENT_BUS.addListener(
                    EventPriority.NORMAL,
                    RenderArmEvent::class.java,
                    Consumer { onRenderArm(it) },
                )
            }
        }
    }

    private fun onClientTick() {
        pendingPlayers.clear()
        val minecraft = Minecraft.getInstance()
        if (TOGGLE_MODEL.consumeClick()) {
            drawEnabled = !drawEnabled
            LOGGER.info("glbrender: model {} (fps {})", if (drawEnabled) "ON" else "OFF", minecraft.fps)
        }
        capture.onClientTick(minecraft)
    }

    private fun onRenderPlayerPre(event: RenderPlayerEvent.Pre) {
        if (broken || !drawEnabled) return
        ensureLoadStarted()
        if (playerAssets.get(PlayerRenderAdapter.MODEL_ID) == null) return
        event.isCanceled = true
        pendingPlayers.add(PendingPlayer(event.entity, event.partialTick, event.packedLight))
    }

    private fun drawPendingPlayers(event: RenderLevelStageEvent) {
        if (pendingPlayers.isEmpty()) return
        if (playerAssets.get(PlayerRenderAdapter.MODEL_ID) == null) {
            pendingPlayers.clear()
            return
        }
        val minecraft = Minecraft.getInstance()
        val camera = event.camera.position
        val origin = cameraOrigin.set(camera.x, camera.y, camera.z)
        val bufferSource = minecraft.renderBuffers().bufferSource()
        val cameraOrientation = minecraft.entityRenderDispatcher.cameraOrientation()
        try {
            for (pending in pendingPlayers) {
                val gameTick = minecraft.level?.gameTime ?: pending.player.tickCount.toLong()
                val pose = playerRenderer.submit(
                    entity = pending.player,
                    gameTick = gameTick,
                    partialTick = pending.partialTick,
                    packedLight = pending.packedLight,
                    camera = origin,
                ) { context ->
                    playerAttachments.render(
                        context,
                        MinecraftAttachmentFrame(
                            poseStack = heldItemPose,
                            bufferSource = bufferSource,
                            cameraOrientation = cameraOrientation,
                            modelView = event.modelViewMatrix,
                        ),
                    )
                }
                if (pose != null) {
                    capture.onModelDrawn()
                }
            }
        } catch (error: RuntimeException) {
            LOGGER.error("glbrender: player draw failed", error)
            broken = true
        } finally {
            pendingPlayers.clear()
        }
        capture.onPlayerSubmitted(minecraft, MinecraftGlbRenderHost.adoptMainSurface())
    }

    private fun onRenderArm(event: RenderArmEvent) {
        if (broken || !drawEnabled) return
        ensureLoadStarted()
        if (firstPersonArm.onRenderArm(event, lastPartialTick)) {
            capture.onModelDrawn()
        }
    }

    private fun onRenderLevelStage(event: RenderLevelStageEvent) {
        lastPartialTick = event.partialTick.getGameTimeDeltaPartialTick(true)
        if (event.stage !== RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return
        val minecraft = Minecraft.getInstance()
        if (broken) return
        ensureLoadStarted()
        capture.maybeRunSmokeTest(minecraft)

        val surface = MinecraftGlbRenderHost.adoptMainSurface()
        MinecraftGlbRenderHost.engine.ensureFrameStarted(surface)

        if (tuning.replacePlayer) return
        if (!drawEnabled || playerAssets.get(PlayerRenderAdapter.MODEL_ID) == null) return
        capture.beforeProbeDraw(minecraft, surface)
        if (probe.draw(event.camera, surface, event.renderTick, event.modelViewMatrix)) {
            capture.onModelDrawn()
        }
        capture.afterProbeDraw(minecraft, surface)
    }

    private fun ensureLoadStarted() {
        if (loadStarted) return
        loadStarted = true
        // Player replacement is optional; an NPC-only installation needs no player model.
        val modelPath = modelPath() ?: return
        playerDescriptors.register(
            ModelDescriptor(
                id = PlayerRenderAdapter.MODEL_ID,
                source = FileModelSource(modelPath),
                clipPolicy = if (tuning.clipsEnabled) ClipBindingPolicy.OwnOrLibrary() else ClipBindingPolicy.OwnOnly,
            ),
        )
        playerAssets.preload(PlayerRenderAdapter.MODEL_ID)
    }

    private fun defaultModelPath(): Path = FMLPaths.GAMEDIR.get().resolve("models").resolve("deepseek-chan.glb")

    /**
     * `-Dglbrender.model=<path>` accepts an absolute path, a game-dir-relative path, or a bare name under
     * `models/`; without the property the default `models/deepseek-chan.glb` is used when it exists.
     */
    private fun modelPath(): Path? {
        val configured = tuning.playerModel
        if (configured == null) {
            return defaultModelPath().takeIf { it.toFile().isFile }
        }
        val given = Path.of(configured)
        val gameDir = FMLPaths.GAMEDIR.get()
        return sequenceOf(given, gameDir.resolve(configured), gameDir.resolve("models").resolve(configured))
            .firstOrNull { it.toFile().isFile }
            ?: run {
                LOGGER.warn("glbrender: -Dglbrender.model={} not found as given or under {}", configured, gameDir)
                null
            }
    }
}
