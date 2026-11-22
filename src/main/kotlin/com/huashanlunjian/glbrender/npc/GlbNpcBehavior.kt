package com.huashanlunjian.glbrender.npc

import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.pathfinder.Path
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
 * The claim persisting is not the same as the leg still running: [moveState] separates walking from the two ways a leg
 * can end, so a script can wait for the end and then cue the next beat instead of guessing how long a walk takes.
 *
 * One-shot actions ([perform]) are the exception to that persistence: they carry their own length and hand back
 * automatically when it runs out, because a performance that never ends is a frozen NPC.
 *
 * Server-side only, not thread-safe: scripts, goals and [tick] all run on the server thread.
 */
class GlbNpcBehavior(private val npc: GlbNpc) {

    /**
     * What locomotion is doing, as one readable value. A scripted leg has two distinct endings — [ARRIVED] (the route
     * ran out, we are as close as pathfinding gets) and [BLOCKED] (no route could be found at all) — because a scene
     * must be able to continue on either instead of waiting forever for a destination it can never reach.
     */
    enum class MoveState { AI, HOLD, WALK, ARRIVED, BLOCKED, FOLLOW }

    private enum class MoveKind { AI, HOLD, GOTO, FOLLOW }

    private var kind = MoveKind.AI
    private var target: Vec3? = null
    private var followTarget: Entity? = null
    private var speed = 1.0
    private var repathCooldown = 0

    private var arriveSqr = ARRIVE_RADIUS * ARRIVE_RADIUS

    /**
     * The exact path object this leg installed. Identity matters: `PathNavigation.stop()` (called by any interrupted
     * AI goal's `stop()`) nulls the navigation's path without the leg being over, while a path that ran to its end
     * stays installed and reads `isDone`. Comparing the object is the only way to tell those two apart.
     */
    private var issuedPath: Path? = null
    private var gotoRetries = 0
    private var blocked = false

    private var route: List<Vec3> = emptyList()
    private var routeCursor = 0
    private var routeMode = PATH_ONCE
    private var routeSpeed = 1.0
    private var routeRadius = ARRIVE_RADIUS
    private var routeForward = true

    private var followStopSqr = FOLLOW_STOP_SQR

    private var lookPoint: Vec3? = null
    private var lookEntity: Entity? = null

    private var facingTarget: Float? = null
    private var facingEntity: Entity? = null
    private var facingCurrent = 0f
    private var facingStep = DEFAULT_FACE_STEP

    private var action: GlbAction? = null
    private var actionTicks = 0
    private var actionRooted = false

    /** True while a non-AI intent owns locomotion; every AI goal that holds the MOVE flag bows out until [release]. */
    val movementClaimed: Boolean get() = kind != MoveKind.AI

    /** True while something keeps the head turned. Look intents are independent of the movement claim. */
    val lookClaimed: Boolean get() = lookPoint != null || lookEntity != null

    /**
     * True while a script owns the body's orientation. Independent of the movement claim, so an actor can hold a
     * facing while walking (or stand and face the audience while the AI is released).
     */
    val facingClaimed: Boolean get() = facingTarget != null || facingEntity != null

    /**
     * True while a script owns where the actor points, head or body. The idle look goals read this and bow out:
     * without it they re-aim the head every tick and a staged orientation never holds.
     */
    val headClaimed: Boolean get() = lookClaimed || facingClaimed

    /** The one-shot action currently playing, or null when the locomotion table owns the pose. */
    val currentAction: String? get() = action?.id

    /** Where locomotion stands right now; the value a script waits on with `stage.until`. */
    val moveState: MoveState
        get() = when (kind) {
            MoveKind.AI -> MoveState.AI
            MoveKind.HOLD -> MoveState.HOLD
            MoveKind.FOLLOW -> MoveState.FOLLOW
            MoveKind.GOTO -> when {
                blocked -> MoveState.BLOCKED
                target != null -> MoveState.WALK
                else -> MoveState.ARRIVED
            }
        }

