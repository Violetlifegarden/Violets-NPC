package com.huashanlunjian.glbrender.npc.movement

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.ai.GlbPatrolPathGoal
import com.huashanlunjian.glbrender.npc.ai.GlbWanderGoal
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.behavior.BehaviorDescriptor
import com.huashanlunjian.glbrender.npc.behavior.BehaviorRegistry
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.goal.Goal
import net.minecraft.world.phys.Vec3

/**
 * Pluggable physical locomotion medium (Ground, Flying, Swimming, or custom addon media).
 *
 * Encapsulates navigation/MoveControl installation, speed attribute synchronization, and mounted travel physics
 * so adding a new traversal medium never requires editing [GlbNpc] or [com.huashanlunjian.glbrender.npc.component.NpcMovementComponent].
 */
interface MovementMediumAdapter {
    /** Whether ground-surface damped final approach applies in this medium. */
    val supportsGroundFinalApproach: Boolean

    /** Installs the medium's `PathNavigation`, `MoveControl`, and gravity flags onto [npc]. */
    fun install(npc: GlbNpc, ai: GlbNpcAi)

    /** Applies [profile] onto the medium's speed attributes (`MOVEMENT_SPEED`, `FLYING_SPEED`, `SWIM_SPEED`). */
    fun syncSpeed(npc: GlbNpc, profile: SpeedProfile)

    /** Handles mounted travel for one tick when [rider] steers [npc] (`mountControl == true`). */
    fun handleMountTravel(
        npc: GlbNpc,
        rider: LivingEntity,
        riderJumping: Boolean,
        jumpReady: Boolean,
        input: Vec3,
        superTravel: (Vec3) -> Unit,
    ): Boolean
}

data class MovementMediumDescriptor(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
    val adapter: MovementMediumAdapter,
) : BehaviorDescriptor

/**
 * Global extensible registry of NPC movement media (Ground / Flying / Swimming + addons).
 */
object MovementMediumRegistry {
    const val BUILTIN_MODULE = "glbrender:builtin_media"

    private val registry = BehaviorRegistry<MovementMediumDescriptor>(MovementMedia.ID_GROUND)

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registry.registerModule(
            BUILTIN_MODULE,
            listOf(
                MovementMediumDescriptor(
                    id = MovementMedia.ID_GROUND,
                    wireId = MovementMedia.GROUND,
                    displayName = "Ground",
                    order = 100,
                    adapter = GroundMovementMedium,
                ),
                MovementMediumDescriptor(
                    id = MovementMedia.ID_FLYING,
                    wireId = MovementMedia.FLYING,
                    displayName = "Flying",
                    order = 200,
                    adapter = FlyingMovementMedium,
                ),
                MovementMediumDescriptor(
                    id = MovementMedia.ID_SWIMMING,
                    wireId = MovementMedia.SWIMMING,
                    displayName = "Swimming",
                    order = 300,
                    adapter = SwimmingMovementMedium,
                ),
            ),
        )
    }

    fun register(moduleId: String, descriptor: MovementMediumDescriptor): Boolean =
        registry.register(moduleId, descriptor)

    fun unregisterModule(moduleId: String): Boolean = registry.unregisterModule(moduleId)

    fun resolve(wireId: Int): MovementMediumDescriptor =
        registry.resolveByWireId(wireId) ?: error("No movement media registered")

    fun resolveById(id: String): MovementMediumDescriptor =
        registry.resolve(id) ?: error("No movement media registered")

    fun all(): List<MovementMediumDescriptor> = registry.all()

    fun displayNames(): Array<String> = registry.displayNames()

    fun indexOfWireId(wireId: Int): Int = registry.indexOfWireId(wireId)
}

/**
 * Pluggable autonomous AI movement pattern (Standing, Wandering, Patrol Path, or custom addon patterns).
 */
interface MovementPatternStrategy {
    /** Creates the priority-paired AI goals that self-gate on this pattern being selected. */
    fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>>
}

data class MovementPatternDescriptor(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
    val strategy: MovementPatternStrategy,
) : BehaviorDescriptor

/**
 * Global extensible registry of autonomous NPC movement patterns (Standing / Wandering / Patrol Path + addons).
 */
object MovementPatternRegistry {
    const val BUILTIN_MODULE = "glbrender:builtin_patterns"

    private val registry = BehaviorRegistry<MovementPatternDescriptor>(MovementPatterns.ID_WANDERING)

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registry.registerModule(
            BUILTIN_MODULE,
            listOf(
                MovementPatternDescriptor(
                    id = MovementPatterns.ID_STANDING,
                    wireId = MovementPatterns.STANDING,
                    displayName = "Standing",
                    order = 100,
                    strategy = object : MovementPatternStrategy {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> = emptyList()
                    },
                ),
                MovementPatternDescriptor(
                    id = MovementPatterns.ID_WANDERING,
                    wireId = MovementPatterns.WANDERING,
                    displayName = "Wandering",
                    order = 200,
                    strategy = object : MovementPatternStrategy {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> =
                            listOf(NpcGoalPriority.WANDER to GlbWanderGoal(npc))
                    },
                ),
                MovementPatternDescriptor(
                    id = MovementPatterns.ID_PATROL_PATH,
                    wireId = MovementPatterns.PATROL_PATH,
                    displayName = "Patrol Path",
                    order = 300,
                    strategy = object : MovementPatternStrategy {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> =
                            listOf(NpcGoalPriority.WANDER to GlbPatrolPathGoal(npc))
                    },
                ),
            ),
        )
    }

    fun register(moduleId: String, descriptor: MovementPatternDescriptor): Boolean =
        registry.register(moduleId, descriptor)

    fun unregisterModule(moduleId: String): Boolean = registry.unregisterModule(moduleId)

    fun resolve(wireId: Int): MovementPatternDescriptor =
        registry.resolveByWireId(wireId) ?: error("No movement patterns registered")

    fun all(): List<MovementPatternDescriptor> = registry.all()

    fun displayNames(): Array<String> = registry.displayNames()

    fun indexOfWireId(wireId: Int): Int = registry.indexOfWireId(wireId)
}
