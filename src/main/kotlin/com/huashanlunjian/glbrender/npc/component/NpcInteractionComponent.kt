package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientUiEvent
import com.huashanlunjian.glbrender.net.transport.NpcEditSessions
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcMenu
import com.huashanlunjian.glbrender.npc.event.NpcEventBus
import com.huashanlunjian.glbrender.npc.movement.NpcInteractPolicy
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.MenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.UseAnim

/**
 * Owns main-hand player interaction dispatch:
 * - Sneak + right-click: opens the CustomNPC-style editor menu on the server and binds an [NpcEditSessions] entry.
 * - Usable-item priority ([NpcInteractPolicy]): bows/food/potions/shields pass through cleanly when not sneaking.
 * - Plain right-click: speaks the interact line, fires [NpcEventBus.fireInteract], and publishes client dialog UI events.
 */
class NpcInteractionComponent : NpcComponent {
    override val id: String = ID

    override fun onInteract(npc: GlbNpc, player: Player, hand: InteractionHand): InteractionResult {
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS
        }
        val held = player.getItemInHand(hand)
        if (NpcInteractPolicy.shouldYieldToItemUse(
                itemPriorityEnabled = npc.data.ai.ai.interactItemPriority,
                isSneaking = player.isSecondaryUseActive,
                isEditorItem = false,
                hasUseAnimation = !held.isEmpty && held.useAnimation != UseAnim.NONE,
            )
        ) {
            return InteractionResult.PASS
        }
        if (player.isSecondaryUseActive) {
            if (!npc.level().isClientSide && player is ServerPlayer) {
                NpcEditSessions.open(player, npc)
                player.openMenu(
                    object : MenuProvider {
                        override fun getDisplayName(): Component = Component.translatable("screen.glbrender.npc_editor")
                        override fun createMenu(windowId: Int, inv: Inventory, p: Player): AbstractContainerMenu =
                            GlbNpcMenu(windowId, npc, inv)
                    },
                    { buf -> buf.writeInt(npc.id) },
                )
                return InteractionResult.CONSUME
            }
            return InteractionResult.sidedSuccess(npc.level().isClientSide)
        }
        // Let the active Role (e.g. Follower, Trader, Transporter) handle plain interaction before fallback dialog.
        npc.roleJob.onPlayerInteract(player, hand)?.let { return it }
        if (!npc.level().isClientSide) {
            npc.dialogueVoice.sayLine(GlbNpcAdvanced.LINE_INTERACT, player)
            NpcEventBus.fireInteract(npc, player)
        }
        if (npc.level().isClientSide) {
            val name = npc.displayName ?: Component.translatable(npc.type.descriptionId)
            val social = npc.data.social
            val dialogIds = social.advanced.boundDialogIds()
            if (dialogIds.isNotEmpty()) {
                ClientEventDispatcher.publish(ClientUiEvent.OpenDialogChooser(name, dialogIds, social.dialogLines))
                return InteractionResult.SUCCESS
            }
            val lines = social.dialogLines
            if (lines.isNotEmpty()) {
                ClientEventDispatcher.publish(ClientUiEvent.OpenDialog(name, lines))
                return InteractionResult.SUCCESS
            }
        }
        return InteractionResult.PASS
    }

    companion object {
        const val ID = "interaction"
    }
}
