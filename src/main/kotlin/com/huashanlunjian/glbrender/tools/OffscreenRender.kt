package com.huashanlunjian.glbrender.tools

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexSorting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.joml.Vector4f
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import org.lwjgl.opengl.GL43
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.gl.Gl
import top.fifthlight.blazerod.gl.GlFramebuffers
import com.huashanlunjian.glbrender.render.RenderSystemFrameContext
import com.huashanlunjian.glbrender.client.FirstPersonArm
import com.huashanlunjian.glbrender.tools.editor.GlbPicker
import top.fifthlight.blazerod.gl.GpuTexture
import top.fifthlight.blazerod.gl.TextureFormat
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.loader.LoadContext
import top.fifthlight.blazerod.model.loader.ModelFileLoader
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.loader.ModelLoader
import top.fifthlight.blazerod.render.api.render.RendererTypeHolder
import top.fifthlight.blazerod.render.api.render.GlbRenderTarget
import top.fifthlight.blazerod.render.api.render.drawScene
import top.fifthlight.blazerod.render.api.resource.MaterialMode
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.runtime.animation.AnimationChannelItem
import top.fifthlight.blazerod.render.runtime.animation.ClipRetarget
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemImpl
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemInstanceImpl
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemPendingValuesImpl
import top.fifthlight.blazerod.render.runtime.animation.InertializationAnimationItemInstance
import top.fifthlight.blazerod.render.runtime.animation.InertializationAnimationItemPendingValues
import top.fifthlight.blazerod.render.common.BlazeRod
import top.fifthlight.blazerod.render.runtime.BlazeRodRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.ServiceLoader
import java.util.concurrent.Executors
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Draws a GLB into an offscreen framebuffer with the ported renderer and writes a PNG, without starting
 * Minecraft, so a renderer bug is never confused with a game-integration bug.
 * Usage: gradlew offscreenRender -Pglb=test-models/deepseek-chan.glb
 */
fun main(args: Array<String>) {
    val modelPath = Path.of(args[0])
    val outputPath = Path.of(args.getOrNull(1) ?: "build/offscreen-render.png")
    val clipName = args.getOrNull(2)
    val clipTime = args.getOrNull(3)?.toFloatOrNull() ?: 0f
    // Optional clip library: sample the clip from this GLB instead of the drawn one. Channels bind by node
    // name, so a rig that carries the standard Mixamo names can be driven by another rig's clips.
    val clipSourcePath = args.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    // Optional first-person-hand probe: "right"/"left" masks everything but that arm and draws it through the
    // same view-space placement the game's hand slot uses, so the framing can be checked without Minecraft.
    val armMask = args.getOrNull(6)?.takeIf { it.isNotBlank() }?.lowercase()
    // Optional uniform model scale, for rigs exported without their source unit conversion (MMD via Blender).
    val modelScale = args.getOrNull(7)?.toFloatOrNull() ?: 1f
    // Optional material-mode probe: "vanilla" or "unlit" draws PBR primitives with that fallback material,
    // "bone" draws the editor's bone-region overlay on top of the normal render.
    val materialMode = when (args.getOrNull(4)?.lowercase()) {
        "vanilla" -> MaterialMode.VANILLA
        "unlit" -> MaterialMode.UNLIT
        "bone" -> MaterialMode.BONE_REGION
        else -> MaterialMode.DEFAULT
    }
    val size = 512

    GLFWErrorCallback.createPrint(System.err).set()
    check(GLFW.glfwInit()) { "glfwInit failed" }
    GLFW.glfwDefaultWindowHints()
    GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
    GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE)
    GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE)
    val window = GLFW.glfwCreateWindow(size, size, "glbrender offscreen test", MemoryUtil.NULL, MemoryUtil.NULL)
    check(window != MemoryUtil.NULL) { "glfwCreateWindow failed" }

    BlazeRodRuntime.register()
    // A GL context is current on exactly one thread, and the loader pins its GPU stage to
    // BlazeRod.mainDispatcher, so that dispatcher has to be the thread holding this context. In the game
    // the same role is played by the render thread.
    val glExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable).apply { name = "gl" }
    }
    val glDispatcher = glExecutor.asCoroutineDispatcher()
    BlazeRod.mainDispatcher = glDispatcher

    try {
        runBlocking {
            CoroutineScope(glDispatcher).async {
                render(window, modelPath, outputPath, size, clipName, clipTime, materialMode, clipSourcePath, armMask, modelScale)
            }.await()
        }
    } finally {
        glExecutor.shutdown()
        Callbacks.glfwFreeCallbacks(window)
        GLFW.glfwDestroyWindow(window)
        GLFW.glfwTerminate()
        GLFW.glfwSetErrorCallback(null)?.free()
    }
}

