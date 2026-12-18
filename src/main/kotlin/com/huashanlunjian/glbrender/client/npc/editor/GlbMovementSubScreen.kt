package com.huashanlunjian.glbrender.client.npc.editor

import com.huashanlunjian.glbrender.client.ui.core.UiFormatters
import com.huashanlunjian.glbrender.client.ui.kit.PanelScreen
import com.huashanlunjian.glbrender.client.ui.kit.UiTheme
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.movement.MovementMediumRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementPatternRegistry
import com.huashanlunjian.glbrender.npc.movement.MovementPatterns
import com.huashanlunjian.glbrender.npc.movement.PatrolPathConfig
import com.huashanlunjian.glbrender.npc.movement.SpeedProfile
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy

/**
 * CustomNPC `SubGuiNpcMovement` analogue powered by Wave B1's universal movement registries:
 * edits movement medium (Ground/Flying/Swimming/+addons), movement pattern (Standing/Wandering/Patrol Path/+addons),
 * 4-mode standing policy & orientation, walking range, fractional speed, smooth return-home, and patrol waypoints.
 */
class GlbMovementSubScreen(
    private val ai: GlbNpcAi,
    private var wander: Boolean,
    private val onAiCommit: () -> Unit,
    private val onWanderCommit: (Boolean) -> Unit,
    private val npcPositionSupplier: () -> Waypoint? = { null },
    private val playerPositionSupplier: () -> Waypoint? = { null },
    onNavigateBack: () -> Unit,
) : PanelScreen("Movement", UiTheme.SUB_PANEL_W, UiTheme.SUB_PANEL_H, onNavigateBack) {

    private val aiForm = form.withAutoCommit { onAiCommit() }

    override fun buildContent() {
        val media = MovementMediumRegistry.all()
        val mediaLabels = media.map { it.displayName }.toTypedArray()
        val mediaIndex = media.indexOfFirst { it.wireId == ai.movementMedium }.coerceAtLeast(0)

        val patterns = MovementPatternRegistry.all()
        val patternLabels = patterns.map { it.displayName }.toTypedArray()
        val effectivePatternWire = if (!wander && ai.movingType == MovementPatterns.WANDERING) {
            MovementPatterns.STANDING
        } else {
            ai.movingType
        }
        val patternIndex = patterns.indexOfFirst { it.wireId == effectivePatternWire }.coerceAtLeast(0)

        // Left column: core universal locomotion settings.
        var y = 30
        label(16, y + 5, "Medium")
        aiForm.cycle(104, y, 102, mediaLabels, mediaIndex) { idx ->
            ai.movementMedium = media[idx].wireId
        }
        y += 24
        label(16, y + 5, "Pattern")
        form.cycle(104, y, 102, patternLabels, patternIndex) { idx ->
            val selectedWire = patterns[idx].wireId
            ai.movingType = selectedWire
            onAiCommit()
            val shouldWander = selectedWire == MovementPatterns.WANDERING
            if (wander != shouldWander) {
                wander = shouldWander
                onWanderCommit(wander)
            }
        }
        y += 24
        label(16, y + 5, "Standing")
        aiForm.cycle(104, y, 102, StandingPolicy.DISPLAY_NAMES, ai.standingPolicy().wireId) { idx ->
            ai.standingType = idx
        }
        y += 24
        label(16, y + 5, "Orientation")
        aiForm.floatStepper(104, y, 102, ai.orientation, 15f, 0f, 345f, 0) { ai.orientation = it }
        y += 24
        label(16, y + 5, "Range")
        aiForm.intStepper(104, y, 102, ai.walkingRange, 1, 1, GlbNpcAi.MAX_WALKING_RANGE) { ai.walkingRange = it }
        y += 24
        label(16, y + 5, "Speed")
        aiForm.floatStepper(
            104,
            y,
            102,
            ai.effectiveMoveSpeed(),
            0.5f,
            SpeedProfile.MIN_SPEED_UNITS,
            SpeedProfile.MAX_SPEED_UNITS,
            1,
        ) { ai.setFractionalSpeed(it) }

        // Right column: smooth return-home & patrol path builder.
        var ry = 30
        label(220, ry + 5, "Smooth return")
        aiForm.toggle(316, ry, 88, ai.smoothReturn) { ai.smoothReturn = it }
        ry += 24
        label(220, ry + 5, "Return timeout")
        aiForm.intStepper(
            316,
            ry,
            88,
            ai.returnTimeoutSeconds,
            5,
            GlbNpcAi.MIN_RETURN_TIMEOUT_SECONDS,
            GlbNpcAi.MAX_RETURN_TIMEOUT_SECONDS,
        ) { ai.returnTimeoutSeconds = it }
        ry += 28
        label(220, ry + 2, "Patrol Path (${ai.movingPath.size}/${PatrolPathConfig.MAX_WAYPOINTS})", UiTheme.COLOR_SECTION)
        ry += 18
        label(220, ry + 5, "Route mode")
        aiForm.cycle(316, ry, 88, GlbNpcAi.PATROL_MODE_OPTIONS, ai.movingPattern) { ai.movingPattern = it }
        ry += 24
        label(220, ry + 5, "Node pause")
        aiForm.intStepper(316, ry, 88, ai.movingPause, 10, 0, PatrolPathConfig.MAX_PAUSE_TICKS) { ai.movingPause = it }
        ry += 24
        form.button(220, ry, 62, "+ NPC", active = ai.movingPath.size < PatrolPathConfig.MAX_WAYPOINTS) {
            appendWaypoint(npcPositionSupplier())
        }
        form.button(286, ry, 62, "+ My Pos", active = ai.movingPath.size < PatrolPathConfig.MAX_WAYPOINTS) {
            appendWaypoint(playerPositionSupplier())
        }
        form.button(352, ry, 52, "Clear", active = ai.movingPath.isNotEmpty()) {
            ai.movingPath = emptyList()
            onAiCommit()
            rebuildWidgets()
        }

        // Footer summary.
        val summary = if (ai.movingPath.isEmpty()) {
            "Patrol: no waypoints yet. Use + NPC / + My Pos to record path."
        } else {
            val preview = ai.movingPath.takeLast(2).joinToString(" -> ") { wp ->
                "(${UiFormatters.fixed(wp.x.toFloat(), 1)}, ${UiFormatters.fixed(wp.y.toFloat(), 1)}, ${UiFormatters.fixed(wp.z.toFloat(), 1)})"
            }
            "Last waypoints: $preview"
        }
        hint(16, 188, summary)
        hint(16, 202, "Speed 5.0 = vanilla walk (0.25/t). Standing locks facing when idle.")
    }

    private fun appendWaypoint(point: Waypoint?) {
        if (point == null || !point.isFinite() || ai.movingPath.size >= PatrolPathConfig.MAX_WAYPOINTS) return
        ai.movingPath = ai.movingPath + point
        if (ai.movingType != MovementPatterns.PATROL_PATH) {
            ai.movingType = MovementPatterns.PATROL_PATH
        }
        onAiCommit()
        rebuildWidgets()
    }
}
