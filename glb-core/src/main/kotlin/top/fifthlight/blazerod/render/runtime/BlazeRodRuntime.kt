package top.fifthlight.blazerod.render.runtime

import top.fifthlight.blazerod.gl.FramebufferStatus
import top.fifthlight.blazerod.gl.GlFramebufferOps
import top.fifthlight.blazerod.gl.GpuTextureView
import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationTransition
import top.fifthlight.blazerod.render.api.animation.AnimationTransitionHandle
import top.fifthlight.blazerod.render.api.loader.ModelLoader
import top.fifthlight.blazerod.render.api.render.GpuBackendControl
import top.fifthlight.blazerod.render.api.render.Renderer
import top.fifthlight.blazerod.render.api.render.RendererTypeHolder
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.common.runtime.load.ModelLoaderImpl
import top.fifthlight.blazerod.render.common.runtime.uniform.UniformBuffer
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemImpl
import top.fifthlight.blazerod.render.runtime.animation.AnimationItemInstanceImpl
import top.fifthlight.blazerod.render.runtime.animation.ClipRetarget
import top.fifthlight.blazerod.render.runtime.animation.InertializationAnimationItemInstance
import top.fifthlight.blazerod.render.runtime.renderer.RendererTypeHolderImpl
import top.fifthlight.blazerod.render.runtime.renderer.VertexShaderTransformRenderer
import java.nio.ByteBuffer

/**
 * Upstream wired the runtime implementations into the API factories with generated code; this port
 * registers them by hand. Call [register] once during mod construction (on the client) or tool boot.
 */
object BlazeRodRuntime :
    Renderer.Factory,
    RendererTypeHolder.Factory,
    ModelLoader.Factory,
    ModelInstance.Factory,
    AnimationItem.Factory,
    AnimationItemInstance.Factory,
    AnimationTransition.Factory,
    GpuBackendControl {

    override fun createVertexShaderTransform(): Renderer<*, *> = VertexShaderTransformRenderer.create()

    override fun of(): RendererTypeHolder = RendererTypeHolderImpl

    override fun create(): ModelLoader = ModelLoaderImpl

    override fun of(scene: RenderScene): ModelInstance = ModelInstanceImpl(scene)

    override fun load(scene: RenderScene, animation: Animation): AnimationItem =
        AnimationItemImpl.load(scene, animation)

    override fun bind(scene: RenderScene, animation: Animation, sourceScene: Scene?): AnimationItem =
        if (sourceScene != null) {
            ClipRetarget.bind(scene, animation, sourceScene)
        } else {
            AnimationItemImpl.load(scene, animation)
        }

    override fun of(animation: AnimationItem): AnimationItemInstance =
        AnimationItemInstanceImpl(animation)

    override fun createInertialization(
        source: AnimationItemInstance,
        sourceState: AnimationState,
        target: AnimationItemInstance,
        targetState: AnimationState,
        context: AnimationContext,
        halfLifeSeconds: Float,
    ): AnimationTransitionHandle? {
        val sourceImpl = source as? AnimationItemInstanceImpl ?: return null
        val targetImpl = target as? AnimationItemInstanceImpl ?: return null
        val transition = InertializationAnimationItemInstance(sourceImpl, targetImpl, halfLifeSeconds)
        val state = transition.createState(context, sourceState, targetState)
        return AnimationTransitionHandle(transition, state)
    }

    override fun beginFrame() {
        UniformBuffer.clear()
    }

    override fun invalidateFramebuffers() {
        GlFramebufferOps.invalidateAll()
    }

    override fun framebufferCacheSize(): Int = GlFramebufferOps.cacheSize

    override fun inspectFramebuffer(color: GpuTextureView, depth: GpuTextureView?): FramebufferStatus =
        GlFramebufferOps.inspectStatus(color, depth)

    override fun readColorRgba(color: GpuTextureView, depth: GpuTextureView?, dest: ByteBuffer) {
        GlFramebufferOps.readColorRgba(color, depth, dest)
    }

    override fun readDepthFloat(color: GpuTextureView, depth: GpuTextureView, dest: ByteBuffer) {
        GlFramebufferOps.readDepthFloat(color, depth, dest)
    }

    fun register() {
        Renderer.Factory.impl = this
        RendererTypeHolder.Factory.impl = this
        ModelLoader.Factory.impl = this
        ModelInstance.Factory.impl = this
        AnimationItem.Factory.impl = this
        AnimationItemInstance.Factory.impl = this
        AnimationTransition.Factory.impl = this
        GpuBackendControl.impl = this
    }
}
