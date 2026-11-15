package com.huashanlunjian.glbrender.npc

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

/**
 * The NPC's behavior seam: action intents are recorded here (walk to a point, follow an entity, hold, look at
 * something, perform a one-shot), applied once per tick after the AI has run, and queried by the goals. Scripts are
 * the first caller; the goal set consults [movementClaimed] and stands down while a claim exists, which is the same
 * contract the old `scriptedMovement` flag expressed — now with an actual vocabulary behind it, so a future AI goal or
 * scene director can drive the NPC through these verbs instead of poking navigation directly.
 *
 * Movement claims are persistent on purpose: [moveTo] keeps the claim after arrival ("stand where I arrived"),
 * [follow] keeps it until the target is lost or [release] is called, and [hold] stays claimed too. A staged scene must
 * not be taken over by wander/combat the moment it stops walking; [release] is the single hand-back.
 *
 * One-shot actions ([perform]) are the exception to that persistence: they carry their own length and hand back
 * automatically when it runs out, because a performance that never ends is a frozen NPC.
 *
 * Server-side only, not thread-safe: scripts, goals and [tick] all run on the server thread.
 */
class GlbNpcBehavior(private val npc: GlbNpc) {

    private enum class MoveKind { AI, HOLD, GOTO, FOLLOW }

    private var kind = MoveKind.AI
    private var target: Vec3? = null
    private var followTarget: Entity? = null
    private var speed = 1.0
    private var repathCooldown = 0

    private var lookPoint: Vec3? = null
    private var lookEntity: Entity? = null

    private var action: GlbAction? = null
    private var actionTicks = 0
    private var actionRooted = false

    /** True while a non-AI intent owns locomotion; every AI goal that holds the MOVE flag bows out until [release]. */
    val movementClaimed: Boolean get() = kind != MoveKind.AI

    /** True while something keeps the head turned. Look intents are independent of the movement claim. */
    val lookClaimed: Boolean get() = lookPoint != null || lookEntity != null

    /** The one-shot action currently playing, or null when the locomotion table owns the pose. */
    val currentAction: String? get() = action?.id

    /** True while a claimed intent still has somewhere to go (holding, or an arrived leg, reads as false). */
    val isMoving: Boolean
        get() = when (kind) {
            MoveKind.GOTO -> target != null
            MoveKind.FOLLOW -> {
                val entity = followTarget
                entity != null && !entity.isRemoved && npc.distanceToSqr(entity) > FOLLOW_STOP_SQR
            }
            else -> false
        }

    // ---- Movement verbs ----

