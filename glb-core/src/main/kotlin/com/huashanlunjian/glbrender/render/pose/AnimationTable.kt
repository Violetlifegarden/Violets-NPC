package com.huashanlunjian.glbrender.render.pose

import kotlin.math.abs

/** How a selected animation clip repeats. */
enum class LoopMode {
    LOOP,
    PLAY_ONCE,
    HOLD_ON_LAST_FRAME,
}

/** Coarse vehicle classification, keeping animation selection free of Minecraft entity types. */
enum class VehicleKind {
    NONE,
    HORSE,
    PIG,
    BOAT,
    OTHER,
}

/** Dominant hand/arm side, independent of Minecraft's HumanoidArm. */
enum class HandSide {
    LEFT,
    RIGHT,
}

/**
 * Pure-value locomotion and life-state snapshot evaluated once per frame by [AnimationTable].
 * Contains zero Minecraft types so animation selection is unit-testable off the render thread.
 */
data class LocomotionSnapshot(
    val limbSwing: Float = 0f,
    val limbSwingAmount: Float = 0f,
    val onGround: Boolean = true,
    val isInWater: Boolean = false,
    val isSprinting: Boolean = false,
    val isDeadOrDying: Boolean = false,
    val hurtTime: Int = 0,
    val isSleeping: Boolean = false,
    val vehicle: VehicleKind = VehicleKind.NONE,
    val isCrouching: Boolean = false,
    val isSwimming: Boolean = false,
    val isCrawling: Boolean = false,
    val isClimbing: Boolean = false,
    val climbDirection: Int = 0,
    val usesFlyingMovement: Boolean = false,
) {
    val isMoving: Boolean
        get() = abs(limbSwingAmount) > MOVE_THRESHOLD

    companion object {
        private const val MOVE_THRESHOLD = 0.15f
    }
}

/**
 * One priority-ordered rule in an [AnimationTable].
 * [clipKeys] are lowercase name fragments resolved against the model's [com.huashanlunjian.glbrender.render.asset.ModelClipSet].
 * [exactClipNames] requires an exact match and disables the single-clip fallback for this rule.
 */
data class AnimStateRule(
    val id: String,
    val clipKeys: List<String>,
    val loop: LoopMode,
    val priority: Int,
    val exactClipNames: Boolean = false,
    val test: (LocomotionSnapshot) -> Boolean,
)

/**
 * Stateless, priority-bucketed, first-match-wins animation selector.
 * Lower [AnimStateRule.priority] wins; ties preserve registration order.
 */
class AnimationTable(states: List<AnimStateRule>) {
    private val ordered: List<AnimStateRule> = states.sortedBy { it.priority }

    val states: List<AnimStateRule>
        get() = ordered

    fun select(snapshot: LocomotionSnapshot): AnimStateRule? = ordered.firstOrNull { it.test(snapshot) }
}

/** Stock humanoid locomotion and life-state table shared across NPCs and players. */
object AnimationTables {
    const val PRIORITY_HIGHEST = 0
    const val PRIORITY_HIGH = 1
    const val PRIORITY_NORMAL = 2
    const val PRIORITY_LOW = 3
    const val PRIORITY_LOWEST = 4

    private const val WALK_THRESHOLD = 0.05f
    private const val POSE_MOVE_THRESHOLD = 0.01f

    val DEFAULT_HUMANOID: AnimationTable by lazy { defaultHumanoid() }

    fun defaultHumanoid(): AnimationTable = AnimationTable(
        listOf(
            AnimStateRule("death", listOf("death", "die"), LoopMode.HOLD_ON_LAST_FRAME, PRIORITY_HIGHEST) {
                it.isDeadOrDying
            },
            AnimStateRule("onHorse", listOf("horse"), LoopMode.LOOP, PRIORITY_HIGH) {
                it.vehicle == VehicleKind.HORSE
            },
            AnimStateRule("onPig", listOf("pig"), LoopMode.LOOP, PRIORITY_HIGH) {
                it.vehicle == VehicleKind.PIG
            },
            AnimStateRule("onBoat", listOf("boat"), LoopMode.LOOP, PRIORITY_HIGH) {
                it.vehicle == VehicleKind.BOAT
            },
            AnimStateRule("ride", listOf("ride", "sit"), LoopMode.LOOP, PRIORITY_HIGH) {
                it.vehicle == VehicleKind.OTHER
            },
            AnimStateRule("sleep", listOf("sleep", "lay", "lying"), LoopMode.LOOP, PRIORITY_HIGH) {
                it.isSleeping
            },
            AnimStateRule("hurt", listOf("hurt", "attack"), LoopMode.PLAY_ONCE, PRIORITY_NORMAL) {
                it.hurtTime > 0
            },
            AnimStateRule("swim", listOf("swim"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isSwimming
            },
            AnimStateRule("crawl", listOf("crawl"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isCrawling && it.limbSwingAmount > POSE_MOVE_THRESHOLD
            },
            AnimStateRule("crawlIdle", listOf("crawl", "prone"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isCrawling
            },
            AnimStateRule("climbUp", listOf("climb", "climbing"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isClimbing && it.climbDirection > 0
            },
            AnimStateRule("climbDown", listOf("climb", "climbing"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isClimbing && it.climbDirection < 0
            },
            AnimStateRule("climb", listOf("climb", "climbing"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.isClimbing
            },
            AnimStateRule("fly", listOf("fly"), LoopMode.LOOP, PRIORITY_NORMAL, exactClipNames = true) {
                it.usesFlyingMovement && it.vehicle == VehicleKind.NONE && !it.onGround && !it.isInWater
            },
            AnimStateRule("jump", listOf("jump"), LoopMode.LOOP, PRIORITY_NORMAL) {
                it.vehicle == VehicleKind.NONE && !it.onGround && !it.isInWater
            },
            AnimStateRule("sneak", listOf("sneak", "crouch", "sneaking"), LoopMode.LOOP, PRIORITY_LOW) {
                it.isCrouching && it.limbSwingAmount > POSE_MOVE_THRESHOLD
            },
            AnimStateRule("sneakIdle", listOf("sneak", "crouch", "sneaking"), LoopMode.LOOP, PRIORITY_LOW) {
                it.isCrouching
            },
            AnimStateRule("sprint", listOf("sprint", "run", "jog"), LoopMode.LOOP, PRIORITY_LOW) {
                it.isSprinting
            },
            AnimStateRule("walk", listOf("walk"), LoopMode.LOOP, PRIORITY_LOW) {
                it.limbSwingAmount > WALK_THRESHOLD
            },
            AnimStateRule("idle", listOf("idle", "stand", "breathing"), LoopMode.LOOP, PRIORITY_LOWEST) {
                true
            },
        ),
    )
}
