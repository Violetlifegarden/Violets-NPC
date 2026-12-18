package com.huashanlunjian.glbrender.render.asset

import com.huashanlunjian.glbrender.render.pose.AnimationTables
import com.huashanlunjian.glbrender.render.pose.ArmMaskPoseLayer
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.DefaultRigSocketResolver
import com.huashanlunjian.glbrender.render.pose.FirstPersonArmConfig
import com.huashanlunjian.glbrender.render.pose.FirstPersonArmPlacement
import com.huashanlunjian.glbrender.render.pose.HandSide
import com.huashanlunjian.glbrender.render.pose.LocomotionSnapshot
import com.huashanlunjian.glbrender.render.pose.LoopMode
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseDiagnostics
import com.huashanlunjian.glbrender.render.pose.PoseEvalFrame
import com.huashanlunjian.glbrender.render.pose.PoseLayer
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PosePipelines
import com.huashanlunjian.glbrender.render.pose.PoseRuntimeState
import com.huashanlunjian.glbrender.render.pose.PoseStateKey
import com.huashanlunjian.glbrender.render.pose.RigSocket
import com.huashanlunjian.glbrender.render.pose.SocketTransform
import com.huashanlunjian.glbrender.render.pose.VehicleKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.model.Camera
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.NodeId
import top.fifthlight.blazerod.model.NodeTransform
import top.fifthlight.blazerod.model.NodeTransformView
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.model.animation.SimpleAnimationState
import top.fifthlight.blazerod.model.loader.LoadResult
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationItemPendingValues
import top.fifthlight.blazerod.render.api.resource.CameraTransform
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderExpression
import top.fifthlight.blazerod.render.api.resource.RenderExpressionGroup
import top.fifthlight.blazerod.render.api.resource.RenderNode
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.api.resource.RenderTask
import top.fifthlight.blazerod.render.common.BlazeRod
import top.fifthlight.blazerod.render.runtime.BlazeRodRuntime
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer
import kotlin.math.abs

