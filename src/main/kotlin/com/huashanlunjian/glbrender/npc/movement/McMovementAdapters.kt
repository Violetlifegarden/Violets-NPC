package com.huashanlunjian.glbrender.npc.movement

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.ai.GlbFlyingNavigation
import com.huashanlunjian.glbrender.npc.ai.GlbNpcNavigation
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.ai.control.FlyingMoveControl
import net.minecraft.world.entity.ai.control.MoveControl
import net.minecraft.world.entity.ai.control.SmoothSwimmingMoveControl
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation
import net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.NeoForgeMod
import java.lang.reflect.Field

/**
 * Shared speed synchronization helper writing all three MC 1.21.1 / NeoForge 21.1 movement attributes cleanly.
 */
internal fun applyStandardSpeedAttributes(npc: GlbNpc, profile: SpeedProfile) {
    npc.getAttribute(Attributes.MOVEMENT_SPEED)?.baseValue = profile.groundAttributeSpeed
    npc.getAttribute(Attributes.FLYING_SPEED)?.baseValue = profile.flyingAttributeSpeed
    npc.getAttribute(NeoForgeMod.SWIM_SPEED)?.baseValue = profile.swimSpeedMultiplier
}

/**
 * Ground traversal medium: [GlbNpcNavigation] (fence-gate + door + slab start-node support) + vanilla [MoveControl]
 * + dual-side land mount jump (`10`-tick cooldown).
 */
object GroundMovementMedium : MovementMediumAdapter {
    override val supportsGroundFinalApproach: Boolean = true

    override fun install(npc: GlbNpc, ai: GlbNpcAi) {
        npc.isNoGravity = false
        val nav = GlbNpcNavigation(npc, npc.level())
        nav.setCanOpenDoors(ai.doorMode != GlbNpcAi.DOOR_DISABLED)
        npc.installNavigation(nav)
        npc.installMoveControl(MoveControl(npc))
    }

    override fun syncSpeed(npc: GlbNpc, profile: SpeedProfile) {
        applyStandardSpeedAttributes(npc, profile)
        (npc.navigation as? GroundPathNavigation)?.setCanOpenDoors(
            npc.data.ai.ai.doorMode != GlbNpcAi.DOOR_DISABLED,
        )
    }

    override fun handleMountTravel(
        npc: GlbNpc,
        rider: LivingEntity,
        riderJumping: Boolean,
        jumpReady: Boolean,
        input: Vec3,
        superTravel: (Vec3) -> Unit,
    ): Boolean {
        alignWithRider(npc, rider)
        var jumped = false
        if (riderJumping && jumpReady && npc.onGround()) {
            npc.jumpFromGround()
            jumped = true
        }
        val forward = if (rider.zza <= 0f) rider.zza * 0.25f else rider.zza
        superTravel(Vec3((rider.xxa * 0.5f).toDouble(), input.y, forward.toDouble()))
        return jumped
    }
}

/**
 * 3D Flying traversal medium: [GlbFlyingNavigation] + [FlyingMoveControl] + vertical flight mount steering
 * (jump ascends, sneak descends).
 */
object FlyingMovementMedium : MovementMediumAdapter {
    override val supportsGroundFinalApproach: Boolean = false

    override fun install(npc: GlbNpc, ai: GlbNpcAi) {
        npc.isNoGravity = true
        val nav = GlbFlyingNavigation(npc, npc.level())
        nav.setCanOpenDoors(ai.doorMode != GlbNpcAi.DOOR_DISABLED)
        nav.setCanPassDoors(true)
        npc.installNavigation(nav)
        npc.installMoveControl(FlyingMoveControl(npc, 20, true))
    }

    override fun syncSpeed(npc: GlbNpc, profile: SpeedProfile) {
        applyStandardSpeedAttributes(npc, profile)
        npc.isNoGravity = true
    }