private suspend fun render(
    window: Long,
    modelPath: Path,
    outputPath: Path,
    size: Int,
    clipName: String?,
    clipTime: Float,
    materialMode: Int,
    clipSourcePath: Path?,
    armMask: String?,
    modelScale: Float,
) = coroutineScope {
    GLFW.glfwMakeContextCurrent(window)
    GL.createCapabilities()
    // The renderer reads its matrices through RenderSystem, which insists on being used from the render
    // thread; this thread is that one here, exactly like the render thread is in the game.
    RenderSystem.initRenderThread()
    GL11.glEnable(GL43.GL_DEBUG_OUTPUT)
    GL11.glEnable(GL43.GL_DEBUG_OUTPUT_SYNCHRONOUS)
    GL43.glDebugMessageCallback({ source, type, _, severity, length, message, _ ->
        if (severity != GL43.GL_DEBUG_SEVERITY_NOTIFICATION) {
            println(
                "gl debug    = src=0x${source.toString(16)} type=0x${type.toString(16)} " +
                        MemoryUtil.memUTF8(message, length.toInt())
            )
        }
    }, MemoryUtil.NULL)

    val fileLoader = ServiceLoader.load(ModelFileLoader::class.java).toList()
        .firstOrNull { modelPath.extension.lowercase() in it.extensions.keys }
        ?: error("No ModelFileLoader for ${modelPath.extension}")
    val header = ByteBuffer.wrap(modelPath.inputStream().use { it.readNBytes(fileLoader.probeLength ?: 4) })
        .order(ByteOrder.LITTLE_ENDIAN)
    check(fileLoader.probe(header)) { "${fileLoader.javaClass.simpleName} rejected $modelPath" }
    val loadResult = fileLoader.load(modelPath, LoadContext.File(modelPath.parent))
    val model = loadResult.model ?: error("Loader returned no model")

    val scene = ModelLoader.Factory.create().loadModel(model) ?: error("Model loaded into no scene")
    println("model       = ${modelPath.fileName}")
    println("nodes       = ${scene.nodes.size}")

    val instance = ModelInstance.Factory.of(scene)
    // Same forcing as the editor: fill the skin buffer up front so the draw and the picker see the
    // joint-space bind pose instead of raw vertex positions.
    instance.clearTransform()
    instance.updateRenderData(0f)

    fun boneY(name: String, tag: HumanoidTag? = null): String {
        val index = scene.nodeNameMap.entries.firstOrNull { it.key.equals(name, true) }?.value?.nodeIndex
            ?: tag?.let { scene.humanoidTagMap[it]?.nodeIndex } ?: return "?"
        val m = Matrix4f()
        instance.copyNodeWorldTransform(index, m)
        return "%.3f".format(m.getTranslation(Vector3f()).y)
    }
    println(
        "bind pose   = hipsY=${boneY("mixamorig_Hips", HumanoidTag.HIPS)} " +
            "headY=${boneY("mixamorig_Head", HumanoidTag.HEAD)} " +
            "toeY=${boneY("mixamorig_LeftToeBase", HumanoidTag.LEFT_TOES)}"
    )

    // Clips for the switch probe and the optional preview: the model's own animations, or its clip library.
    val clipLibrary: Pair<List<Animation>, Scene?> = if (clipSourcePath == null) {
        (loadResult.animations ?: emptyList()) to
            (loadResult.model?.defaultScene ?: loadResult.model?.scenes?.firstOrNull())
    } else {
        val sourceLoader = ServiceLoader.load(ModelFileLoader::class.java).toList()
            .firstOrNull { clipSourcePath.extension.lowercase() in it.extensions.keys }
            ?: error("No ModelFileLoader for ${clipSourcePath.extension}")
        val source = sourceLoader.load(clipSourcePath, LoadContext.File(clipSourcePath.parent))
        println("clip source = ${clipSourcePath.fileName} (${source.animations?.size ?: 0} clips)")
        (source.animations ?: emptyList()) to
            (source.model?.defaultScene ?: source.model?.scenes?.firstOrNull())
    }

    // Probe clips first, on throwaway instances of its own: the render below releases its task, which can
    // drop the scene refcount to zero and close it, and a closed scene cannot back new instances.
    probeAnimations(scene, loadResult.animations ?: emptyList())
    probeInertialization(scene, loadResult.animations ?: emptyList())
    probeClipSwitch(scene, clipLibrary.first, clipLibrary.second)

    // Optional single-clip preview: draws the rig in one clip at a fixed time, so an in-game pose can be
    // reproduced without Minecraft (and without the NPC animator/state machine in the way).
    if (!clipName.isNullOrEmpty()) {
        val (animations, sourceScene) = clipLibrary
        val animation = animations.firstOrNull {
            it.name?.equals(clipName, ignoreCase = true) == true
        } ?: error("No clip named $clipName")
        val item = ClipRetarget.bind(scene, animation, sourceScene ?: error("Clip source has no model"))
        println("clip binding= ${item.channels.size}/${animation.channels.size} channels resolved")
        val itemInstance = AnimationItemInstance.Factory.of(item)
        val context = TimedAnimationContext()
        val state = itemInstance.createState(context)
        context.tick = (clipTime * 20f).toLong()
        state.updateTime(context)

        itemInstance.apply(instance, itemInstance.update(context, state))
        instance.updateRenderData(0f)
        println(
            "clip        = ${animation.name} @ ${clipTime}s " +
                "hipsY=${boneY("mixamorig_Hips", HumanoidTag.HIPS)} " +
                "headY=${boneY("mixamorig_Head", HumanoidTag.HEAD)} " +
                "toeY=${boneY("mixamorig_LeftToeBase", HumanoidTag.LEFT_TOES)}"
        )
    }

    val device = Gl.device
    val color = device.createTexture(
        labelGetter = { "offscreen color" },
        usage = GpuTexture.USAGE_RENDER_TARGET,
        format = TextureFormat.RGBA8,
        width = size,
        height = size,
        depth = 1,
        levels = 1,
    )
    val depth = device.createTexture(
        labelGetter = { "offscreen depth" },
        usage = GpuTexture.USAGE_RENDER_TARGET,
        format = TextureFormat.DEPTH24,
        width = size,
        height = size,
        depth = 1,
        levels = 1,
    )

    val colorView = device.createTextureView(color)
    val depthView = device.createTextureView(depth)
    // The renderer opens a pass per primitive against these views, and a pass that asks for no clear
    // expects the target to be cleared already, so the framebuffer is prepared here.
    val framebuffer = GlFramebuffers.framebufferFor(colorView, depthView)
    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer)
    GL11.glViewport(0, 0, size, size)
    GL11.glClearColor(0.1f, 0.1f, 0.15f, 1f)
    GL11.glClearDepth(1.0)
    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)
    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)

    // First-person hand probe: hide everything but one arm and place it exactly as the game's hand slot does.
    // The game cancels the camera rotation for the hand pass, so the modelview is identity here and the
    // placement is the whole transform. Aspect is 16:9 like a typical window, squished into the square target.
    val fpMatrix = Matrix4f()
    var firstPerson = false
    if (armMask != null) {
        val left = armMask == "left"
        if (FirstPersonArm.mask(instance, scene, left)) {
            instance.updateRenderData(0f)
            firstPerson = FirstPersonArm.placement(instance, scene, left, fpMatrix)
        }
        println("fp hand     = mask=$armMask resolved=$firstPerson")
    }

    // A character rig stands at the origin with +y up and is a bit over one and a half meters tall, so
    // the camera looks at it from a few meters away with the whole bind pose inside the frame.
    val cameraProjection = if (firstPerson) {
        Matrix4f().perspective(Math.toRadians(70.0).toFloat(), 16f / 9f, 0.05f, 100f)
    } else {
        Matrix4f().perspective(Math.toRadians(40.0).toFloat(), 1f, 0.05f, 100f)
    }
    val cameraView = if (firstPerson) {
        Matrix4f()
    } else {
        Matrix4f().lookAt(0f, 0.95f, 3.4f, 0f, 0.95f, 0f, 0f, 1f, 0f)
    }
    val modelMatrix = (if (firstPerson) fpMatrix else Matrix4f()).scale(modelScale)
    RenderSystem.setProjectionMatrix(cameraProjection, VertexSorting.DISTANCE_TO_ORIGIN)
    RenderSystem.getModelViewStack().set(cameraView)
    // The camera is a couple of meters away, so keep the fog beyond it or everything renders fogged.
    RenderSystem.setShaderFogColor(0.1f, 0.1f, 0.15f)
    RenderSystem.setShaderFogStart(20f)
    RenderSystem.setShaderFogEnd(40f)
    Gl.frameContext = RenderSystemFrameContext

    // Probe click picking without the editor window: the same CPU skinned ray cast the viewport uses.
    // Names come from the render scene, exactly like the bone tree.
    val picker = GlbPicker(model, scene)
    // Independent check: a joint projected to screen must pick geometry that joint deforms.
    println("bones       = " + scene.nodes.mapNotNull { it.nodeName }.sorted().joinToString())
    val toScreen = Matrix4f(cameraProjection).mul(cameraView)
    for (name in listOf("mixamorig_Head", "mixamorig_Spine", "mixamorig_LeftUpLeg", "mixamorig_LeftLeg", "mixamorig_LeftHand", "mixamorig_RightFoot")) {
        val bone = scene.nodeNameMap.entries.firstOrNull { it.key.equals(name, true) }?.value ?: continue
        val world = Matrix4f().also { instance.copyNodeWorldTransform(bone.nodeIndex, it) }
        val clip = Vector4f(world.getTranslation(Vector3f()), 1f).mul(toScreen)
        if (clip.w <= 0f) continue
        val px = (clip.x / clip.w + 1f) * 0.5f * size
        val py = (1f - clip.y / clip.w) * 0.5f * size
        val hit = picker.pick(instance, cameraProjection, cameraView, px, py, size)
        val picked = hit?.let { scene.nodes[it.nodeIndex].nodeName ?: "node ${it.nodeIndex}" } ?: "miss"
        println("pick bone   = %-18s (%3d,%3d) -> %s".format(name, px.toInt(), py.toInt(), picked))
    }

    val renderer = RendererTypeHolder.vertexShaderTransform.create()
    if (materialMode == MaterialMode.BONE_REGION) {
        // The editor always layers bone regions over the shaded model, so draw both passes here too;
        // a bone-only render would come out as washed colours on the background. The first task release
        // would drop the instance to zero and close it, so hold a reference across both draws.
        instance.increaseReferenceCount()
        renderer.drawScene(
            instance,
            GlbRenderTarget(colorView, depthView),
            modelMatrix,
            FULL_BRIGHT,
        )
    }
    renderer.drawScene(
        instance,
        GlbRenderTarget(colorView, depthView),
        modelMatrix,
        FULL_BRIGHT,
        materialMode = materialMode,
    )
    GL11.glFinish()

    val pixels = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder())
    val depths = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder())
    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer)
    GL11.glReadPixels(0, 0, size, size, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depths)
    GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels)
    Gl.checkError("read pixels")
    pixels.rewind()
    depths.rewind()

    // Picking alignment: the CPU ray hit must land on the surface the GPU actually drew. Compares the
    // CPU hit depth with the depth buffer at a grid of pixels.
    run {
        val viewProj = Matrix4f(cameraProjection).mul(cameraView)
        val inverse = Matrix4f(viewProj).invert()
        var compared = 0
        var matched = 0
        var cpuOnly = 0
        var gpuOnly = 0
        var worst = 0f
        for (py in 0 until size step 16) {
            for (px in 0 until size step 16) {
                val gpuDepth = depths.getFloat(((size - 1 - py) * size + px) * 4)
                val hit = picker.pick(instance, cameraProjection, cameraView, px + 0.5f, py + 0.5f, size)
                val drawnHere = gpuDepth < 1f
                if (drawnHere && hit == null) gpuOnly++
                if (!drawnHere && hit != null) cpuOnly++
                if (drawnHere && hit != null) {
                    val ndcX = 2f * (px + 0.5f) / size - 1f
                    val ndcY = 1f - 2f * (py + 0.5f) / size
                    val near = Vector4f(ndcX, ndcY, -1f, 1f).mul(inverse).let { Vector3f(it.x / it.w, it.y / it.w, it.z / it.w) }
                    val far = Vector4f(ndcX, ndcY, 1f, 1f).mul(inverse).let { Vector3f(it.x / it.w, it.y / it.w, it.z / it.w) }
                    val dir = Vector3f(far).sub(near).normalize()
                    val point = Vector3f(near).add(dir.mul(hit.distance))
                    val clip = Vector4f(point, 1f).mul(viewProj)
                    val depth = 0.5f * (clip.z / clip.w) + 0.5f
                    val error = kotlin.math.abs(depth - gpuDepth)
                    if (error > worst) worst = error
                    compared++
                    if (error < 0.002f) matched++
                }
            }
        }
        println(
            "depth align = compared=%d matched=%d cpuOnly=%d gpuOnly=%d worstErr=%f"
                .format(compared, matched, cpuOnly, gpuOnly, worst)
        )
    }

    val image = NativeImage(NativeImage.Format.RGBA, size, size, false)
    // glReadPixels starts at the bottom left, PNG at the top left.
    val firstPixel = IntArray(4) { pixels.get(it).toInt() and 0xFF }
    var drawn = 0
    var minX = size
    var maxX = -1
    var minY = size
    var maxY = -1
    for (y in 0 until size) {
        val row = (size - 1 - y) * size * 4
        for (x in 0 until size) {
            val o = row + x * 4
            if ((0 until 3).any { pixels.get(o + it).toInt() and 0xFF != firstPixel[it] }) {
                drawn++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
            image.setPixelRGBA(
                x, y,
                (pixels.get(o).toInt() and 0xFF) or
                        ((pixels.get(o + 1).toInt() and 0xFF) shl 8) or
                        ((pixels.get(o + 2).toInt() and 0xFF) shl 16) or
                        ((pixels.get(o + 3).toInt() and 0xFF) shl 24),
            )
        }
    }
    outputPath.toAbsolutePath().parent?.toFile()?.mkdirs()
    image.writeToFile(outputPath.toFile())
    image.close()

    println("written     = ${outputPath.toAbsolutePath()}")
    println("pixels      = $drawn / ${size * size}")
    println("bbox        = x[$minX,$maxX] y[$minY,$maxY]")
}