    /** Walks to a point and then holds it. Issued once per leg; the claim survives arrival. */
    fun moveTo(x: Double, y: Double, z: Double, speed: Double = 1.0) {
        if (npc.level().isClientSide || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        kind = MoveKind.GOTO
        target = Vec3(x, y, z)
        followTarget = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        repathCooldown = 0
        npc.navigation.moveTo(x, y, z, this.speed)
    }

    /** Keeps closing in on [entity], standing still once inside the stop distance, until [release] or another verb. */
    fun follow(entity: Entity, speed: Double = 1.0) {
        if (npc.level().isClientSide || entity === npc || entity.level() !== npc.level()) return
        kind = MoveKind.FOLLOW
        followTarget = entity
        target = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        repathCooldown = 0
        npc.navigation.moveTo(entity, this.speed)
    }

    /** Stops the current path and stands, still owning locomotion (the AI keeps waiting for [release]). */
    fun hold() {
        if (npc.level().isClientSide) return
        kind = MoveKind.HOLD
        target = null
        followTarget = null
        repathCooldown = 0
        npc.navigation.stop()
    }

    /** Hands locomotion and look back to the AI, and stops any performance still playing. */
    fun release() {
        clearAction()
        kind = MoveKind.AI
        target = null
        followTarget = null
        repathCooldown = 0
        lookPoint = null
        lookEntity = null
        // Drop the leftover route so the first AI goal can pick its own without a half-finished leg.
        if (!npc.level().isClientSide) npc.navigation.stop()
    }

    // ---- One-shot actions ----

    /**
     * Plays [raw] as a one-shot, replacing whatever action was running. Returns false for a blank/oversized name or
     * on the client. The action expires on its own after its registered length; a rooted one ([GlbAction.roots])
     * takes locomotion over for the duration and hands it back to the AI when it ends, so a dance is not walked out
     * of by wander. A non-rooted one leaves movement alone, which is what lets a gesture play while walking.
     */
    fun perform(raw: String): Boolean {
        if (npc.level().isClientSide) return false
        val resolved = GlbNpcActions.resolve(raw) ?: return false
        if (resolved.roots) {
            actionRooted = true
            kind = MoveKind.HOLD
            target = null
            followTarget = null
            repathCooldown = 0
            npc.navigation.stop()
        }
        // A non-rooted follow-up keeps an existing hold: chaining dance -> attack must not let wander walk the NPC
        // away mid-sequence. The hold ends when the chain does (or on cancelAction/release).
        action = resolved
        actionTicks = resolved.ticks
        npc.entityData.set(GlbNpcActions.DATA_ACTION, resolved.id)
        npc.entityData.set(GlbNpcActions.DATA_ACTION_EPOCH, npc.entityData.get(GlbNpcActions.DATA_ACTION_EPOCH) + 1)
        return true
    }

    /** Stops the current performance early, handing locomotion back if the action had taken it. */
    fun cancelAction() {
        val rooted = actionRooted
        clearAction()
        if (rooted) release()
    }

    private fun clearAction() {
        action = null
        actionTicks = 0
        actionRooted = false
        if (!npc.level().isClientSide) npc.entityData.set(GlbNpcActions.DATA_ACTION, "")
    }

    // ---- Look verbs ----

    /** Keeps the head turned toward the point until another look verb or [release]. */
    fun lookAt(x: Double, y: Double, z: Double) {
        if (npc.level().isClientSide || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        lookEntity = null
        lookPoint = Vec3(x, y, z)
        npc.lookControl.setLookAt(x, y, z)
    }

    /** Keeps the head turned toward [entity] until it is removed, another look verb or [release]. */
    fun lookAt(entity: Entity) {
        if (npc.level().isClientSide) return
        lookPoint = null
        lookEntity = entity
        npc.lookControl.setLookAt(entity, LOOK_SPEED, LOOK_SPEED)
    }

    // ---- Per-tick application ----

    /**
     * Called right after `super.tick()` so the behavior has the last word each tick: the AI (goal selector + look
     * control) runs inside `super.tick()`, and a goal being interrupted by a claim calls `navigation.stop()` in its
     * own `stop()`. Without re-issuing here, a `moveTo` issued once would be erased on the following tick.
     */
    fun tick() {
        tickAction()
        if (movementClaimed) maintainMovement()
        maintainLook()
    }

    /**
     * Counts the performance down server-side. The client does not track the length: it plays the clip while the
     * synced id is set and returns to the locomotion table when the server clears it, so there is one clock and no
     * per-tick sync.
     */
    private fun tickAction() {
        if (action == null) return
        if (npc.isDeadOrDying) {
            cancelAction()
            return
        }
        actionTicks--
        if (actionTicks <= 0) cancelAction()
    }

    private fun maintainMovement() {
        if (npc.isDeadOrDying) return
        when (kind) {
            MoveKind.GOTO -> maintainGoto()
            MoveKind.FOLLOW -> maintainFollow()
            MoveKind.AI, MoveKind.HOLD -> {}
        }
    }

    private fun maintainGoto() {
        val target = target ?: return
        if (repathCooldown > 0) {
            repathCooldown--
            return
        }
        if (npc.distanceToSqr(target) <= ARRIVE_SQR) {
            this.target = null
            return
        }
        if (npc.navigation.isInProgress) return
        npc.navigation.moveTo(target.x, target.y, target.z, speed)
        // Unreachable target: do not recompute a failing path every tick.
        if (!npc.navigation.isInProgress) repathCooldown = GOTO_REPATH_RETRY
    }

    private fun maintainFollow() {
        val entity = followTarget
        if (entity == null || entity.isRemoved || !entity.isAlive) {
            // Lost the target: stand in place but keep the claim, so the script still owns the NPC.
            followTarget = null
            npc.navigation.stop()
            return
        }
        if (npc.distanceToSqr(entity) <= FOLLOW_STOP_SQR) {
            if (npc.navigation.isInProgress) npc.navigation.stop()
            return
        }
        if (repathCooldown > 0) {
            repathCooldown--
            return
        }
        if (npc.navigation.isInProgress) return
        npc.navigation.moveTo(entity, speed)
        if (!npc.navigation.isInProgress) repathCooldown = FOLLOW_REPATH_RETRY
    }

    private fun maintainLook() {
        val entity = lookEntity
        if (entity != null) {
            if (entity.isRemoved) lookEntity = null
            else npc.lookControl.setLookAt(entity, LOOK_SPEED, LOOK_SPEED)
            return
        }
        val point = lookPoint ?: return
        npc.lookControl.setLookAt(point.x, point.y, point.z)
    }

    private companion object {
        /** Vanilla mobs path at ~1.0; anything above this is a scene shortcut, not a walk. */
        const val MIN_SPEED = 0.05
        const val MAX_SPEED = 5.0

        /** A scripted walk counts as arrived within 1.5 blocks of the requested point. */
        const val ARRIVE_SQR = 1.5 * 1.5
        /** Ticks between attempts when a target has no path (no pathfinding every tick). */
        const val GOTO_REPATH_RETRY = 20
        /** Follow re-paths at this cadence while out of range. */
        const val FOLLOW_REPATH_RETRY = 10
        /** Follow stands once inside three blocks, matching the AI follow goal. */
        const val FOLLOW_STOP_SQR = 3.0 * 3.0
        /** Degrees per tick the look control may turn toward a claimed target. */
        const val LOOK_SPEED = 30f
    }
}