/**
 * Self-contained verification suite for R2 (asset/skeleton/clips/manager/handle/pool) and R3
 * (animation table/pose pipeline/layers/sockets/first-person arm placement) inside `:glb-core`.
 * Zero Minecraft dependency.
 */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        println("  PASS $name")
        passed++
    }
    suspend fun suspendTest(name: String, block: suspend () -> Unit) {
        block()
        println("  PASS $name")
        passed++
    }

    // ---- Part A: Pure logic unit tests (no GL required) ----

    test("R2 RigSkeleton resolves HumanoidTag, VRM, PMX, Mixamo(: and _), upper-body & branch masks") {
        val root = SyntheticNode(0, "Root")
        val spine = SyntheticNode(1, "spine") // VRM
        val head = SyntheticNode(2, "mixamorig:Head") // Mixamo colon
        val leftShoulder = SyntheticNode(3, "mixamorig_LeftArm") // Mixamo underscore
        val leftElbow = SyntheticNode(4, "mixamorig_LeftForeArm")
        val leftHand = SyntheticNode(5, "mixamorig_LeftHand")
        val rightShoulder = SyntheticNode(6, "arm_R") // explicit HumanoidTag
        val rightElbow = SyntheticNode(7, "RightElbow") // PMX English ("RightElbow")
        val rightHand = SyntheticNode(8, "rightHand") // VRM
        val leftLeg = SyntheticNode(9, "mixamorig_LeftUpLeg")

        root.addChild(spine)
        root.addChild(leftLeg)
        spine.addChild(head)
        spine.addChild(leftShoulder)
        leftShoulder.addChild(leftElbow)
        leftElbow.addChild(leftHand)
        spine.addChild(rightShoulder)
        rightShoulder.addChild(rightElbow)
        rightElbow.addChild(rightHand)

        val scene = SyntheticScene(
            rootNode = root,
            nodes = listOf(root, spine, head, leftShoulder, leftElbow, leftHand, rightShoulder, rightElbow, rightHand, leftLeg),
            humanoidTagMap = mapOf(HumanoidTag.RIGHT_UPPER_ARM to rightShoulder),
        )
        val skeleton = DefaultRigSkeleton.fromScene(scene)
        check(skeleton.hasHeadBone)
        check(skeleton.nodeIndexOf(HumanoidTag.SPINE) == 1)
        check(skeleton.nodeIndexOf(HumanoidTag.HEAD) == 2)
        check(skeleton.nodeIndexOf(HumanoidTag.LEFT_UPPER_ARM) == 3)
        check(skeleton.nodeIndexOf(HumanoidTag.LEFT_LOWER_ARM) == 4)
        check(skeleton.nodeIndexOf(HumanoidTag.LEFT_HAND) == 5)
        check(skeleton.nodeIndexOf(HumanoidTag.RIGHT_UPPER_ARM) == 6)
        check(skeleton.nodeIndexOf(HumanoidTag.RIGHT_LOWER_ARM) == 7)
        check(skeleton.nodeIndexOf(HumanoidTag.RIGHT_HAND) == 8)
        check(skeleton.nodeIndexOf(HumanoidTag.LEFT_UPPER_LEG) == 9)
        check(skeleton.nodeIndexOf("MIXAMORIG:HEAD") == 2)

        check(skeleton.leftUpperBodyMask[1] && skeleton.leftUpperBodyMask[2] && skeleton.leftUpperBodyMask[5])
        check(!skeleton.leftUpperBodyMask[8] && !skeleton.leftUpperBodyMask[9])
        check(skeleton.rightUpperBodyMask[1] && skeleton.rightUpperBodyMask[8] && !skeleton.rightUpperBodyMask[5])

        val armBranch = skeleton.buildBranchMask(rootNodeIndex = 6, keepAncestorsOfNodeIndex = 8)
        check(armBranch[0] && armBranch[1] && armBranch[6] && armBranch[7] && armBranch[8])
        check(!armBranch[2] && !armBranch[3] && !armBranch[9])
    }

    test("R2 ModelClipSet exact and keyword matching with fallbackToFirst") {
        val walk = FakeAnimationItem("Walk_Cycle", 1.2f)
        val idle = FakeAnimationItem("Standing_Idle", 2.0f)
        val swing = FakeAnimationItem("Right_Punch", 0.5f)
        val set = DefaultModelClipSet(listOf(walk, idle, swing))

        check(set.findExact("walk_cycle") === walk)
        check(set.findExact("missing") == null)
        check(set.findFirstMatching(listOf("sprint", "walk"), fallbackToFirst = false) === walk)
        check(set.findFirstMatching(listOf("dance"), fallbackToFirst = false) == null)
        check(set.findFirstMatching(listOf("dance"), fallbackToFirst = true) === walk)
    }

    test("R2 ModelAssetManager hot-reload, in-flight stale drop, Handle auto-swap, and RefCount zeroing") {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val prevFactory = ModelInstance.Factory.impl
        ModelInstance.Factory.impl = object : ModelInstance.Factory {
            override fun of(scene: RenderScene): ModelInstance = SyntheticModelInstance(scene as SyntheticScene)
        }
        try {
            val registry = DefaultModelDescriptorRegistry()
            val desc = ModelDescriptor("hero", DummySource("hero.glb"))
            registry.register(desc)

            val loadCalls = AtomicInteger(0)
            val gate1 = CompletableDeferred<Unit>()
            val gate2 = CompletableDeferred<Unit>()
            val gate3 = CompletableDeferred<Unit>()
            val createdScenes = mutableListOf<SyntheticScene>()

            val loader = object : ModelAssetLoader {
                override suspend fun parseSource(source: ModelSource): LoadResult = error("unused")
                override suspend fun loadAsset(
                    descriptor: ModelDescriptor,
                    generation: Long,
                    clipLibraryProvider: ClipLibraryProvider?,
                ): ModelAsset {
                    val call = loadCalls.incrementAndGet()
                    when (call) {
                        1 -> gate1.await()
                        // Simulate a non-cancellable native/GPU upload finishing after invalidate() superseded it.
                        2 -> withContext(NonCancellable) { gate2.await() }
                        3 -> gate3.await()
                    }
                    val root = SyntheticNode(0, "root")
                    val scene = SyntheticScene(root, listOf(root), emptyMap())
                    createdScenes += scene
                    return DefaultModelAsset(descriptor, generation, scene, DefaultRigSkeleton.fromScene(scene), ModelClipSet.EMPTY)
                }
            }

            val manager = DefaultModelAssetManager(registry, loader, dispatcher)
            val handle = ModelInstanceHandle(manager)
            try {
                // Deduplicated concurrent requests while gen 1 is loading.
                check(manager.get("hero") == null)
                check(manager.get("hero") == null)
                check(manager.stateOf("hero") == AssetLoadState.LOADING)
                gate1.complete(Unit)
                waitUntil { manager.stateOf("hero") == AssetLoadState.READY }
                check(loadCalls.get() == 1)

                var rebuildCount = 0
                val pair1 = handle.acquire("hero") { _, _ -> rebuildCount++ }
                check(pair1 != null && pair1.first.generation == 1L && rebuildCount == 1)
                val scene1 = createdScenes[0]
                // Manager holds 1 ref + instance holds 1 ref = 2.
                check(scene1.referenceCount == 2) { "Expected refCount 2, got ${scene1.referenceCount}" }

                // Trigger reload #1 (gen 2), wait until it enters loader, then supersede with reload #2 (gen 3).
                manager.invalidate("hero")
                waitUntil { loadCalls.get() == 2 }
                // Old generation remains visible while reload is in flight (no blink).
                check(manager.get("hero")?.generation == 1L)
                manager.invalidate("hero")
                gate2.complete(Unit) // Stale load #2 finishes -> must be discarded and closed immediately!
                gate3.complete(Unit) // Fresh load #3 finishes -> replaces gen 1!
                waitUntil { manager.get("hero")?.generation == 3L }
                waitUntil { createdScenes.size == 3 && createdScenes.count { it.closed } >= 1 }

                val staleScene = createdScenes.first { it !== scene1 && it !== manager.get("hero")?.scene }
                val activeScene = manager.get("hero")?.scene as SyntheticScene
                // Stale scene was never installed and must already be closed.
                check(staleScene.closed && staleScene.referenceCount == 0)
                // Scene 1 lost manager's ref, still kept alive by handle's old instance (refCount == 1).
                check(!scene1.closed && scene1.referenceCount == 1)

                // Handle refreshes automatically to gen 3 and drops scene 1 -> scene 1 closes cleanly!
                val pair3 = handle.acquire("hero") { _, _ -> rebuildCount++ }
                check(pair3 != null && pair3.first.generation == 3L && rebuildCount == 2)
                check(scene1.closed && scene1.referenceCount == 0) { "Old scene leaked after handle swap" }

                // Pool pruneIf + clear release every handle.
                val pool = ModelInstancePool<String, Int>(manager) { 0 }
                val e1 = pool.getOrCreate("a")
                val e2 = pool.getOrCreate("b")
                check(e1.handle.acquire("hero") != null && e2.handle.acquire("hero") != null)
                // manager(1) + handle(1) + e1(1) + e2(1) = 4
                check(activeScene.referenceCount == 4)
                pool.pruneIf { k, _ -> k == "a" }
                check(pool.size == 1 && activeScene.referenceCount == 3)
                pool.clear()
                check(pool.size == 0 && activeScene.referenceCount == 2)
            } finally {
                handle.close()
                manager.close()
            }
            check(createdScenes.all { it.closed && it.referenceCount == 0 }) {
                "All scenes must close cleanly when manager + handles close"
            }
        } finally {
            ModelInstance.Factory.impl = prevFactory
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    test("R3 AnimationTable priority ordering matches humanoid state machine contract") {
        val table = AnimationTables.defaultHumanoid()
        check(table.select(LocomotionSnapshot(isDeadOrDying = true, isSprinting = true))?.id == "death")
        check(table.select(LocomotionSnapshot(vehicle = VehicleKind.BOAT, isSleeping = true))?.id == "onBoat")
        check(table.select(LocomotionSnapshot(isSleeping = true, hurtTime = 5))?.id == "sleep")
        check(table.select(LocomotionSnapshot(hurtTime = 5, limbSwingAmount = 1f))?.id == "hurt")
        check(table.select(LocomotionSnapshot(onGround = false, isInWater = false))?.id == "jump")
        check(table.select(LocomotionSnapshot(isCrouching = true, limbSwingAmount = 0.2f))?.id == "sneak")
        check(table.select(LocomotionSnapshot(isCrouching = true, limbSwingAmount = 0f))?.id == "sneakIdle")
        check(table.select(LocomotionSnapshot(isSprinting = true, limbSwingAmount = 0.5f))?.id == "sprint")
        check(table.select(LocomotionSnapshot(limbSwingAmount = 0.2f))?.id == "walk")
        check(table.select(LocomotionSnapshot())?.id == "idle")
    }

    test("R3 Flying locomotion loops the exact fly clip and preserves other pose priorities") {
        val flying = LocomotionSnapshot(onGround = false, usesFlyingMovement = true)
        val table = AnimationTables.DEFAULT_HUMANOID
        check(table.select(flying)?.id == "fly")
        check(table.select(flying.copy(isInWater = true, isSwimming = true))?.id == "swim")
        check(table.select(flying.copy(vehicle = VehicleKind.HORSE))?.id == "onHorse")
        check(table.select(flying.copy(isDeadOrDying = true))?.id == "death")
        check(table.select(flying.copy(hurtTime = 5))?.id == "hurt")

        val root = SyntheticNode(0, "root")
        val scene = SyntheticScene(root, listOf(root), emptyMap())
        val skeleton = DefaultRigSkeleton.fromScene(scene)
        val instance = SyntheticModelInstance(scene).also { it.increaseReferenceCount() }
        val pipeline = PosePipelines.humanoid(inertializationHalfLife = 0f)
        val previousFactory = AnimationItemInstance.Factory.impl
        val pending = object : AnimationItemPendingValues {}
        var appliedClip: String? = null
        var loop = false
        AnimationItemInstance.Factory.impl = object : AnimationItemInstance.Factory {
            override fun of(animation: AnimationItem): AnimationItemInstance = object : AnimationItemInstance {
                override fun createState(context: AnimationContext): AnimationState = SimpleAnimationState(context, 1f)

                override fun update(context: AnimationContext, state: AnimationState): AnimationItemPendingValues {
                    loop = (state as SimpleAnimationState).loop
                    return pending
                }

                override fun apply(instance: ModelInstance, pendingValues: AnimationItemPendingValues) {
                    appliedClip = animation.name
                }
            }
        }
        fun checkClips(vararg names: String, verify: (PoseContext, (PoseContext, String, Boolean) -> Unit) -> Unit) {
            val asset = DefaultModelAsset(
                ModelDescriptor("flying", DummySource("flying.glb")),
                generation = 1L,
                scene = scene,
                skeleton = skeleton,
                clips = DefaultModelClipSet(names.map { FakeAnimationItem(it, 1f) }),
            )
            val runtime = PoseRuntimeState()
            val ctx = PoseContext(gameTick = 1L, partialTick = 0f, locomotion = flying)
            try {
                verify(ctx) { frame, expectedClip, expectedLoop ->
                    appliedClip = null
                    check(pipeline.evaluate(asset, instance, runtime, frame).baseClipDriven)
                    check(appliedClip == expectedClip && loop == expectedLoop) {
                        "Expected $expectedClip loop=$expectedLoop, got $appliedClip loop=$loop"
                    }
                }
            } finally {
                asset.close()
            }
        }
        try {
            checkClips("idle", "jump", "butterfly", "fly", "attack") { ctx, expect ->
                expect(ctx.copy(locomotion = flying.copy(onGround = true)), "idle", true)
                expect(ctx.copy(locomotion = flying.copy(usesFlyingMovement = false)), "jump", true)
                expect(ctx, "fly", true)
                expect(ctx.copy(forcedClip = ClipOverrideIntent("attack", LoopMode.PLAY_ONCE)), "attack", false)
                expect(ctx, "fly", true)
                expect(ctx.copy(locomotion = flying.copy(onGround = true)), "idle", true)
            }
            checkClips("idle", "jump", "butterfly") { ctx, expect -> expect(ctx, "jump", true) }
            checkClips("idle") { ctx, expect -> expect(ctx, "idle", true) }
        } finally {
            AnimationItemInstance.Factory.impl = previousFactory
            instance.decreaseReferenceCount()
        }
    }

    test("R3 PosePipeline procedural fallback, diagnostics dedup, state auto-reset, and custom extension layer") {
        val root = SyntheticNode(0, "root")
        val head = SyntheticNode(1, "mixamorig_Head")
        val leftLeg = SyntheticNode(2, "mixamorig_LeftUpLeg")
        val hips = SyntheticNode(3, "mixamorig_Hips")
        root.addChild(hips)
        hips.addChild(head)
        hips.addChild(leftLeg)

        val scene1 = SyntheticScene(root, listOf(root, head, leftLeg, hips), emptyMap())
        val asset1 = DefaultModelAsset(
            ModelDescriptor("cliplezz", DummySource("cliplezz.glb")),
            generation = 1L,
            scene = scene1,
            skeleton = DefaultRigSkeleton.fromScene(scene1),
            clips = ModelClipSet.EMPTY,
        )
        val inst1 = SyntheticModelInstance(scene1)
        val runtime = PoseRuntimeState()

        val executionOrder = mutableListOf<String>()
        val customKey = PoseStateKey<AtomicInteger>("custom_counter")
        val customLayer = object : PoseLayer {
            override val id: String = "custom_expr"
            override val priority: Int = PosePipelines.PRIORITY_EXPRESSION
            override fun apply(
                asset: ModelAsset,
                instance: ModelInstance,
                state: PoseRuntimeState,
                ctx: PoseContext,
                frame: PoseEvalFrame,
            ) {
                executionOrder += id
                state.getOrPut(customKey) { AtomicInteger(0) }.incrementAndGet()
            }
        }

        val pipeline = PosePipelines.humanoid(enableProceduralFallback = true).withLayer(customLayer)
        val noClipWarnings = mutableListOf<String>()
        val diag = object : PoseDiagnostics {
            override fun onModelHasNoClips(requestedName: String, modelId: String) {
                noClipWarnings += "$modelId:$requestedName"
            }
        }
        val ctx = PoseContext(
            gameTick = 10L,
            partialTick = 0.5f,
            locomotion = LocomotionSnapshot(limbSwing = 1.5f, limbSwingAmount = 0.8f),
            headRelativeYawDeg = 20f,
            headPitchDeg = -10f,
            forcedClip = ClipOverrideIntent("dance"),
            diagnostics = diag,
        )

        val res1 = pipeline.evaluate(asset1, inst1, runtime, ctx)
        val res2 = pipeline.evaluate(asset1, inst1, runtime, ctx)
        check(!res1.baseClipDriven && res1.anyPoseWritten) { "Procedural fallback must drive clip-less rig" }
        check(inst1.decomposedWrites.contains(1) && inst1.decomposedWrites.contains(2))
        check(inst1.updateRenderDataCalls == 2)
        // Missing/no-clip diagnostic must be deduplicated across frames.
        check(noClipWarnings == listOf("cliplezz:dance")) { "Expected single dedup warning, got $noClipWarnings" }
        check(runtime.get(customKey)?.get() == 2)

        // Switching to a newer generation automatically clears PoseRuntimeState slots.
        val scene2 = SyntheticScene(root, listOf(root, head, leftLeg, hips), emptyMap())
        val asset2 = DefaultModelAsset(asset1.descriptor, generation = 2L, scene2, asset1.skeleton, ModelClipSet.EMPTY)
        val inst2 = SyntheticModelInstance(scene2)
        pipeline.evaluate(asset2, inst2, runtime, ctx)
        check(runtime.get(customKey)?.get() == 1) { "Runtime state must reset on asset generation change" }
        check(noClipWarnings.size == 2) { "Reset state should report warning once for new generation" }

        asset1.close()
        asset2.close()
    }

    test("R3 DefaultRigSocketResolver resolves anatomical hand grip, legacy fallback, and named sockets") {
        val root = SyntheticNode(0, "root")
        val lShoulder = SyntheticNode(1, "mixamorig_LeftArm")
        val rShoulder = SyntheticNode(2, "mixamorig_RightArm")
        val rElbow = SyntheticNode(3, "mixamorig_RightForeArm")
        val rHand = SyntheticNode(4, "mixamorig_RightHand")
        val lHandOnly = SyntheticNode(5, "mixamorig_LeftHand") // no left forearm -> tests legacy fallback
        val crown = SyntheticNode(6, "CrownSocket")
        root.addChild(lShoulder)
        root.addChild(rShoulder)
        rShoulder.addChild(rElbow)
        rElbow.addChild(rHand)
        lShoulder.addChild(lHandOnly)
        root.addChild(crown)

        val scene = SyntheticScene(root, listOf(root, lShoulder, rShoulder, rElbow, rHand, lHandOnly, crown), emptyMap())
        val asset = DefaultModelAsset(
            ModelDescriptor("socket_test", DummySource("socket_test.glb")),
            1L,
            scene,
            DefaultRigSkeleton.fromScene(scene),
            ModelClipSet.EMPTY,
        )
        val inst = SyntheticModelInstance(scene)
        inst.worldTransforms[1] = Matrix4f().translation(-0.2f, 1.4f, 0f)
        inst.worldTransforms[2] = Matrix4f().translation(0.2f, 1.4f, 0f)
        inst.worldTransforms[3] = Matrix4f().translation(0.25f, 1.1f, 0f)
        inst.worldTransforms[4] = Matrix4f().translation(0.25f, 0.8f, 0.05f)
        inst.worldTransforms[5] = Matrix4f().translation(-0.25f, 0.8f, 0f)
        inst.worldTransforms[6] = Matrix4f().translation(0f, 1.85f, 0f)

        val resolver = DefaultRigSocketResolver()
        val out = SocketTransform()

        check(resolver.resolve(asset, inst, RigSocket.RightHandGrip, out))
        check(out.position.distance(0.25f, 0.8f, 0.05f) < 1e-4f)
        check(abs(out.rotation.lengthSquared() - 1f) < 1e-4f)

        // Left hand lacks elbow -> gracefully uses legacy fallback.
        check(resolver.resolve(asset, inst, RigSocket.LeftHandGrip, out))
        check(out.position.distance(-0.25f, 0.8f, 0f) < 1e-4f)
        check(abs(out.rotation.lengthSquared() - 1f) < 1e-4f)

        // Named node socket.
        check(resolver.resolve(asset, inst, RigSocket.NamedNode("crownsocket"), out))
        check(out.position.distance(0f, 1.85f, 0f) < 1e-4f)
        asset.close()
    }

    // ---- Part B: Real GLB + Headless OpenGL integration tests ----

    val cesiumPath = resolveRepoFile("test-models/CesiumMan.glb")
    val deepseekPath = resolveRepoFile("test-models/deepseek-chan.glb")
    runWithOffscreenGl { glDispatcher ->
        BlazeRodRuntime.register()
        BlazeRod.mainDispatcher = glDispatcher

        val loader = DefaultModelAssetLoader()

        suspendTest("R2+R3 Real GLB load, single-clip idle freeze vs walk, forced clip seek, and RefCount cleanup (CesiumMan)") {
            val registry = DefaultModelDescriptorRegistry()
            registry.register(ModelDescriptor("cesium", FileModelSource(cesiumPath), clipPolicy = ClipBindingPolicy.OwnOnly))
            val manager = DefaultModelAssetManager(registry, loader, glDispatcher)
            val handle = ModelInstanceHandle(manager)
            val runtime = PoseRuntimeState()
            val pipeline = PosePipelines.humanoid(enableProceduralFallback = true)
            val loadedSceneRef: RenderScene
            try {
                manager.preload("cesium")
                waitUntilSuspend { manager.stateOf("cesium") == AssetLoadState.READY }
                val (asset, inst) = requireNotNull(handle.acquire("cesium"))
                loadedSceneRef = asset.scene
                check(asset.clips.size == 1) { "CesiumMan should have 1 clip, got ${asset.clips.size}" }

                // Walk state advances clip.
                val walkRes = pipeline.evaluate(
                    asset, inst, runtime,
                    PoseContext(gameTick = 1L, partialTick = 0f, locomotion = LocomotionSnapshot(limbSwingAmount = 0.5f)),
                )
                check(walkRes.baseClipDriven && !walkRes.overlaysSuppressed)

                // Idle state on single-clip rig still resolves gracefully.
                val idleRes = pipeline.evaluate(
                    asset, inst, runtime,
                    PoseContext(gameTick = 5L, partialTick = 0f, locomotion = LocomotionSnapshot(limbSwingAmount = 0f)),
                )
                check(idleRes.baseClipDriven)

                // Forced clip by exact name suppresses overlays.
                val clipName = asset.clips.names.firstOrNull() ?: ""
                if (clipName.isNotEmpty()) {
                    val forcedRes = pipeline.evaluate(
                        asset, inst, runtime,
                        PoseContext(
                            gameTick = 10L,
                            partialTick = 0f,
                            forcedClip = ClipOverrideIntent(clipName, LoopMode.PLAY_ONCE, phase = 0.25f, epoch = 1),
                        ),
                    )
                    check(forcedRes.baseClipDriven && forcedRes.overlaysSuppressed)
                }
            } finally {
                handle.close()
                manager.close()
            }
            check(loadedSceneRef.closed && loadedSceneRef.referenceCount == 0) {
                "CesiumMan RenderScene must close cleanly after handle + manager close"
            }
        }

        suspendTest("R2+R3 Real clip-less GLB procedural fallback and ExplicitSource policy (deepseek-chan)") {
            val asset = loader.loadAsset(
                ModelDescriptor("deepseek", FileModelSource(deepseekPath), clipPolicy = ClipBindingPolicy.OwnOnly),
                generation = 1L,
            )
            val inst = ModelInstance.Factory.of(asset.scene).also { it.increaseReferenceCount() }
            try {
                check(asset.clips.isEmpty)
                val runtime = PoseRuntimeState()
                val pipeline = PosePipelines.humanoid(enableProceduralFallback = true)
                val res = pipeline.evaluate(
                    asset, inst, runtime,
                    PoseContext(gameTick = 2L, partialTick = 0.25f, locomotion = LocomotionSnapshot(limbSwing = 1f, limbSwingAmount = 0.6f)),
                )
                check(!res.baseClipDriven)

                // ArmMaskPoseLayer + FirstPersonArmPlacement smoke test on optional arms.glb if present.
                val armsPath = findOptionalRepoFile("run/models/arms.glb")
                if (armsPath != null) {
                    val armsAsset = loader.loadAsset(
                        ModelDescriptor("arms", FileModelSource(armsPath), clipPolicy = ClipBindingPolicy.OwnOnly),
                    )
                    val armsInst = ModelInstance.Factory.of(armsAsset.scene).also { it.increaseReferenceCount() }
                    try {
                        check(ArmMaskPoseLayer.canMask(armsAsset, HandSide.RIGHT))
                        val fpPipeline = PosePipelines.firstPersonArm(
                            PosePipelines.humanoid(enableProceduralFallback = true),
                            HandSide.RIGHT,
                        )
                        val fpRuntime = PoseRuntimeState()
                        fpPipeline.evaluate(armsAsset, armsInst, fpRuntime, PoseContext(gameTick = 1L, partialTick = 0f))
                        val placement = Matrix4f()
                        check(FirstPersonArmPlacement.compute(armsAsset, armsInst, HandSide.RIGHT, FirstPersonArmConfig(), placement))
                        check(placement.isFinite) { "First-person arm matrix must be finite" }
                    } finally {
                        armsInst.decreaseReferenceCount()
                        armsAsset.close()
                    }
                }
            } finally {
                inst.decreaseReferenceCount()
                asset.close()
            }
            check(asset.scene.closed && asset.scene.referenceCount == 0)
        }

        suspendTest("R3 Paused forced-clip switch jumps immediately without inertialization lag (ai_kemei if present)") {
            val kemeiPath = findOptionalRepoFile("run/models/ai_pack/ai_kemei.glb")
            if (kemeiPath != null) {
                val asset = loader.loadAsset(
                    ModelDescriptor("ai_kemei", FileModelSource(kemeiPath), clipPolicy = ClipBindingPolicy.OwnOnly),
                )
                val instA = ModelInstance.Factory.of(asset.scene).also { it.increaseReferenceCount() }
                val instB = ModelInstance.Factory.of(asset.scene).also { it.increaseReferenceCount() }
                try {
                    val pipeline = PosePipelines.humanoid(enableProceduralFallback = false)
                    val headIdx = requireNotNull(asset.skeleton.nodeIndexOf(HumanoidTag.HEAD))
                    // Reference: directly evaluate sitting_idle on a fresh instance (no prior clip)
                    val freshRuntime = PoseRuntimeState()
                    pipeline.evaluate(
                        asset, instA, freshRuntime,
                        PoseContext(
                            gameTick = 1L, partialTick = 0f, clockPaused = true,
                            forcedClip = ClipOverrideIntent("sitting_idle", LoopMode.LOOP, phase = 0.5f, epoch = 1),
                        ),
                    )
                    val expectedHead = Matrix4f().also { instA.copyNodeWorldTransform(headIdx, it) }.getTranslation(Vector3f())

                    // Subject: evaluate waving first, then switch while clockPaused=true to sitting_idle
                    val switchRuntime = PoseRuntimeState()
                    pipeline.evaluate(
                        asset, instB, switchRuntime,
                        PoseContext(
                            gameTick = 1L, partialTick = 0f, clockPaused = true,
                            forcedClip = ClipOverrideIntent("waving", LoopMode.LOOP, phase = 0.42f, epoch = 1),
                        ),
                    )
                    pipeline.evaluate(
                        asset, instB, switchRuntime,
                        PoseContext(
                            gameTick = 2L, partialTick = 0f, clockPaused = true,
                            forcedClip = ClipOverrideIntent("sitting_idle", LoopMode.LOOP, phase = 0.5f, epoch = 2),
                        ),
                    )
                    val actualHead = Matrix4f().also { instB.copyNodeWorldTransform(headIdx, it) }.getTranslation(Vector3f())
                    val dist = expectedHead.distance(actualHead)
                    check(dist < 1e-3f) {
                        "Paused clip switch lagged behind target pose: expectedHead=$expectedHead actualHead=$actualHead dist=$dist"
                    }
                } finally {
                    instA.decreaseReferenceCount()
                    instB.decreaseReferenceCount()
                    asset.close()
                }
                check(asset.scene.closed && asset.scene.referenceCount == 0)
            }
        }
    }

    println("asset & pose self-tests: $passed run, 0 failed")
}

private fun waitUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate()) {
        check(System.currentTimeMillis() < deadline) { "Timed out waiting for async condition" }
        Thread.sleep(5)
    }
}

