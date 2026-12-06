package com.huashanlunjian.glbrender.tools

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import top.fifthlight.blazerod.model.animation.SimpleAnimationState
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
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
    // id/name/humanoid tag through ClipRetarget, so another rig's clips use the real retarget solver.
    val clipSourcePath = args.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    // Optional first-person-hand probe: "right"/"left" masks everything but that arm and draws it through the
    // same view-space placement the game's hand slot uses, so the framing can be checked without Minecraft.
    val armMask = args.getOrNull(6)?.takeIf { it.isNotBlank() }?.lowercase()
    // Empty scale/yaw slots retain legacy defaults, but a nonempty slot is an explicit override.
    val scaleArgument = args.getOrNull(7)?.takeIf { it.isNotBlank() }
    val yawArgument = args.getOrNull(8)?.takeIf { it.isNotBlank() }
    val auditPath = args.getOrNull(9)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    val modelConfigPath = args.getOrNull(10)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    val actorProfilePath = args.getOrNull(11)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    require(modelConfigPath == null || (scaleArgument == null && yawArgument == null)) {
        "-PmodelConfig conflicts with explicit scale/yaw (positional slots 7/8); omit both overrides"
    }
    val modelConfig = modelConfigPath?.let(::readModelConfig)
    val actorProfile = actorProfilePath?.let(::readActorProfile)
    val modelScale = modelConfig?.scale ?: scaleArgument?.toFloatOrNull() ?: 1f
    val modelYaw = modelConfig?.yaw ?: yawArgument?.toFloatOrNull() ?: 0f
    val groundOffsetY = modelConfig?.groundOffsetY ?: 0f
    require(modelConfig == null || armMask == null) { "-PmodelConfig does not support first-person arm placement" }
    require(actorProfile == null || auditPath != null) { "-PactorProfile requires -Paudit sampling" }
    check(!Files.exists(outputPath)) { "Refusing to overwrite PNG: $outputPath; choose a new -Pout" }
    val auditClips: Map<String, Path> = if (auditPath == null) emptyMap() else {
        check(!Files.exists(auditPath)) { "Refusing to overwrite audit: $auditPath" }
        require(auditPath.toAbsolutePath().normalize() != outputPath.toAbsolutePath().normalize()) { "Audit and PNG paths must differ" }
        require(!clipName.isNullOrBlank()) { "-Paudit requires -Pclip" }
        require(armMask == null) { "-Paudit does not support first-person arm placement" }
        val names = if (',' in clipName) clipName.split(',').map { it.trim() } else listOf(clipName)
        require(names.all { it.isNotBlank() }) { "-Pclip names must be nonempty" }
        require(names.map { it.lowercase() }.distinct().size == names.size) { "-Pclip names must be unique (case-insensitive)" }
        val stem = auditPath.fileName.toString().substringBeforeLast('.')
        val reports = names.associateWith { name ->
            if (names.size == 1) auditPath else {
                val safeName = name.replace(Regex("[^A-Za-z0-9_-]"), "_")
                auditPath.resolveSibling("$stem--$safeName.json")
            }
        }
        require(reports.values.map { it.toAbsolutePath().normalize() }.distinct().size == names.size) {
            "-Pclip names produce colliding safe audit filenames"
        }
        reports.values.forEach { path ->
            check(!Files.exists(path)) { "Refusing to overwrite audit: $path" }
            require(path.toAbsolutePath().normalize() != outputPath.toAbsolutePath().normalize()) { "Audit and PNG paths must differ" }
        }
        reports
    }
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
    var auditSourcePath = clipSourcePath ?: modelPath

    try {
        runBlocking {
            CoroutineScope(glDispatcher).async {
                render(window, modelPath, outputPath, size, auditClips.keys.firstOrNull() ?: clipName,
                    clipTime, materialMode, clipSourcePath, armMask, modelScale, modelYaw, groundOffsetY,
                    modelConfig, actorProfile, auditClips) { auditSourcePath = it }
            }.await()
        }
    } catch (failure: Exception) {
        // Loading can fail before sampling; fill only missing reports, never replace per-clip diagnostics.
        auditClips.forEach { (name, path) ->
            try {
                writeAuditFailure(path, modelPath, auditSourcePath, name, failure,
                    modelConfig, actorProfile, modelScale, modelYaw, groundOffsetY)
            } catch (reportFailure: Exception) {
                failure.addSuppressed(reportFailure)
            }
        }
        throw failure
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
    modelYaw: Float,
    groundOffsetY: Float,
    modelConfig: AuditModelConfig?,
    actorProfile: AuditActorProfile?,
    auditClips: Map<String, Path>,
    onClipSourceSelected: (Path) -> Unit,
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

    // NPC selection is all-own-first, not per-name fallback. Explicit -Pclips is a deliberate override.
    val ownSource = model.defaultScene ?: model.scenes.firstOrNull()
    val ownBindable = ownSource?.let { source ->
        (loadResult.animations ?: emptyList()).filter { animation ->
            runCatching { ClipRetarget.bind(scene, animation, source).channels.isNotEmpty() }.getOrDefault(false)
        }
    } ?: emptyList()
    val effectiveSourcePath = clipSourcePath ?: if (ownBindable.isEmpty()) {
        Path.of("run/models/arms.glb").takeIf { Files.isRegularFile(it) }
    } else null
    onClipSourceSelected(effectiveSourcePath ?: modelPath)
    val clipLibrary: Pair<List<Animation>, Scene?> = if (effectiveSourcePath == null) {
        ownBindable to ownSource
    } else {
        val sourceLoader = ServiceLoader.load(ModelFileLoader::class.java).toList()
            .firstOrNull { effectiveSourcePath.extension.lowercase() in it.extensions.keys }
            ?: error("No ModelFileLoader for ${effectiveSourcePath.extension}")
        val source = sourceLoader.load(effectiveSourcePath, LoadContext.File(effectiveSourcePath.parent))
        println("clip source = ${effectiveSourcePath.fileName} (${source.animations?.size ?: 0} clips)")
        (source.animations ?: emptyList()) to
            (source.model?.defaultScene ?: source.model?.scenes?.firstOrNull())
    }

    if (auditClips.isNotEmpty()) {
        val failures = mutableListOf<Exception>()
        auditClips.forEach { (name, path) ->
            try {
                instance.clearTransform()
                instance.updateRenderData(0f)
                auditClip(path, scene, instance, modelPath, effectiveSourcePath ?: modelPath,
                    name, clipLibrary.first, clipLibrary.second, ownBindable, clipSourcePath != null,
                    modelScale, modelYaw, groundOffsetY, modelConfig, actorProfile)
            } catch (failure: Exception) {
                failures.add(failure)
                try {
                    writeAuditFailure(path, modelPath, effectiveSourcePath ?: modelPath, name, failure,
                        modelConfig, actorProfile, modelScale, modelYaw, groundOffsetY)
                } catch (reportFailure: Exception) {
                    failure.addSuppressed(reportFailure)
                }
                System.err.println("audit failed= $name: ${failure.message}")
            }
        }
        if (failures.isNotEmpty()) {
            if (auditClips.size == 1) throw failures.first()
            throw IllegalStateException("${failures.size}/${auditClips.size} clip audits failed; see ${auditClips.values.joinToString()}").apply {
                failures.forEach { addSuppressed(it) }
            }
        }
        instance.clearTransform()
        instance.updateRenderData(0f)
    }

    // Probe clips first, on throwaway instances of its own: the render below releases its task, which can
    // drop the scene refcount to zero and close it, and a closed scene cannot back new instances.
    if (auditClips.isEmpty()) {
        probeAnimations(scene, loadResult.animations ?: emptyList())
        probeInertialization(scene, loadResult.animations ?: emptyList())
        probeClipSwitch(scene, clipLibrary.first, clipLibrary.second)
    }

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
    val modelMatrix = (if (firstPerson) fpMatrix else Matrix4f())
        .mul(modelPlacement(modelScale, modelYaw, groundOffsetY))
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
    // Reserve atomically: neither an existing preview nor a concurrent writer may be overwritten.
    Files.createFile(outputPath)
    image.writeToFile(outputPath.toFile())
    image.close()

    println("written     = ${outputPath.toAbsolutePath()}")
    println("pixels      = $drawn / ${size * size}")
    println("bbox        = x[$minX,$maxX] y[$minY,$maxY]")
}