    override fun handleMountTravel(
        npc: GlbNpc,
        rider: LivingEntity,
        riderJumping: Boolean,
        jumpReady: Boolean,
        input: Vec3,
        superTravel: (Vec3) -> Unit,
    ): Boolean {
        alignWithRider(npc, rider)
        val vertical = when {
            riderJumping -> FLIGHT_VERTICAL_STEP
            rider.isShiftKeyDown -> -FLIGHT_VERTICAL_STEP
            else -> 0.0
        }
        val forward = if (rider.zza <= 0f) rider.zza * 0.35f else rider.zza
        val speed = npc.data.ai.ai.speedProfile().flyingAttributeSpeed.coerceAtLeast(0.05)
        npc.speed = speed.toFloat()
        superTravel(Vec3((rider.xxa * 0.6f).toDouble(), vertical, forward.toDouble()))
        // Mild vertical damping so releasing jump/sneak hovers smoothly instead of drifting endlessly.
        val motion = npc.deltaMovement
        if (vertical == 0.0) {
            npc.deltaMovement = Vec3(motion.x, motion.y * 0.5, motion.z)
        }
        return false
    }

    private const val FLIGHT_VERTICAL_STEP = 0.6
}

/**
 * Aquatic swimming medium: [WaterBoundPathNavigation] + [SmoothSwimmingMoveControl] + NeoForge `SWIM_SPEED`.
 */
object SwimmingMovementMedium : MovementMediumAdapter {
    override val supportsGroundFinalApproach: Boolean = false

    override fun install(npc: GlbNpc, ai: GlbNpcAi) {
        npc.isNoGravity = false
        npc.installNavigation(WaterBoundPathNavigation(npc, npc.level()))
        npc.installMoveControl(SmoothSwimmingMoveControl(npc, 85, 10, 0.02f, 0.1f, true))
    }

    override fun syncSpeed(npc: GlbNpc, profile: SpeedProfile) {
        applyStandardSpeedAttributes(npc, profile)
        npc.isNoGravity = false
    }

    override fun handleMountTravel(
        npc: GlbNpc,
        rider: LivingEntity,
        riderJumping: Boolean,
        jumpReady: Boolean,
        input: Vec3,
        superTravel: (Vec3) -> Unit,
    ): Boolean {
        alignWithRider(npc, rider)
        val vertical = when {
            npc.isInWater && riderJumping -> SWIM_VERTICAL_STEP
            npc.isInWater && rider.isShiftKeyDown -> -SWIM_VERTICAL_STEP
            else -> input.y
        }
        var jumped = false
        if (!npc.isInWater && riderJumping && jumpReady && npc.onGround()) {
            npc.jumpFromGround()
            jumped = true
        }
        val forward = if (rider.zza <= 0f) rider.zza * 0.3f else rider.zza
        superTravel(Vec3((rider.xxa * 0.5f).toDouble(), vertical, forward.toDouble()))
        return jumped
    }

    private const val SWIM_VERTICAL_STEP = 0.35
}

private fun alignWithRider(npc: GlbNpc, rider: LivingEntity) {
    npc.setYRot(rider.yRot)
    npc.yRotO = npc.yRot
    npc.setXRot(rider.xRot * 0.5f)
    npc.xRotO = npc.xRot
    npc.yBodyRot = npc.yRot
    npc.yHeadRot = npc.yRot
}

/**
 * Unloaded-chunk-safe surface Y projection for ground return-home & respawn (fixes CNPC's `+1.0` hop and
 * CNPC-plus-Fix 1.21.1's missing `hasChunkAt` / `minBuildHeight` boundary).
 */
object SurfaceProjection {
    fun projectGroundY(level: Level, x: Double, startY: Double, z: Double): Double {
        val bx = BlockPos.containing(x, startY, z)
        if (!level.isLoaded(bx)) return startY
        val minY = level.minBuildHeight
        val cursor = bx.mutable()
        while (cursor.y >= minY) {
            val state = level.getBlockState(cursor)
            val shape = state.getCollisionShape(level, cursor)
            if (!shape.isEmpty) {
                return cursor.y + shape.max(Direction.Axis.Y)
            }
            cursor.move(Direction.DOWN)
        }
        return startY
    }
}

/**
 * Mixin-free, reflection-cached reader for `LivingEntity.jumping` on Mojang-mapped NeoForge 1.21.1.
 * Fails closed (`false`) if unavailable so headless or unexpected environments never throw.
 */
object MountInputReader {
    private val jumpingField: Field? = runCatching {
        LivingEntity::class.java.getDeclaredField("jumping").apply { isAccessible = true }
    }.getOrNull()

    fun isJumping(entity: LivingEntity): Boolean {
        val field = jumpingField ?: return false
        return runCatching { field.getBoolean(entity) }.getOrDefault(false)
    }
}
