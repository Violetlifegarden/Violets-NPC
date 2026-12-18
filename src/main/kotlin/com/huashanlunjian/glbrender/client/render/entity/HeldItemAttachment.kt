package com.huashanlunjian.glbrender.client.render.entity

import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.render.entity.EntityRenderContext
import com.huashanlunjian.glbrender.render.entity.HeldItemPlacement
import com.huashanlunjian.glbrender.render.pose.DefaultRigSocketResolver
import com.huashanlunjian.glbrender.render.pose.RigSocket
import com.huashanlunjian.glbrender.render.pose.RigSocketResolver
import com.huashanlunjian.glbrender.render.pose.SocketTransform
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import org.joml.Matrix3f
import org.joml.Matrix4f

/**
 * Draws the two held items at the model's socket-resolved hand grips.
 *
 * The socket solve and matrix composition come from `:glb-core` [HeldItemPlacement]; this class only
 * feeds vanilla's item renderer. Both the NPC and the player-replacement paths share it verbatim.
 */
class HeldItemAttachment<L : LivingEntity>(
    private val placement: HeldItemPlacement,
    private val resolver: RigSocketResolver = DefaultRigSocketResolver(),
    /** Vanilla's item seed: NPCs forward the entity id, the player probe keeps 0. */
    private val seedOf: (L) -> Int = { entity -> entity.id },
) : MinecraftEntityAttachment<L> {
    override val id: String = "held-items"

    // Single-threaded render scratch; reused every frame and every attachment invocation.
    private val socketScratch = SocketTransform()
    private val itemMatrix = Matrix4f()
    private val normalMatrix = Matrix3f()

    override fun render(context: EntityRenderContext<L>, frame: MinecraftAttachmentFrame) {
        val entity = context.entity
        val mainIsRight = entity.mainArm == HumanoidArm.RIGHT
        val mainHand = entity.mainHandItem
        val offHand = entity.offhandItem
        val renderItems = {
            renderHand(
                context, frame, entity,
                if (mainIsRight) mainHand else offHand,
                ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, RigSocket.RightHandGrip, false,
            )
            renderHand(
                context, frame, entity,
                if (mainIsRight) offHand else mainHand,
                ItemDisplayContext.THIRD_PERSON_LEFT_HAND, RigSocket.LeftHandGrip, true,
            )
        }
        val modelView = frame.modelView
        if (modelView == null) {
            renderItems()
        } else {
            MinecraftGlbRenderHost.withModelView(modelView) {
                renderItems()
                frame.endBatch()
            }
        }
    }

    private fun renderHand(
        context: EntityRenderContext<L>,
        frame: MinecraftAttachmentFrame,
        entity: L,
        stack: ItemStack,
        displayContext: ItemDisplayContext,
        socket: RigSocket,
        leftHanded: Boolean,
    ) {
        if (stack.isEmpty) return
        val resolved = placement.writeMatrix(
            pose = context.pose,
            asset = context.asset,
            instance = context.instance,
            resolver = resolver,
            socket = socket,
            leftHanded = leftHanded,
            socketScratch = socketScratch,
            out = itemMatrix,
        )
        if (!resolved) return

        val poseStack: PoseStack = frame.poseStack
        poseStack.pushPose()
        val pose = poseStack.last().pose()
        pose.set(itemMatrix)
        poseStack.last().normal().set(normalMatrix.set(pose).invert().transpose())
        Minecraft.getInstance().itemRenderer.renderStatic(
            entity,
            stack,
            displayContext,
            leftHanded,
            poseStack,
            frame.bufferSource,
            entity.level(),
            context.appearance.light,
            OverlayTexture.NO_OVERLAY,
            seedOf(entity),
        )
        poseStack.popPose()
    }
}