private data class AuditModelConfig(
    val path: Path,
    val sha256: String,
    val id: String,
    val model: String,
    val scale: Float,
    val yaw: Float,
    val groundOffsetY: Float,
)

private data class AuditProfileBone(val node: Int, val name: String)

private data class AuditActorProfile(
    val path: Path,
    val sha256: String,
    val bones: Map<String, AuditProfileBone>,
)

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private fun sha256(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

private fun readAuditJson(path: Path): Pair<JsonObject, String> {
    val bytes = Files.readAllBytes(path)
    val json = JsonParser.parseString(String(bytes, Charsets.UTF_8))
    require(json.isJsonObject) { "Expected JSON object: $path" }
    return json.asJsonObject to sha256(bytes)
}

private fun JsonObject.requiredString(key: String): String {
    val value = get(key)
    require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isNotBlank()) {
        "Expected nonempty string: $key"
    }
    return value.asString
}

private fun JsonObject.requiredInt(key: String): Int {
    val value = get(key)
    require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "Expected integer: $key" }
    return value.asBigDecimal.intValueExact()
}

private fun JsonObject.optionalFloat(key: String, default: Float): Float {
    val value = get(key) ?: return default
    require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "Expected number: $key" }
    return value.asFloat.also { require(it.isFinite()) { "Expected finite number: $key" } }
}