private suspend fun waitUntilSuspend(timeoutMs: Long = 10000L, predicate: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!predicate()) {
        check(System.currentTimeMillis() < deadline) { "Timed out waiting for async condition" }
        delay(5)
    }
}

private fun resolveRepoFile(relative: String): Path {
    val candidates = listOf(Path.of(relative), Path.of("..").resolve(relative))
    return candidates.firstOrNull { Files.isRegularFile(it) }
        ?: error("Required test asset not found: $relative")
}

private fun findOptionalRepoFile(relative: String): Path? {
    val candidates = listOf(Path.of(relative), Path.of("..").resolve(relative))
    return candidates.firstOrNull { Files.isRegularFile(it) }
}

private fun runWithOffscreenGl(block: suspend (CoroutineDispatcher) -> Unit) {
    val glExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "asset-pose-selftest-gl").apply { isDaemon = true }
    }
    val glDispatcher = glExecutor.asCoroutineDispatcher()
    try {
        runBlocking(glDispatcher) {
            GLFWErrorCallback.createPrint(System.err).set()
            check(GLFW.glfwInit()) { "glfwInit failed" }
            var window = MemoryUtil.NULL
            try {
                GLFW.glfwDefaultWindowHints()
                GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
                GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4)
                GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3)
                GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE)
                window = GLFW.glfwCreateWindow(64, 64, "asset-pose-selftest", MemoryUtil.NULL, MemoryUtil.NULL)
                check(window != MemoryUtil.NULL) { "glfwCreateWindow failed" }
                GLFW.glfwMakeContextCurrent(window)
                GL.createCapabilities()
                Gl.init()
                block(glDispatcher)
            } finally {
                if (window != MemoryUtil.NULL) {
                    Callbacks.glfwFreeCallbacks(window)
                    GLFW.glfwDestroyWindow(window)
                }
                GLFW.glfwTerminate()
                GLFW.glfwSetErrorCallback(null)?.free()
            }
        }
    } finally {
        glDispatcher.close()
        glExecutor.shutdownNow()
    }
}