/**
 * Exercises the ported transition on the model's first two clips: let the outgoing clip play into its cycle, switch,
 * and check three things a dead transition would fail. Right after the switch the pose must still equal the outgoing
 * pose (otherwise the model pops); a tenth of a second later it must have moved toward the incoming clip but not be
 * there yet (the offset is decaying, not being applied or ignored); by the settle time it must be on the incoming
 * clip. Runs entirely on CPU before the draw, like [probeAnimations].
 */
private fun probeInertialization(scene: RenderScene, animations: List<Animation>) {
    if (animations.size < 2) {
        println("inertialize = skipped (model has ${animations.size} clip(s), needs 2)")
        return
    }
    val clipA = animations[0].name ?: "<unnamed#0>"
    val clipB = animations[1].name ?: "<unnamed#1>"
    val sourceItem = AnimationItem.Factory.load(scene, animations[0]) as AnimationItemImpl
    val targetItem = AnimationItem.Factory.load(scene, animations[1]) as AnimationItemImpl
    val sourceInstance = AnimationItemInstance.Factory.of(sourceItem) as AnimationItemInstanceImpl
    val targetInstance = AnimationItemInstance.Factory.of(targetItem) as AnimationItemInstanceImpl

    fun rotationsOf(item: AnimationItemImpl, pending: AnimationItemPendingValuesImpl): Map<Int, Quaternionf> {
        val result = HashMap<Int, Quaternionf>()
        item.channels.forEachIndexed { i, channel ->
            if (channel is AnimationChannelItem.RotationItem) {
                result[channel.targetNodeIndex] = Quaternionf(pending.pendingValues[i] as Quaternionf)
            }
        }
        return result
    }

    fun angleBetween(a: Quaternionf, b: Quaternionf): Float {
        val dot = kotlin.math.abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w).coerceAtMost(1f)
        return 2f * kotlin.math.acos(dot)
    }

    /** Max rotation difference over channels both maps share, plus how many channels were compared. */
    fun maxAngle(a: Map<Int, Quaternionf>, b: Map<Int, Quaternionf>): Pair<Int, Float> {
        var shared = 0
        var max = 0f
        for ((node, quat) in a) {
            val other = b[node] ?: continue
            shared++
            max = maxOf(max, angleBetween(quat, other))
        }
        return shared to max
    }

    val context = TimedAnimationContext()
    context.tick = 10
    val sourceState = sourceInstance.createState(context)
    // Let the outgoing clip get some phase and motion first, as a mid-walk switch would.
    context.tick = 16
    sourceState.updateTime(context)
    val sourcePose = rotationsOf(sourceItem, sourceInstance.update(context, sourceState) as AnimationItemPendingValuesImpl)

    val targetState = targetInstance.createState(context)
    val halfLife = 0.12f
    val item = InertializationAnimationItemInstance(sourceInstance, targetInstance, halfLife)
    val state = item.createState(context, sourceState, targetState)

    // Returns (elapsed, transition pose, incoming clip's own pose at the same time).
    fun step(tick: Long): Triple<Float, Map<Int, Quaternionf>, Map<Int, Quaternionf>> {
        context.tick = tick
        state.updateTime(context)
        val pure = rotationsOf(
            targetItem,
            targetInstance.update(context, state.targetState) as AnimationItemPendingValuesImpl,
        )
        val pending = item.update(context, state) as InertializationAnimationItemPendingValues
        val blended = rotationsOf(targetItem, pending.targetPending as AnimationItemPendingValuesImpl)
        return Triple(state.elapsedTime, blended, pure)
    }

    val (_, startPose, _) = step(16)
    val (_, midPose, midTarget) = step(18)
    val (settledTime, settledPose, settledTarget) = step(29)

    val (shared, startGap) = maxAngle(startPose, sourcePose)
    val (_, switchGap) = maxAngle(sourcePose, midTarget)
    val (_, midOffset) = maxAngle(midPose, midTarget)
    val (_, settledOffset) = maxAngle(settledPose, settledTarget)

    val verdict = when {
        shared == 0 -> "CHECK (no shared rotation channels)"
        switchGap < 1e-3f -> "static (endpoints identical)"
        startGap > 1e-3f -> "CHECK (pose pops at the switch)"
        midOffset <= 1e-4f || midOffset >= switchGap -> "CHECK (offset not decaying)"
        settledOffset > 0.02f -> "CHECK (offset did not settle)"
        else -> "ok"
    }
    println(
        ("inertialize = $clipA -> $clipB h=%.2fs: channels=$shared switchGap=%.4f startGap=%.5f " +
            "midOffset=%.4f settled(t=%.2f)=%.5f %s").format(
            halfLife,
            switchGap,
            startGap,
            midOffset,
            settledTime,
            settledOffset,
            verdict,
        )
    )
}