private fun readModelConfig(path: Path): AuditModelConfig {
    val (json, hash) = readAuditJson(path)
    val scale = json.optionalFloat("scale", 1f)
    require(scale > 0f) { "modelConfig scale must be positive" }
    // model identifies the configured asset; the explicit GLB remains the sampled candidate, not a redirected path.
    return AuditModelConfig(path, hash, json.requiredString("id"), json.requiredString("model"), scale,
        json.optionalFloat("yaw_offset", 0f), json.optionalFloat("ground_offset_y", 0f))
}

private fun readActorProfile(path: Path): AuditActorProfile {
    val (json, hash) = readAuditJson(path)
    require(json.requiredInt("schema_version") == 1) { "Unsupported actorProfile schema_version (expected 1)" }
    val bones = json.get("bones")
    require(bones != null && bones.isJsonObject && bones.asJsonObject.size() > 0) { "actorProfile bones must be a nonempty object" }
    val parsed = bones.asJsonObject.entrySet().associate { (label, value) ->
        require(value.isJsonObject) { "actorProfile bone must be an object: $label" }
        val bone = value.asJsonObject
        val node = bone.requiredInt("node")
        require(node >= 0) { "actorProfile node must be a nonnegative original glTF index: $label" }
        label to AuditProfileBone(node, bone.requiredString("name"))
    }
    return AuditActorProfile(path, hash, parsed)
}

// Same model-only order as GlbNpcModels; groundOffsetY is in pre-scale model units, not world meters.
private fun modelPlacement(scale: Float, yaw: Float, groundOffsetY: Float): Matrix4f = Matrix4f()
    .rotateY(Math.toRadians(yaw.toDouble()).toFloat()).scale(scale).translate(0f, groundOffsetY, 0f)

