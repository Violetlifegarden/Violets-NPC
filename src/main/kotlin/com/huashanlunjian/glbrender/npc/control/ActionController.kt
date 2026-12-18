package com.huashanlunjian.glbrender.npc.control

import com.huashanlunjian.glbrender.npc.GlbAction
import com.huashanlunjian.glbrender.npc.GlbNpcActions

/** Minimal host contract isolating [ActionController] from Minecraft entities for headless testing. */
interface ActionHost {
    val isClientSide: Boolean
    val isDeadOrDying: Boolean
    fun writeStartedAction(id: String)
    fun writeClearedAction()
}

/**
 * Pure-JVM controller for transient one-shot actions (`perform` / `cancelAction`).
 *
 * A rooted action (such as `dance`) acquires [ControlPriority.ACTION_ROOT] on [ControlChannel.MOVEMENT] and stops
 * locomotion. A chained non-rooted follow-up (`dance -> attack`) keeps the existing root hold until the chain ends
 * or is cancelled; releasing [ControlPriority.ACTION_ROOT] never disturbs a higher-priority [ControlPriority.SCRIPT]
 * claim.
 */
class ActionController(
    private val host: ActionHost,
    private val arbitrator: ControlArbitrator,
    private val locomotion: LocomotionController,
) {
    private var active: GlbAction? = null
    private var remainingTicks = 0
    private var rooted = false

    val currentAction: String?
        get() = active?.id

    val isRooted: Boolean
        get() = rooted

    fun perform(raw: String): Boolean {
        if (host.isClientSide) return false
        val resolved = GlbNpcActions.resolve(raw) ?: return false
        if (resolved.roots) {
            rooted = true
            locomotion.hold(ControlPriority.ACTION_ROOT)
        }
        arbitrator.acquire(ControlChannel.ACTION, ControlPriority.ACTION_ROOT, resolved.id)
        active = resolved
        remainingTicks = resolved.ticks
        host.writeStartedAction(resolved.id)
        return true
    }

    fun cancelAction() {
        val wasRooted = rooted
        clearInternal()
        if (wasRooted) {
            locomotion.release(ControlPriority.ACTION_ROOT)
        }
    }

    /** Clears action state without touching locomotion (used by full [NpcControlHub.release]). */
    fun clearWithoutLocomotionRelease() {
        clearInternal()
    }

    fun tick() {
        if (active == null) return
        if (host.isDeadOrDying) {
            cancelAction()
            return
        }
        remainingTicks--
        if (remainingTicks <= 0) {
            cancelAction()
        }
    }

    private fun clearInternal() {
        active = null
        remainingTicks = 0
        rooted = false
        arbitrator.release(ControlChannel.ACTION, ControlPriority.ACTION_ROOT)
        if (!host.isClientSide) host.writeClearedAction()
    }
}