// ---- Pure test doubles ----

private class DummySource(override val debugName: String) : ModelSource {
    override val extension: String = "glb"
    override fun readHeader(maxBytes: Int): ByteArray = ByteArray(0)
    override fun loadWith(loader: ModelFileLoader): LoadResult = error("unused")
}

private class FakeAnimationItem(
    override val name: String?,
    override val duration: Float?,
    override val channelCount: Int = 1,
) : AnimationItem

private class SyntheticNode(
    override val nodeIndex: Int,
    override val nodeName: String?,
    override val humanoidTags: List<HumanoidTag> = emptyList(),
) : RenderNode {
    override val absoluteTransform: NodeTransformView? = null
    override var parent: RenderNode? = null
        private set
    private val _children = mutableListOf<SyntheticNode>()
    override val children: List<RenderNode>
        get() = _children
    override val nodeId: NodeId? = null
    override val referenceCount: Int = 1
    override val closed: Boolean = false
    override fun increaseReferenceCount() {}
    override fun decreaseReferenceCount() {}

    fun addChild(child: SyntheticNode) {
        child.parent = this
        _children += child
    }
}

private class SyntheticScene(
    override val rootNode: RenderNode,
    override val nodes: List<RenderNode>,
    override val humanoidTagMap: Map<HumanoidTag, RenderNode>,
) : RenderScene {
    override val expressions: List<RenderExpression> = emptyList()
    override val expressionGroups: List<RenderExpressionGroup> = emptyList()
    override val cameras: List<Camera> = emptyList()
    override val nodeIdMap: Map<NodeId, RenderNode> = emptyMap()
    override val nodeNameMap: Map<String, RenderNode> =
        nodes.mapNotNull { n -> n.nodeName?.let { it to n } }.toMap()
    override val renderTransform: NodeTransform? = null
    override val attachments: Map<Class<*>, Any> = emptyMap()

    private val refs = AtomicInteger(0)
    override val referenceCount: Int
        get() = refs.get()
    override var closed: Boolean = false
        private set

    override fun increaseReferenceCount() {
        check(!closed) { "Scene already closed" }
        refs.incrementAndGet()
    }

    override fun decreaseReferenceCount() {
        check(!closed) { "Scene already closed" }
        if (refs.decrementAndGet() == 0) {
            closed = true
        }
    }
}

