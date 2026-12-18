package com.huashanlunjian.glbrender.client.render

import com.huashanlunjian.glbrender.client.npc.anim.NpcAnimationContext
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.movement.MovementMedia
import com.huashanlunjian.glbrender.render.pose.ClipOverrideIntent
import com.huashanlunjian.glbrender.render.pose.FirstPersonArmConfig
import com.huashanlunjian.glbrender.render.pose.HandSide
import com.huashanlunjian.glbrender.render.pose.LocomotionSnapshot
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseDiagnostics
import com.huashanlunjian.glbrender.render.pose.VehicleKind
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.vehicle.Boat

/**
 * Thin Minecraft -> R3 pose boundary helpers.
 * Translates Minecraft [LivingEntity] state and JVM tuning properties into pure-JVM R3 value objects
 * so the entire animation/pose/socket pipeline lives inside `:glb-core` with zero MC imports.
 */
object MinecraftPoseAdapters {
    private val LOGGER = LogUtils.getLogger()

    /** Reads `-Dglbrender.fp.*` tuning knobs once into a pure R3 [FirstPersonArmConfig]. */
    fun readFirstPersonArmConfig(): FirstPersonArmConfig = FirstPersonArmConfig(
        anchorX = System.getProperty("glbrender.fp.x", "0.35").toFloat(),
        anchorY = System.getProperty("glbrender.fp.y", "-0.18").toFloat(),
        anchorZ = System.getProperty("glbrender.fp.z", "-0.6").toFloat(),
        scale = System.getProperty("glbrender.fp.scale", "1.0").toFloat(),
        yawDeg = System.getProperty("glbrender.fp.yaw", "0").toFloat(),
        pitchDeg = System.getProperty("glbrender.fp.pitch", "0").toFloat(),
        rollDeg = System.getProperty("glbrender.fp.roll", "0").toFloat(),
    )

    fun handSideOf(arm: HumanoidArm): HandSide =
        if (arm == HumanoidArm.LEFT) HandSide.LEFT else HandSide.RIGHT

    fun buildPoseContext(
        entity: LivingEntity,
        gameTick: Long,
        partialTick: Float,
        forcedClip: ClipOverrideIntent? = null,
        clockPaused: Boolean = false,
        clockSpeed: Float = 1f,
        diagnostics: PoseDiagnostics = entityDiagnostics(entity),
    ): PoseContext {
        val walk = entity.walkAnimation
        val climbing = entity.onClimbable()
        val locomotion = LocomotionSnapshot(
            limbSwing = walk.position(partialTick),
            limbSwingAmount = walk.speed(partialTick),
            onGround = entity.onGround(),
            isInWater = entity.isInWater,
            isSprinting = entity.isSprinting,
            isDeadOrDying = entity.isDeadOrDying,
            hurtTime = entity.hurtTime,
            isSleeping = entity.isSleeping,
            vehicle = vehicleKind(entity),
            isCrouching = entity.isCrouching,
            isSwimming = entity.isSwimming,
            // 1.21.1 has no separate crawling flag: swimming pose without the swimming flag is the crawl pose.
            isCrawling = entity.pose == Pose.SWIMMING && !entity.isSwimming,
            isClimbing = climbing,
            climbDirection = when {
                !climbing -> 0
                entity.deltaMovement.y > 0.1 -> 1
                entity.deltaMovement.y < -0.1 -> -1
                else -> 0
            },
            usesFlyingMovement = (entity as? GlbNpc)?.data?.ai?.ai?.movementMedium == MovementMedia.FLYING,
        )
        val headRelativeYaw = Mth.wrapDegrees(
            Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot) -
                Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot),
        )
        val headPitch = entity.getViewXRot(partialTick)
        return PoseContext(
            gameTick = gameTick,
            partialTick = partialTick,
            locomotion = locomotion,
            headRelativeYawDeg = headRelativeYaw,
            headPitchDeg = headPitch,
            swinging = entity.swinging,
            swingHand = handSideOf(entity.mainArm),
            forcedClip = forcedClip,
            clockPaused = clockPaused,
            clockSpeed = clockSpeed,
            animationContext = NpcAnimationContext(entity, gameTick, partialTick),
            diagnostics = diagnostics,
        )
    }

    /** Reports missing/unusable forced clips to the log and local chat (deduplicated by R3 BaseClipPoseLayer). */
    fun entityDiagnostics(entity: LivingEntity): PoseDiagnostics = object : PoseDiagnostics {
        override fun onMissingClip(requestedName: String, availableNames: List<String>) {
            report(entity, "clip \"$requestedName\" not found (model clips: ${availableNames.joinToString(", ")})")
        }

        override fun onModelHasNoClips(requestedName: String, modelId: String) {
            report(entity, "clip \"$requestedName\" ignored: model $modelId has no animation clips")
        }
    }

    private fun report(entity: LivingEntity, message: String) {
        LOGGER.warn("glbrender: entity {}: {}", entity.uuid.toString().take(8), message)
        Minecraft.getInstance().player?.displayClientMessage(Component.literal("[glbrender] $message"), false)
    }

    private fun vehicleKind(entity: LivingEntity): VehicleKind = when (val vehicle = entity.vehicle) {
        null -> VehicleKind.NONE
        is Boat -> VehicleKind.BOAT
        else -> when (vehicle.type) {
            EntityType.HORSE,
            EntityType.DONKEY,
            EntityType.MULE,
            EntityType.LLAMA,
            EntityType.TRADER_LLAMA,
            EntityType.SKELETON_HORSE,
            EntityType.ZOMBIE_HORSE,
            EntityType.CAMEL,
            -> VehicleKind.HORSE

            EntityType.PIG -> VehicleKind.PIG
            else -> VehicleKind.OTHER
        }
    }
}