/** LightTexture.FULL_BRIGHT, without pulling in the client class. */
private const val FULL_BRIGHT = 15728880

/**
 * Replays the animator's clip switch — play [death] to its fallen pose, `clearTransform()`, then play [idle] — and
 * reports the hips height at each step. The comparison that matters is the last two numbers: a switch that leaves
 * the death clip's root translation behind stands the idle pose sunk into the floor, which is easy to mistake for a
 * bad asset. Runs on CPU before the draw, like the other probes.
 */
private fun probeClipSwitch(scene: RenderScene, animations: List<Animation>, sourceScene: Scene?) {
    val death = animations.firstOrNull { it.name?.equals("death", ignoreCase = true) == true }
    val idle = animations.firstOrNull { it.name?.equals("idle", ignoreCase = true) == true }
    if (death == null || idle == null || sourceScene == null) {
        println("clip switch = skipped (needs death + idle, model has ${animations.size} clip(s))")
        return
    }
    val hips = scene.humanoidTagMap[HumanoidTag.HIPS]?.nodeIndex
    if (hips == null) {
        println("clip switch = skipped (no HIPS humanoid tag)")
        return
    }
    val deathItem = ClipRetarget.bind(scene, death, sourceScene)
    val idleItem = ClipRetarget.bind(scene, idle, sourceScene)

    fun play(item: AnimationItemImpl, instance: ModelInstance, time: Float) {
        val itemInstance = AnimationItemInstance.Factory.of(item)
        val context = TimedAnimationContext()
        val state = itemInstance.createState(context)
        context.tick = (time * 20f).toLong()
        state.updateTime(context)
        itemInstance.apply(instance, itemInstance.update(context, state))
        instance.updateRenderData(0f)
    }

    fun hipsY(instance: ModelInstance): Float {
        val m = Matrix4f()
        instance.copyNodeWorldTransform(hips, m)
        return m.getTranslation(Vector3f()).y
    }

    val idleOnly = ModelInstance.Factory.of(scene)
    idleOnly.clearTransform()
    play(idleItem, idleOnly, 0.5f)
    val standing = hipsY(idleOnly)

    val switched = ModelInstance.Factory.of(scene)
    switched.clearTransform()
    play(deathItem, switched, 3.0f)
    val fallen = hipsY(switched)
    // Exactly what GlbNpcAnimator.animate does when the selected clip changes.
    switched.clearTransform()
    play(idleItem, switched, 0.5f)
    val restored = hipsY(switched)

    val verdict = if (kotlin.math.abs(restored - standing) < 0.01f) {
        "ok"
    } else {
        "CHECK (root translation survives the switch)"
    }
    println(
        "clip switch = hipsY standing=%.3f fallen=%.3f death->idle=%.3f %s".format(
            standing, fallen, restored, verdict,
        )
    )
}

