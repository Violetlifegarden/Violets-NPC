package com.huashanlunjian.glbrender.npc.combat

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.ai.NpcGoalPriority
import com.huashanlunjian.glbrender.npc.behavior.BehaviorDescriptor
import com.huashanlunjian.glbrender.npc.behavior.BehaviorRegistry
import net.minecraft.world.entity.ai.goal.Goal
import java.util.EnumSet

/**
 * Pluggable combat tactical strategy interface (Wave B2).
 *
 * New tactics (e.g. Hit&Run, Ambush, Stalk, Kiting) register into [TacticalStrategyRegistry]
 * without modifying [GlbNpc], [com.huashanlunjian.glbrender.npc.component.NpcCombatComponent], or the editor UI.
 */
interface TacticalStrategyAdapter {
    /** Creates priority-paired tactical AI goals self-gating on this strategy being active. */
    fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>>
}

data class TacticalStrategyDescriptor(
    override val id: String,
    override val wireId: Int,
    override val displayName: String,
    override val order: Int,
    val adapter: TacticalStrategyAdapter,
) : BehaviorDescriptor

/**
 * Global extensible registry of NPC combat tactical strategies.
 */
object TacticalStrategyRegistry {
    const val BUILTIN_MODULE = "glbrender:builtin_tactics"

    private val registry = BehaviorRegistry<TacticalStrategyDescriptor>(TacticalTypes.ID_DEFAULT)

    init {
        registerBuiltins()
    }

    fun registerBuiltins() {
        registry.registerModule(
            BUILTIN_MODULE,
            listOf(
                TacticalStrategyDescriptor(
                    id = TacticalTypes.ID_DEFAULT,
                    wireId = TacticalTypes.DEFAULT,
                    displayName = "Default",
                    order = 100,
                    adapter = object : TacticalStrategyAdapter {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> = emptyList()
                    },
                ),
                TacticalStrategyDescriptor(
                    id = TacticalTypes.ID_DODGE,
                    wireId = TacticalTypes.DODGE,
                    displayName = "Dodge",
                    order = 200,
                    adapter = object : TacticalStrategyAdapter {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> =
                            listOf(NpcGoalPriority.TACTIC to GlbDodgeTacticGoal(npc))
                    },
                ),
                TacticalStrategyDescriptor(
                    id = TacticalTypes.ID_ORBIT,
                    wireId = TacticalTypes.ORBIT,
                    displayName = "Orbit",
                    order = 300,
                    adapter = object : TacticalStrategyAdapter {
                        override fun createGoals(npc: GlbNpc): List<Pair<Int, Goal>> =
                            listOf(NpcGoalPriority.TACTIC to GlbOrbitTacticGoal(npc))
                    },
                ),
            ),
        )
    }

    fun register(moduleId: String, descriptor: TacticalStrategyDescriptor): Boolean =
        registry.register(moduleId, descriptor)

    fun unregisterModule(moduleId: String): Boolean = registry.unregisterModule(moduleId)

    fun resolve(wireId: Int): TacticalStrategyDescriptor =
        registry.resolveByWireId(wireId) ?: error("No tactical strategies registered")

    fun all(): List<TacticalStrategyDescriptor> = registry.all()

    fun displayNames(): Array<String> = registry.displayNames()

    fun indexOfWireId(wireId: Int): Int = registry.indexOfWireId(wireId)
}

/**
 * Built-in Dodge tactic: periodically sidesteps/zigzags laterally around the target when inside `tacticalRadius`,
 * keeping eyes locked on the target.
 */
class GlbDodgeTacticGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE))
    }

    private var strafeSign = 1
    private var maneuverTicks = 0
    private var cooldownTicks = 0

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        val stats = npc.data.combat.stats
        if (stats.tacticalType != TacticalTypes.DODGE) return false
        if (cooldownTicks > 0) {
            cooldownTicks--
            return false
        }
        val target = npc.target ?: return false
        if (!target.isAlive) return false
        val radius = stats.tacticalRadius.toDouble()
        return npc.distanceToSqr(target) <= radius * radius
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        val target = npc.target ?: return false
        return target.isAlive && maneuverTicks > 0 && npc.data.combat.stats.tacticalType == TacticalTypes.DODGE
    }

    override fun start() {
        val target = npc.target ?: return
        strafeSign = if (npc.random.nextBoolean()) 1 else -1
        maneuverTicks = MANEUVER_TICKS
        val radius = npc.data.combat.stats.tacticalRadius.toDouble()
        val dest = TacticalMath.computeDodgePoint(
            npcX = npc.x,
            npcY = npc.y,
            npcZ = npc.z,
            targetX = target.x,
            targetZ = target.z,
            preferredRadius = radius,
            stepDistance = STEP_DISTANCE,
            strafeSign = strafeSign,
        )
        npc.navigation.moveTo(dest.x, dest.y, dest.z, SPEED)
    }

    override fun tick() {
        maneuverTicks--
        npc.target?.let { npc.lookControl.setLookAt(it, 30f, 30f) }
    }

    override fun stop() {
        cooldownTicks = COOLDOWN_TICKS
        maneuverTicks = 0
    }

    private companion object {
        const val MANEUVER_TICKS = 16
        const val COOLDOWN_TICKS = 24
        const val STEP_DISTANCE = 3.5
        const val SPEED = 1.15
    }
}

/**
 * Built-in Orbit tactic: circles the target in ±15° steps at `tacticalRadius` while keeping line-of-sight.
 */
class GlbOrbitTacticGoal(private val npc: GlbNpc) : Goal() {
    init {
        setFlags(EnumSet.of(Goal.Flag.MOVE))
    }

    private var clockwise = true
    private var stepTicks = 0
    private var cooldownTicks = 0

    override fun canUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        val stats = npc.data.combat.stats
        if (stats.tacticalType != TacticalTypes.ORBIT) return false
        if (cooldownTicks > 0) {
            cooldownTicks--
            return false
        }
        val target = npc.target ?: return false
        if (!target.isAlive) return false
        val maxRange = (stats.tacticalRadius + 4).toDouble()
        return npc.distanceToSqr(target) <= maxRange * maxRange
    }

    override fun canContinueToUse(): Boolean {
        if (npc.controls.movementClaimed || npc.movement.isMovementPaused()) return false
        val target = npc.target ?: return false
        return target.isAlive && stepTicks > 0 && npc.data.combat.stats.tacticalType == TacticalTypes.ORBIT
    }

    override fun start() {
        if (npc.random.nextInt(4) == 0) clockwise = !clockwise
        stepTicks = ORBIT_DURATION_TICKS
        issueOrbitStep()
    }

    override fun tick() {
        stepTicks--
        val target = npc.target ?: return
        npc.lookControl.setLookAt(target, 30f, 30f)
        if (stepTicks % REISSUE_INTERVAL == 0 || npc.navigation.isDone) {
            issueOrbitStep()
        }
    }

    override fun stop() {
        cooldownTicks = COOLDOWN_TICKS
        stepTicks = 0
    }

    private fun issueOrbitStep() {
        val target = npc.target ?: return
        val radius = npc.data.combat.stats.tacticalRadius.toDouble()
        val dest = TacticalMath.computeOrbitPoint(
            npcX = npc.x,
            npcY = npc.y,
            npcZ = npc.z,
            targetX = target.x,
            targetZ = target.z,
            orbitRadius = radius,
            clockwise = clockwise,
        )
        npc.navigation.moveTo(dest.x, dest.y, dest.z, SPEED)
    }

    private companion object {
        const val ORBIT_DURATION_TICKS = 30
        const val REISSUE_INTERVAL = 10
        const val COOLDOWN_TICKS = 20
        const val SPEED = 1.1
    }
}
