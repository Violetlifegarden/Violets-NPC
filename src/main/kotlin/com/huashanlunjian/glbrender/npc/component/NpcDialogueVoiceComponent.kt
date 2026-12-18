package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcLine
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.LivingEntity

/**
 * Pure-JVM dialogue line selector with per-category ordered cursors and `@target` substitution.
 */
class DialogueLinePicker(categoryCount: Int = GlbNpcAdvanced.LINE_COUNT) {
    private val cursors = IntArray(categoryCount)

    fun pick(
        category: Int,
        filled: List<GlbNpcLine>,
        ordered: Boolean,
        randomInt: (bound: Int) -> Int,
    ): GlbNpcLine? {
        if (filled.isEmpty() || category !in cursors.indices) return null
        return if (ordered) {
            val index = Math.floorMod(cursors[category]++, filled.size)
            filled[index]
        } else {
            filled[randomInt(filled.size)]
        }
    }

    fun format(text: String, targetName: String?): String =
        if (targetName == null) text else text.replace("@target", targetName)
}

/**
 * Owns ambient/combat/death/interaction spoken lines, 16-block nearby chat broadcast,
 * and configured idle/hurt/death/step/angry voice sounds.
 */
class NpcDialogueVoiceComponent(private val npc: GlbNpc) : NpcComponent {
    override val id: String = ID

    private val picker = DialogueLinePicker()
    private var worldLineCooldown = 0
    private var npcLineCooldown = 0

    override fun onServerTick(npc: GlbNpc) {
        val advanced = npc.data.social.advanced
        if (worldLineCooldown > 0) worldLineCooldown--
        if (npcLineCooldown > 0) npcLineCooldown--
        if (npc.isDeadOrDying || npc.target != null) return
        if (worldLineCooldown == 0 && advanced.hasLines(GlbNpcAdvanced.LINE_WORLD) &&
            npc.random.nextInt(WORLD_LINE_CHANCE) == 0
        ) {
            worldLineCooldown = WORLD_LINE_COOLDOWN
            sayLine(GlbNpcAdvanced.LINE_WORLD, null)
        }
        if (npcLineCooldown == 0 && advanced.hasLines(GlbNpcAdvanced.LINE_NPC_INTERACT) &&
            npc.random.nextInt(NPC_LINE_CHANCE) == 0
        ) {
            val otherNearby = npc.level().getEntitiesOfClass(GlbNpc::class.java, npc.boundingBox.inflate(NPC_LINE_RANGE))
                .any { it !== npc }
            if (otherNearby) {
                npcLineCooldown = NPC_LINE_COOLDOWN
                sayLine(GlbNpcAdvanced.LINE_NPC_INTERACT, null)
            }
        }
    }

    override fun onAttackHit(npc: GlbNpc, target: LivingEntity) {
        if (npc.level().isClientSide) return
        sayLine(GlbNpcAdvanced.LINE_ATTACK, target)
        playConfiguredSound(npc.data.social.advanced.angrySound, 1.0f, npc.voicePitch)
    }

    override fun onKilledOther(npc: GlbNpc, victim: LivingEntity) {
        sayLine(GlbNpcAdvanced.LINE_KILL, victim)
    }

    override fun onDie(npc: GlbNpc, source: DamageSource) {
        if (!npc.level().isClientSide) {
            sayLine(GlbNpcAdvanced.LINE_KILLED, source.entity as? LivingEntity)
        }
    }

    /** Picks a configured line from [category], broadcasts to nearby players, and plays its sound. */
    fun sayLine(category: Int, target: LivingEntity?) {
        if (npc.level().isClientSide) return
        val advanced = npc.data.social.advanced
        val line = picker.pick(
            category = category,
            filled = advanced.filledLines(category),
            ordered = advanced.orderedLines,
            randomInt = { npc.random.nextInt(it) },
        ) ?: return
        val text = picker.format(line.text, target?.name?.string)
        broadcastNearby(text)
        playConfiguredSound(line.sound, 1.0f, npc.voicePitch)
    }

    /** Sends [text] to every player within 16 blocks (shared by configured lines and scripted `say`). */
    fun broadcastNearby(text: String) {
        if (text.isBlank() || npc.level().isClientSide) return
        val message = Component.literal(text)
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= LINE_RANGE_SQR) {
                player.displayClientMessage(message, false)
            }
        }
    }

    fun ambientSound(): SoundEvent? = resolveSound(npc.data.social.advanced.idleSound)
    fun hurtSound(): SoundEvent? = resolveSound(npc.data.social.advanced.hurtSound)
    fun deathSound(): SoundEvent? = resolveSound(npc.data.social.advanced.deathSound)
    fun stepSound(): SoundEvent? = resolveSound(npc.data.social.advanced.stepSound)
    fun voicePitch(defaultPitch: Float): Float =
        if (npc.data.social.advanced.disablePitch) 1.0f else defaultPitch

    private fun resolveSound(id: String): SoundEvent? {
        if (id.isEmpty()) return null
        val location = ResourceLocation.tryParse(id) ?: return null
        return BuiltInRegistries.SOUND_EVENT.get(location)
    }

    private fun playConfiguredSound(id: String, volume: Float, pitch: Float) {
        resolveSound(id)?.let { npc.playSound(it, volume, pitch) }
    }

    companion object {
        const val ID = "dialogue_voice"
        private const val WORLD_LINE_CHANCE = 1800
        private const val WORLD_LINE_COOLDOWN = 100
        private const val NPC_LINE_CHANCE = 600
        private const val NPC_LINE_COOLDOWN = 600
        private const val NPC_LINE_RANGE = 3.0
        private const val LINE_RANGE_SQR = 16.0 * 16.0
    }
}