private fun addAuditContext(
    report: JsonObject,
    errors: JsonArray,
    target: Path,
    source: Path?,
    modelConfig: AuditModelConfig?,
    actorProfile: AuditActorProfile?,
    scale: Float,
    yaw: Float,
    groundOffsetY: Float,
) {
    listOf("target" to target, "source" to source).forEach { (label, file) ->
        report.addProperty(label, file?.toAbsolutePath()?.normalize()?.toString())
        try {
            report.addProperty("${label}Sha256", file?.let { sha256(it) })
        } catch (failure: Exception) {
            report.add("${label}Sha256", com.google.gson.JsonNull.INSTANCE)
            errors.add("INPUT_SHA256_FAILED: $label: ${failure.message}")
        }
    }
    report.add("modelConfig", modelConfig?.let { config ->
        JsonObject().apply {
            addProperty("path", config.path.toAbsolutePath().normalize().toString())
            addProperty("sha256", config.sha256)
            addProperty("id", config.id)
            addProperty("model", config.model)
            addProperty("scale", config.scale)
            addProperty("yaw_offset", config.yaw)
            addProperty("ground_offset_y", config.groundOffsetY)
        }
    })
    report.add("actorProfile", actorProfile?.let { profile ->
        JsonObject().apply {
            addProperty("path", profile.path.toAbsolutePath().normalize().toString())
            addProperty("sha256", profile.sha256)
            addProperty("schema_version", 1)
            add("bones", JsonObject().apply {
                profile.bones.forEach { (label, bone) ->
                    add(label, JsonObject().apply {
                        addProperty("node", bone.node)
                        addProperty("name", bone.name)
                    })
                }
            })
        }
    })
    report.addProperty("npcAnimatorRun", false)
    report.addProperty("physicsRun", false)
    report.addProperty("gamePathEquivalent", false)
    report.addProperty("scope", "ClipRetarget.bind + ModelInstance and model placement only; no NPC animator, entity placement/body yaw, camera or physics; no contact or ground-height verdict")
    report.addProperty("modelScale", scale)
    report.addProperty("modelYawDegrees", yaw)
    report.addProperty("groundOffsetY", groundOffsetY)
    report.addProperty("positionSpace", "world = placement * nodeWorldPosition; placement = rotateY(yaw) * uniformScale(scale) * translate(0,groundOffsetY,0); origin (0,0,0), +Y up; no entity body yaw or camera")
    report.add("placement", JsonObject().apply {
        addProperty("order", "rotateY(yaw) * scale(scale) * translate(0,groundOffsetY,0)")
        addProperty("groundOffsetSpace", "model units before uniform scale; placed Y offset = scale * groundOffsetY")
        addProperty("entityBodyYawApplied", false)
        addProperty("entityTranslationApplied", false)
        addProperty("entityConfigOverridesApplied", false)
        addProperty("modelConfigUse", "placement and asset identity only; explicit target GLB is not replaced by config.model")
    })
}

private fun writeAuditFailure(
    path: Path, target: Path, source: Path?, clipName: String, failure: Exception,
    modelConfig: AuditModelConfig?, actorProfile: AuditActorProfile?, scale: Float, yaw: Float, groundOffsetY: Float,
) {
    if (Files.exists(path)) return
    path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    val errors = JsonArray().apply { add("LOAD_OR_AUDIT_FAILED: ${failure.javaClass.simpleName}: ${failure.message}") }
    val failed = JsonObject().apply {
        addProperty("schemaVersion", 1)
        addProperty("ok", false)
        addProperty("clip", clipName)
        add("errors", errors)
    }
    addAuditContext(failed, errors, target, source, modelConfig, actorProfile, scale, yaw, groundOffsetY)
    Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use {
        GsonBuilder().setPrettyPrinting().create().toJson(failed, it)
    }
}

