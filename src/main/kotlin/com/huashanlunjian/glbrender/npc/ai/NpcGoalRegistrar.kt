package com.huashanlunjian.glbrender.npc.ai

import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.entity.ai.goal.GoalSelector

/**
 * Canonical goal priority table shared across all NPC components.
 *
 * Lower numbers have higher priority (vanilla `GoalSelector` convention). Keeping priorities in one place
 * lets each component register its own goals while guaranteeing deterministic arbitration across components.
 */
object NpcGoalPriority {
    const val FLOAT = 0
    const val SIT = 1
    const val TACTIC = 2
    const val ATTACK = 3
    const val LEAP = 4
    const val PANIC = 5
    const val FLEE = 6
    const val ROLE = 7
    const val FOLLOW = 8
    const val JOB = 9
    const val RETURN_HOME = 10
    const val DOOR = 11
    const val SHELTER = 12
    const val WANDER = 13
    const val LOOK_PLAYER = 14
    const val RANDOM_LOOK = 15

    // Target selector priorities.
    const val TARGET_ROLE = 0
    const val TARGET_GUARD = 1
    const val TARGET_FACTION = 2
    const val TARGET_JOB = 3
}

/**
 * Thin registration handle passed to each [com.huashanlunjian.glbrender.npc.component.NpcComponent.registerGoals]
 * so components declare their own AI goals without touching `GlbNpc` directly.
 */
class NpcGoalRegistrar(
    private val goalSelector: GoalSelector,
    private val targetSelector: GoalSelector,
) {
    fun addGoal(priority: Int, goal: Goal) {
        goalSelector.addGoal(priority, goal)
    }

    fun addTargetGoal(priority: Int, goal: Goal) {
        targetSelector.addGoal(priority, goal)
    }
}