    /**
     * Blocks still between the NPC and the last leg's requested point when that leg ended. Pathfinding stops at a node
     * centre, so a tight [moveTo] radius is a request rather than a guarantee; this is how a script tells a clean mark
     * from one it should correct with a teleport.
     */
    var arriveError: Double = 0.0
        private set

    /** Which point of a [walkPath] route is being walked, or -1 when no route is running. */
    val routeIndex: Int get() = if (route.isEmpty()) -1 else routeCursor

    /** True while a claimed intent still has somewhere to go (holding, or an ended leg, reads as false). */
    val isMoving: Boolean
        get() = when (moveState) {
            MoveState.WALK -> true
            MoveState.FOLLOW -> {
                val entity = followTarget
                entity != null && !entity.isRemoved && npc.distanceToSqr(entity) > followStopSqr
            }
            else -> false
        }

    // ---- Movement verbs ----

    /**
     * Walks to a point and then holds it. Issued once per leg; the claim survives arrival.
     *
     * [radius] is how close counts as arrived — the leg also ends when the route runs out, so a small radius asks
     * pathfinding for a tighter mark instead of promising one (read [arriveError] for what it actually achieved).
     */
    fun moveTo(x: Double, y: Double, z: Double, speed: Double = 1.0, radius: Double = ARRIVE_RADIUS) {
        if (npc.level().isClientSide || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        clearRoute()
        startLeg(Vec3(x, y, z), speed, radius)
    }

    /**
     * Walks a multi-point route, starting the next leg as each one ends. [mode] is [PATH_ONCE], [PATH_LOOP] or
     * [PATH_PINGPONG]. A looping route never ends, so it never reports [MoveState.ARRIVED] — end it with [hold].
     * Returns false for an empty route or on the client.
     */
    fun walkPath(
        points: List<Vec3>,
        speed: Double = 1.0,
        mode: Int = PATH_ONCE,
        radius: Double = ARRIVE_RADIUS,
    ): Boolean {
        if (npc.level().isClientSide || points.isEmpty()) return false
        route = points.toList()
        routeCursor = 0
        routeMode = mode
        routeSpeed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        routeRadius = if (radius.isFinite()) radius.coerceIn(MIN_ARRIVE_RADIUS, MAX_ARRIVE_RADIUS) else ARRIVE_RADIUS
        routeForward = true
        startLeg(route[0], routeSpeed, routeRadius)
        return true
    }

    /**
     * Makes the NPC jump once through the vanilla jump control. Does not force a clip: the animation table already
     * selects the airborne row from `onGround`, so forcing one here would suppress it.
     */
    fun jump(): Boolean {
        if (npc.level().isClientSide || !npc.onGround()) return false
        npc.jumpControl.jump()
        return true
    }

    /** How close a follow intent gets before standing, in blocks. Applies to the current and later follows. */
    fun setFollowDistance(blocks: Double) {
        if (npc.level().isClientSide || !blocks.isFinite()) return
        val d = blocks.coerceIn(MIN_FOLLOW_STOP, MAX_FOLLOW_STOP)
        followStopSqr = d * d
    }

    private fun startLeg(point: Vec3, speed: Double, radius: Double) {
        kind = MoveKind.GOTO
        target = point
        followTarget = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val r = if (radius.isFinite()) radius.coerceIn(MIN_ARRIVE_RADIUS, MAX_ARRIVE_RADIUS) else ARRIVE_RADIUS
        arriveSqr = r * r
        resetGoto()
        // `PathNavigation.moveTo` returns a boolean in 1.21.1, not a Path; capture the installed path afterwards.
        issuedPath = if (npc.navigation.moveTo(point.x, point.y, point.z, this.speed)) npc.navigation.path else null
    }

    /** Keeps closing in on [entity], standing still once inside the stop distance, until [release] or another verb. */
    fun follow(entity: Entity, speed: Double = 1.0) {
        if (npc.level().isClientSide || entity === npc || entity.level() !== npc.level()) return
        kind = MoveKind.FOLLOW
        followTarget = entity
        target = null
        this.speed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        clearRoute()
        resetGoto()
        npc.navigation.moveTo(entity, this.speed)
    }

    /** Stops the current path and stands, still owning locomotion (the AI keeps waiting for [release]). */
    fun hold() {
        if (npc.level().isClientSide) return
        kind = MoveKind.HOLD
        target = null
        followTarget = null
        clearRoute()
        resetGoto()
        npc.navigation.stop()
        // A scene that stops a running actor should not leave it jogging in place.
        npc.isSprinting = false
    }

    /** Hands locomotion, look and facing back to the AI, and stops any performance still playing. */
    fun release() {
        clearAction()
        kind = MoveKind.AI
        target = null
        followTarget = null
        clearRoute()
        resetGoto()
        lookPoint = null
        lookEntity = null
        clearFace()
        // Drop the leftover route so the first AI goal can pick its own without a half-finished leg.
        if (!npc.level().isClientSide) {
            npc.navigation.stop()
            npc.isSprinting = false
        }
    }

    /**
     * Runs (true) or walks (false). Vanilla's sprinting flag is one synced bit and it is exactly what the animation
     * table's `run` row tests, so this is the whole "run" verb — a mob gains no ground speed from it, the leg's
     * [speed] still decides that. The claim owns the flag: [hold] and [release] put it back to walking.
     *
     * Pair it with a leg speed that matches the run clip's authored pace (about 3.5 modifier for arms.glb), or the
     * feet slide against the ground.
     */
    fun setSprint(on: Boolean) {
        if (npc.level().isClientSide) return
        npc.isSprinting = on
    }

    private fun resetGoto() {
        repathCooldown = 0
        issuedPath = null
        gotoRetries = 0
        blocked = false
        arriveError = 0.0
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
            hold()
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

    // ---- Facing verbs (which way the body points) ----
    // Vanilla drives yBodyRot from the direction of travel and never syncs it: only yRot/xRot/yHeadRot go over the
    // wire. So a facing claim is re-applied here after the entity tick, and the resulting yaw rides GlbNpc's synced
    // facing value so the client can apply it too. Writing the server field alone would leave every watching client
    // showing the old orientation.

    /** Turns the body to [yaw] degrees (vanilla convention: 0 = +Z, 90 = -X) over [turnTicks]; 0 snaps. */
    fun face(yaw: Double, turnTicks: Int = DEFAULT_FACE_TICKS) {
        if (npc.level().isClientSide || !yaw.isFinite()) return
        beginFacing()
        facingEntity = null
        val target = Mth.wrapDegrees(yaw.toFloat())
        facingTarget = target
        facingStep = stepTo(target, turnTicks)
    }

    /** Turns the body toward the horizontal point ([x],[z]); yaw needs no height. */
    fun facePoint(x: Double, z: Double, turnTicks: Int = DEFAULT_FACE_TICKS) {
        if (npc.level().isClientSide || !x.isFinite() || !z.isFinite()) return
        val yaw = yawTo(x, z) ?: return
        face(yaw.toDouble(), turnTicks)
    }

    /** Keeps the body turned toward [entity], re-aiming as it moves, until it dies, another facing verb or [release]. */
    fun faceEntity(entity: Entity, turnTicks: Int = DEFAULT_FACE_TICKS) {
        if (npc.level().isClientSide || entity === npc || entity.level() !== npc.level()) return
        beginFacing()
        facingEntity = entity
        val target = yawTo(entity.x, entity.z) ?: npc.yBodyRot
        facingTarget = target
        facingStep = stepTo(target, turnTicks)
    }

    /** Hands the body's orientation back to vanilla: direction of travel, then the head clamp. */
    fun clearFace() {
        facingTarget = null
        facingEntity = null
        if (!npc.level().isClientSide) npc.entityData.set(GlbNpc.DATA_FACING, Float.NaN)
    }

    /** Starts a turn from where the body actually is, so a second facing verb does not jump back to a stale yaw. */
    private fun beginFacing() {
        if (!facingClaimed) facingCurrent = npc.yBodyRot
    }

    private fun stepTo(target: Float, turnTicks: Int): Float {
        val ticks = turnTicks.coerceIn(0, MAX_FACE_TICKS)
        if (ticks == 0) return SNAP_FACE_STEP
        val diff = kotlin.math.abs(Mth.degreesDifference(facingCurrent, target))
        return (diff / ticks).coerceAtLeast(MIN_FACE_STEP)
    }

    /** Vanilla's yaw convention, the same one [net.minecraft.world.entity.ai.control.LookControl] aims with. */
    private fun yawTo(x: Double, z: Double): Float? {
        val dx = x - npc.x
        val dz = z - npc.z
        if (kotlin.math.abs(dx) < 1e-5 && kotlin.math.abs(dz) < 1e-5) return null
        return (Math.atan2(dz, dx) * 180.0 / Math.PI - 90.0).toFloat()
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
        if (facingClaimed) maintainFacing()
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

    /**
     * A leg ends on whichever comes first: the NPC is inside the requested radius, or the path it was given ran out.
     * The second case is what makes a leg terminate at all — pathfinding stops at a node centre, so a tight radius can
     * be unreachable even on flat ground, and re-issuing the same route forever would leave the scene waiting.
     *
     * "The path is gone" alone does not mean the leg ended: an AI goal interrupted by the claim calls
     * `navigation.stop()` in its own `stop()`, on the tick after the claim, which would otherwise cancel a leg that
     * just started. Only a path that is still installed and has reached its end counts as finished; a missing path is
     * put back.
     */
    private fun maintainGoto() {
        val target = target ?: return
        if (repathCooldown > 0) {
            repathCooldown--
            return
        }
        if (npc.distanceToSqr(target) <= arriveSqr) {
            finishGoto(target)
            return
        }
        if (npc.navigation.isInProgress) return
        val issued = issuedPath
        if (issued != null) {
            if (npc.navigation.path === issued) {
                // Still installed and no longer in progress: the path walked itself out at a node centre.
                finishGoto(target)
                return
            }
            // Erased (or replaced) before it could run — re-issue below instead of calling the leg finished.
            issuedPath = null
        }
        if (!npc.navigation.moveTo(target.x, target.y, target.z, speed)) {
            // No route at all. Retry a few times (a chunk may still be loading, or a goal may still be settling),
            // then give up loudly rather than recomputing a failing path every tick for the rest of the scene.
            if (++gotoRetries >= MAX_GOTO_RETRIES) {
                blocked = true
                arriveError = Math.sqrt(npc.distanceToSqr(target))
                this.target = null
                // A route cannot continue past a point it has no path to.
                clearRoute()
            } else {
                repathCooldown = GOTO_REPATH_RETRY
            }
            return
        }
        issuedPath = npc.navigation.path
        // A route that is already done means the NPC is standing on the destination node.
        if (npc.navigation.isDone) finishGoto(target)
    }

    private fun finishGoto(target: Vec3) {
        arriveError = Math.sqrt(npc.distanceToSqr(target))
        this.target = null
        issuedPath = null
        gotoRetries = 0
        if (npc.navigation.isInProgress) npc.navigation.stop()
        advanceRoute()
    }

    // ---- Multi-point routes ----
    // A route is just a queue of legs over the same GOTO machinery, so each leg keeps its own arrival/blocked ending
    // and `moveState` only reports ARRIVED once the whole route is done — which is what a scene waits on.

    private fun clearRoute() {
        route = emptyList()
        routeCursor = 0
        routeForward = true
    }

    private fun advanceRoute() {
        if (route.isEmpty()) return
        val next = nextRouteIndex()
        if (next < 0) {
            clearRoute()
            return
        }
        routeCursor = next
        startLeg(route[next], routeSpeed, routeRadius)
    }

    private fun nextRouteIndex(): Int {
        val size = route.size
        if (size <= 1) return -1
        return when (routeMode) {
            PATH_LOOP -> (routeCursor + 1) % size
            PATH_PINGPONG ->
                if (routeForward) {
                    if (routeCursor + 1 < size) routeCursor + 1 else { routeForward = false; routeCursor - 1 }
                } else {
                    if (routeCursor - 1 >= 0) routeCursor - 1 else { routeForward = true; routeCursor + 1 }
                }
            else -> if (routeCursor + 1 < size) routeCursor + 1 else -1
        }
    }

    private fun maintainFollow() {
        val entity = followTarget
        if (entity == null || entity.isRemoved || !entity.isAlive) {
            // Lost the target: stand in place but keep the claim, so the script still owns the NPC.
            followTarget = null
            npc.navigation.stop()
            return
        }
        if (npc.distanceToSqr(entity) <= followStopSqr) {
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

    /**
     * Ramps the body toward the claimed yaw and writes it last, after vanilla's `tickHeadTurn` has already pulled
     * `yBodyRot` toward the direction of travel. The synced value is what lets the client do the same; it only costs a
     * packet while the yaw is actually changing, because SynchedEntityData ignores an equal write.
     */
    private fun maintainFacing() {
        val entity = facingEntity
        if (entity != null) {
            if (entity.isRemoved || !entity.isAlive) {
                clearFace()
                return
            }
            yawTo(entity.x, entity.z)?.let { facingTarget = it }
        }
        val target = facingTarget ?: return
        facingCurrent = rotateTowards(facingCurrent, target, facingStep)
        npc.setYRot(facingCurrent)
        npc.yBodyRot = facingCurrent
        // With a look claim the head belongs to it; otherwise the whole actor faces the same way.
        if (!lookClaimed) npc.setYHeadRot(facingCurrent)
        npc.entityData.set(GlbNpc.DATA_FACING, facingCurrent)
    }

    private fun rotateTowards(current: Float, target: Float, maxStep: Float): Float =
        current + Mth.degreesDifference(current, target).coerceIn(-maxStep, maxStep)

    companion object {
        /** Default arrival tolerance, shared with the script verb so both defaults stay one number. */
        const val ARRIVE_RADIUS = 1.5

        /** Vanilla mobs path at ~1.0; anything above this is a scene shortcut, not a walk. */
        private const val MIN_SPEED = 0.05
        private const val MAX_SPEED = 5.0

        /** A radius below this is finer than a path node; above it, "arrived" stops meaning anything. */
        private const val MIN_ARRIVE_RADIUS = 0.1
        private const val MAX_ARRIVE_RADIUS = 8.0

        /** Ticks between attempts when a target has no path (no pathfinding every tick). */
        private const val GOTO_REPATH_RETRY = 20

        /** Failed route computations before the leg reports BLOCKED instead of retrying for the whole scene. */
        private const val MAX_GOTO_RETRIES = 3

        /** Follow re-paths at this cadence while out of range. */
        private const val FOLLOW_REPATH_RETRY = 10

        /** Follow stands once inside three blocks, matching the AI follow goal. */
        private const val FOLLOW_STOP_SQR = 3.0 * 3.0

        /** Degrees per tick the look control may turn toward a claimed target. */
        private const val LOOK_SPEED = 30f

        /** Default body turn length, shared with the script verb (10 ticks = half a second). */
        const val DEFAULT_FACE_TICKS = 10
        private const val MAX_FACE_TICKS = 200

        /** Route repeat modes, mirroring CustomNPC's moving-pattern vocabulary (walk once / loop / back-and-forth). */
        const val PATH_ONCE = 0
        const val PATH_LOOP = 1
        const val PATH_PINGPONG = 2

        /** Follow stand-off distance limits: closer than this clips into the target, further is not "following". */
        private const val MIN_FOLLOW_STOP = 0.5
        private const val MAX_FOLLOW_STOP = 16.0

        /** A natural turn rate, used until a verb computes its own from the requested turn length. */
        private const val DEFAULT_FACE_STEP = 12f

        /** Keeps a very small requested turn from stalling at a step of zero. */
        private const val MIN_FACE_STEP = 0.01f

        /** Larger than any wrapped difference, so a 0-tick turn lands on the target in one tick. */
        private const val SNAP_FACE_STEP = 360f
    }
}