/** Samples the real retargeted instance; deliberately does not infer contacts from foot height. */
private fun auditClip(
    path: Path,
    scene: RenderScene,
    instance: ModelInstance,
    target: Path,
    source: Path,
    clipName: String,
    animations: List<Animation>,
    sourceScene: Scene?,
    ownBindable: List<Animation>,
    explicitDonor: Boolean,
    scale: Float,
    yaw: Float,
    groundOffsetY: Float,
    modelConfig: AuditModelConfig?,
    actorProfile: AuditActorProfile?,
) {
    val report = JsonObject()
    val errors = JsonArray()
    val warnings = JsonArray()
    val frames = JsonArray()
    report.addProperty("schemaVersion", 1)
    report.addProperty("clip", clipName)
    addAuditContext(report, errors, target, source, modelConfig, actorProfile, scale, yaw, groundOffsetY)
    report.addProperty("selectionPolicy", "all bindable own clips first; borrow only if none; explicit donor overrides")
    report.addProperty("explicitDonor", explicitDonor)
    report.addProperty("ownBindableClips", ownBindable.size)
    report.addProperty("defaultLibrary", "standalone fallback run/models/arms.glb; not Minecraft configured library discovery")
    report.addProperty("unitConversion", "nodeWorld includes exported hierarchy/unit transforms; modelScale is additionally applied, no assumed centimeters-to-meters conversion")
    report.addProperty("sampleRateHz", 30)
    report.addProperty("sampling", "30Hz key times and inclusive duration endpoint, fresh state, loop=false, seek(seconds), clearTransform each frame")
    report.add("errors", errors)
    report.add("warnings", warnings)
    report.add("frames", frames)
    if (explicitDonor && ownBindable.isNotEmpty() && !Files.isSameFile(source, target)) {
        warnings.add("EXPLICIT_DONOR_OVERRIDES_NPC: target has bindable own clips; NPC would not borrow this donor, even for a missing clip name")
    }
    try {
        require(scale.isFinite() && scale > 0f && yaw.isFinite() && groundOffsetY.isFinite()) { "INVALID_MODEL_TRANSFORM" }
        // Renderer indices are reordered and include a synthetic root; match only the original glTF NodeId.index.
        val profileNodes = actorProfile?.bones?.values?.distinctBy { it.node }?.associate { bone ->
            val matches = scene.nodes.filter { it.nodeId?.index == bone.node }
            require(matches.size == 1) { "PROFILE_NODE_NOT_UNIQUE_OR_MISSING: ${bone.node} (${bone.name}); matches=${matches.size}" }
            bone.node to matches.single().nodeIndex
        }
        actorProfile?.bones?.forEach { (label, bone) ->
            val renderIndex = profileNodes?.get(bone.node) ?: error("PROFILE_NODE_NOT_FOUND: $label/${bone.node}")
            require(scene.nodes[renderIndex].nodeName == bone.name) {
                "PROFILE_NODE_NAME_MISMATCH: $label/${bone.node}: expected ${bone.name}, found ${scene.nodes[renderIndex].nodeName}"
            }
        }
        if (profileNodes != null) {
            report.addProperty("nodeTransformIndexSpace", "original glTF NodeId.index, not RenderNode.nodeIndex; keys are decimal strings")
            report.addProperty("nodeMatrixLayout", "column-major 16 Float values; placedWorldMatrix = placement * nodeWorldMatrix")
        }
        val animation = animations.firstOrNull { it.name?.equals(clipName, true) == true }
            ?: error("CLIP_NOT_FOUND: $clipName (no per-name library fallback)")
        val item = ClipRetarget.bind(scene, animation, sourceScene ?: error("SOURCE_SCENE_MISSING"))
        report.addProperty("sourceChannels", animation.channels.size)
        report.addProperty("resolvedChannels", item.channels.size)
        report.addProperty("retargetIsNull", item.retarget == null)
        var transformChannels = 0
        var targetTransformChannels = 0
        val channels = JsonArray()
        animation.channels.forEachIndexed { index, channel ->
            val bound = item.channels.filter { it.channel === channel }
            val transform = channel.typeData as? top.fifthlight.blazerod.model.animation.AnimationChannel.Type.TransformData
            val node = transform?.node
            val nodeId = node?.targetNode?.id
            val belongsToTarget = nodeId != null && scene.nodeIdMap.containsKey(nodeId)
            if (transform != null) {
                transformChannels++
                if (belongsToTarget) targetTransformChannels++
            }
            channels.add(JsonObject().apply {
                addProperty("sourceIndex", index)
                addProperty("type", channel.type.toString())
                addProperty("sourceNodeName", node?.targetNodeName)
                addProperty("sourceHumanoidTag", node?.targetHumanoidTag?.toString())
                if (transform != null) {
                    add("sourceNodeId", nodeId?.let { id -> JsonObject().apply {
                        addProperty("modelId", id.modelId.toString())
                        addProperty("index", id.index)
                    } })
                    addProperty("sourceNodeBelongsToTarget", belongsToTarget)
                }
                addProperty("resolved", bound.isNotEmpty())
                add("targetNodeIndices", JsonArray().apply { bound.forEach { it.targetNodeIndex?.let { add(it) } } })
            })
            if (bound.isEmpty()) errors.add("UNBOUND_SOURCE_CHANNEL: $index (${channel.type})")
            if (transform != null && !belongsToTarget && item.retarget == null) {
                errors.add("DIRECT_SOURCE_NODE_NOT_IN_TARGET: $index (${nodeId ?: "missing NodeId"})")
            }
        }
        val allTransformNodesBelongToTarget = transformChannels > 0 && targetTransformChannels == transformChannels
        val mixedSourceNodes = targetTransformChannels > 0 && targetTransformChannels < transformChannels
        report.addProperty("sourceTransformChannels", transformChannels)
        report.addProperty("targetOwnedTransformChannels", targetTransformChannels)
        report.addProperty("allSourceTransformNodesBelongToTarget", allTransformNodesBelongToTarget)
        report.addProperty("directPlayback", item.retarget == null && allTransformNodesBelongToTarget)
        if (mixedSourceNodes) errors.add("MIXED_SOURCE_NODE_IDS: $targetTransformChannels/$transformChannels transform channels belong to target")
        report.add("channels", channels)
        report.add("targetChannels", JsonArray().apply {
            item.channels.forEach { channel ->
                add(JsonObject().apply {
                    addProperty("node", channel.targetNodeIndex?.let { scene.nodes[it].nodeId?.index })
                    addProperty("path", when (channel) {
                        is AnimationChannelItem.RotationItem -> "rotation"
                        is AnimationChannelItem.TranslationItem -> "translation"
                        is AnimationChannelItem.ScaleItem -> "scale"
                        else -> "unsupported"
                    })
                })
            }
        })
        if (animation.channels.isEmpty()) errors.add("EMPTY_CLIP_CHANNELS")
        val bones = linkedMapOf(
            "hips" to ("mixamorig_Hips" to HumanoidTag.HIPS),
            "head" to ("mixamorig_Head" to HumanoidTag.HEAD),
            "leftToes" to ("mixamorig_LeftToeBase" to HumanoidTag.LEFT_TOES),
            "rightToes" to ("mixamorig_RightToeBase" to HumanoidTag.RIGHT_TOES),
        ).mapValues { (_, bone) ->
            scene.humanoidTagMap[bone.second]?.nodeIndex
                ?: scene.nodeNameMap.entries.firstOrNull { it.key.equals(bone.first, true) }?.value?.nodeIndex
        }
        report.add("bones", JsonObject().apply {
            bones.forEach { (name, index) ->
                if (index == null) errors.add("BONE_NOT_FOUND: $name")
                else add(name, JsonObject().apply {
                    addProperty("nodeIndex", index)
                    addProperty("nodeName", scene.nodes[index].nodeName)
                })
            }
        })
        val placement = modelPlacement(scale, yaw, groundOffsetY)
        fun nodeTransforms(label: String): JsonObject = JsonObject().apply {
            profileNodes?.forEach { (node, renderIndex) ->
                val nodeWorld = Matrix4f()
                instance.copyNodeWorldTransform(renderIndex, nodeWorld)
                val placedWorld = Matrix4f(placement).mul(nodeWorld)
                fun matrixValues(matrix: Matrix4f): JsonArray = JsonArray().apply {
                    // JOML get(FloatArray) writes m00,m01,m02,m03,m10,... (glTF column-major order).
                    matrix.get(FloatArray(16)).forEach { value ->
                        check(value.isFinite()) { "NON_FINITE_NODE_MATRIX: $label/$node" }
                        add(value)
                    }
                }
                add(node.toString(), JsonObject().apply {
                    add("nodeWorldMatrix", matrixValues(nodeWorld))
                    add("placedWorldMatrix", matrixValues(placedWorld))
                })
            }
        }
        fun positions(label: String): JsonObject = JsonObject().apply {
            bones.forEach { (name, index) ->
                if (index != null) {
                    val matrix = Matrix4f()
                    instance.copyNodeWorldTransform(index, matrix)
                    val local = matrix.getTranslation(Vector3f())
                    val world = placement.transformPosition(Vector3f(local))
                    fun vector(v: Vector3f): JsonArray = JsonArray().apply {
                        for (value in listOf(v.x, v.y, v.z)) {
                            if (value.isFinite()) add(value) else {
                                add(com.google.gson.JsonNull.INSTANCE)
                                errors.add("NON_FINITE_POSITION: $label/$name")
                            }
                        }
                    }
                    add(name, JsonObject().apply {
                        add("nodeWorld", vector(local))
                        add("world", vector(world))
                    })
                }
            }
        }
        instance.clearTransform()
        instance.updateRenderData(0f)
        report.add("bindPositions", positions("bind"))
        if (profileNodes != null) report.add("bindNodeTransforms", nodeTransforms("bind"))
        val duration = animation.duration ?: error("DURATION_MISSING")
        require(duration.isFinite() && duration >= 0f) { "INVALID_DURATION: $duration" }
        report.addProperty("durationSeconds", duration)
        val sampleTimes = mutableListOf<Float>()
        var sampleIndex = 0
        while (sampleIndex / 30f < duration - 0.000002f) {
            sampleTimes.add(sampleIndex++ / 30f)
        }
        sampleTimes.add(duration)
        report.addProperty("actualSampleRateHz", if (duration > 0f) (sampleTimes.size - 1) / duration else 0f)
        for ((frame, time) in sampleTimes.withIndex()) {
            instance.clearTransform()
            val player = AnimationItemInstance.Factory.of(item)
            val context = TimedAnimationContext()
            val state = player.createState(context) as? SimpleAnimationState
                ?: error("SEEK_UNSUPPORTED: expected SimpleAnimationState")
            state.loop = false
            state.seek(time)
            val pending = player.update(context, state) as AnimationItemPendingValuesImpl
            val values = JsonArray().apply {
                pending.pendingValues.forEach { value ->
                    add(JsonArray().apply {
                        when (value) {
                            is Quaternionf -> { add(value.x); add(value.y); add(value.z); add(value.w) }
                            is Vector3f -> { add(value.x); add(value.y); add(value.z) }
                            else -> errors.add("UNSUPPORTED_POSE_VALUE: ${value.javaClass.simpleName}")
                        }
                    })
                }
            }
            player.apply(instance, pending)
            instance.updateRenderData(0f)
            frames.add(JsonObject().apply {
                addProperty("frame", frame)
                addProperty("timeSeconds", time)
                addProperty("sampledTimeSeconds", state.getTime())
                add("positions", positions("frame=$frame"))
                add("targetValues", values)
                if (profileNodes != null) add("nodeTransforms", nodeTransforms("frame=$frame"))
            })
        }
    } catch (failure: Exception) {
        errors.add("${failure.javaClass.simpleName}: ${failure.message}")
    }
    report.addProperty("ok", errors.size() == 0)
    path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use {
        GsonBuilder().setPrettyPrinting().create().toJson(report, it)
    }
    println("audit       = ${path.toAbsolutePath()} frames=${frames.size()} errors=${errors.size()} warnings=${warnings.size()}")
    check(errors.size() == 0) { "Clip audit failed; see $path" }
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
