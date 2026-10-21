package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.npc.net.SyncScriptConsolePacket
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component

/**
 * The client-only actions the common entity/network code needs, exposed as injectable hooks so neither ever references
 * `net.minecraft.client`. The client bootstrap sets them; on a dedicated server they stay null and the matching
 * interactions simply do nothing, which is correct there.
 */
object GlbNpcClientHooks {
    /** Opens the dialog screen for [npcName] walking [lines]. Set only under the client dist. */
    var openDialog: ((npcName: Component, lines: List<String>) -> Unit)? = null

    /**
     * Opens the talk chooser for the NPC's bound world dialogs ([dialogIds], resolved from the client cache). If none of
     * them exist any more, the implementation can fall back to [fallbackLines] (the inline `config.dialogLines`).
     */
    var openDialogChooser: ((npcName: Component, dialogIds: List<Int>, fallbackLines: List<String>) -> Unit)? = null

    /** Applies a world-data snapshot ([com.huashanlunjian.glbrender.npc.net.SyncWorldDataPacket]) to the client cache. */
    var applyWorldData: ((CompoundTag) -> Unit)? = null

    /**
     * Delivers a script console reply ([SyncScriptConsolePacket]) to the open console screen, if any. The screen
     * filters on the entity id, so a late reply for a previously viewed NPC is ignored.
     */
    var applyScriptConsole: ((SyncScriptConsolePacket) -> Unit)? = null

    /**
     * Hands a scripted camera shot ([ScriptCameraPacket]) to the client controller. Applied per frame by the camera
     * hook, so a shot survives as long as the controller holds it.
     */
    var applyCamera: ((ScriptCameraPacket) -> Unit)? = null

    /**
     * Hands a lens update ([ScriptCameraLensPacket]) to the client controller: FOV, roll and obstacle avoidance. Split
     * from [applyCamera] because the lens outlives a shot and each field is optional.
     */
    var applyCameraLens: ((ScriptCameraLensPacket) -> Unit)? = null

    /** Stores a transient stage effect ([ScriptEffectPacket]) for the client renderer to draw. */
    var applyEffect: ((ScriptEffectPacket) -> Unit)? = null
}