private class SyntheticModelInstance(
    override val scene: SyntheticScene,
) : ModelInstance {
    override var lodDistance: Float = 0f
    private val refs = AtomicInteger(0)
    override val referenceCount: Int get() = refs.get()
    override var closed: Boolean = false
        private set

    val decomposedWrites = mutableSetOf<Int>()
    val worldTransforms = HashMap<Int, Matrix4f>()
    var updateRenderDataCalls = 0

    init {
        scene.increaseReferenceCount()
    }

    override fun increaseReferenceCount() {
        check(!closed) { "Instance already closed" }
        refs.incrementAndGet()
    }

    override fun decreaseReferenceCount() {
        check(!closed) { "Instance already closed" }
        if (refs.decrementAndGet() == 0) {
            closed = true
            scene.decreaseReferenceCount()
        }
    }

    override fun clearTransform() {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, matrix: Matrix4f) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: Consumer<NodeTransform.Matrix>) {}
    override fun setTransformMatrix(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Matrix.() -> Unit) {}
    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, decomposed: NodeTransformView.Decomposed) {
        decomposedWrites += nodeIndex
    }

    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, updater: Consumer<NodeTransform.Decomposed>) {
        decomposedWrites += nodeIndex
        updater.accept(NodeTransform.Decomposed())
    }

    override fun setTransformDecomposed(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Decomposed.() -> Unit) {
        decomposedWrites += nodeIndex
        NodeTransform.Decomposed().updater()
    }

    override fun setTransformBedrock(nodeIndex: Int, transformId: TransformId, updater: NodeTransform.Bedrock.() -> Unit) {}
    override fun setGroupWeight(morphedPrimitiveIndex: Int, targetGroupIndex: Int, weight: Float) {}

    override fun copyNodeWorldTransform(nodeIndex: Int, dest: Matrix4f) {
        dest.set(worldTransforms[nodeIndex] ?: Matrix4f())
    }

    override fun getCameraTransform(index: Int): CameraTransform? = null

    override fun updateRenderData(time: Float) {
        updateRenderDataCalls++
    }

    override fun createRenderTask(
        modelMatrix: Matrix4fc,
        light: Int,
        overlay: Int,
        tint: RgbaColor,
        materialMode: Int,
    ): RenderTask = object : RenderTask {
        override fun release() {}
    }
}