/**
 * Drives every clip across five samples of its duration and reports how much each bone's world matrix
 * changes, so clip playback can be proven on a machine with no player. Each clip is sampled on a pristine
 * instance of its own, so one clip's probe can never inherit what another clip left behind. A clip that
 * resolves no channel target moves nothing, which is the failure this catches.
 */
private fun probeAnimations(scene: RenderScene, animations: List<Animation>) {
    if (animations.isEmpty()) {
        println("anim probe  = no clips (this model uses the procedural-only path)")
        return
    }
    println("anim probe  = ${animations.size} clip(s)")

    val nodeCount = scene.nodes.size
    val samples = 13
    val m = Matrix4f()
    val t = Vector3f()
    val s = Vector3f()
    val q = Quaternionf()

    // A scalar fingerprint that reacts to all three glTF animation paths (translation, scale, rotation);
    // the decomposed world matrix is enough to tell whether an animated bone actually changed.
    fun fingerprint(instance: ModelInstance, index: Int): Float {
        instance.copyNodeWorldTransform(index, m)
        m.getTranslation(t)
        m.getScale(s)
        m.getUnnormalizedRotation(q)
        return kotlin.math.abs(t.x) + kotlin.math.abs(t.y) + kotlin.math.abs(t.z) +
                kotlin.math.abs(s.x) + kotlin.math.abs(s.y) + kotlin.math.abs(s.z) +
                kotlin.math.abs(q.x) + kotlin.math.abs(q.y) + kotlin.math.abs(q.z) + kotlin.math.abs(q.w)
    }

    animations.forEachIndexed { clipIndex, animation ->
        val instance = ModelInstance.Factory.of(scene)
        instance.updateRenderData(0f)
        val baseline = FloatArray(nodeCount) { fingerprint(instance, it) }

        val item = AnimationItem.Factory.load(scene, animation)
        val itemInstance = AnimationItemInstance.Factory.of(item)
        val context = TimedAnimationContext()
        val state = itemInstance.createState(context)

        val duration = animation.duration ?: 2f
        val ticksPerSample = (duration * 20f / samples).toInt().coerceAtLeast(1)

        val moved = FloatArray(nodeCount)
        for (sample in 0 until samples) {
            context.tick = (sample * ticksPerSample).toLong()
            state.updateTime(context)
            itemInstance.apply(instance, itemInstance.update(context, state))
            instance.updateRenderData(0f)
            for (i in 0 until nodeCount) {
                val delta = kotlin.math.abs(fingerprint(instance, i) - baseline[i])
                if (delta > moved[i]) moved[i] = delta
            }
        }

        val movedNodes = (0 until nodeCount).count { moved[it] > 1e-4f }
        val maxDelta = moved.maxOrNull() ?: 0f
        val impl = item as AnimationItemImpl
        val resolved = impl.channels.size
        if (movedNodes == 0 && resolved > 0) {
            // dump the resolved target bone's live world scale/translation so a flat clip can be told apart
            // from a channel that silently failed to apply
            fun Float.f3() = "%.2f".format(this)
            val targets = impl.channels.mapNotNull { it.targetNodeIndex }
            val diag = targets.joinToString { idx ->
                instance.copyNodeWorldTransform(idx, m)
                m.getTranslation(t); m.getScale(s)
                "node$idx t=(${t.x.f3()},${t.y.f3()},${t.z.f3()}) s=(${s.x.f3()},${s.y.f3()},${s.z.f3()})"
            }
            println("      diag clip[$clipIndex] targets=[$diag] baselineTop=%.3f".format(baseline.maxOrNull() ?: 0f))
        }
        val verdict = when {
            resolved == 0 -> "NOT RESOLVED"
            movedNodes == 0 -> "resolved but static"
            else -> "ok"
        }
        println(
            "  clip[$clipIndex] ${animation.name ?: "<unnamed>"}: " +
                    "channels=${animation.channels.size} resolved=$resolved movedNodes=$movedNodes " +
                    "maxDelta=%.4f %s".format(maxDelta, verdict)
        )
    }
}
