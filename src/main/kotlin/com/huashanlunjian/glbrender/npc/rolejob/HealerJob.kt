package com.huashanlunjian.glbrender.npc.rolejob

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.component.FactionRules
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player

/**
 * Concrete Wave B3 Job vertical slice: periodic AoE Healer / Support aura NPC.
 *
 * Exercises the B3 Job contract + MC 1.21.1 `BuiltInRegistries.MOB_EFFECT.getHolder(...)` (`Holder<MobEffect>`) +
 * faction/owner ally-vs-enemy filtering via pure-JVM [HealerJobRules].
 */
class HealerJob : NpcJob {
    override val id: String = JobIds.HEALER

    private var config = HealerConfig()
    private var cooldownTicks = 0

    override fun applyConfig(npc: GlbNpc, config: CompoundTag) {
        this.config = readConfig(config)
    }

    override fun onDetach(npc: GlbNpc) {
        cooldownTicks = 0
    }

    override fun onServerTick(npc: GlbNpc) {
        if (npc.isDeadOrDying || npc.movement.isMovementPaused()) return
        val serverLevel = npc.level() as? ServerLevel ?: return
        if (++cooldownTicks < config.intervalTicks) return
        cooldownTicks = 0

        val mode = config.resolvedTargetMode()
        val effectHolder = config.effectId.takeIf { it.isNotBlank() }?.let { raw ->
            ResourceLocation.tryParse(raw)?.let { rl -> BuiltInRegistries.MOB_EFFECT.getHolder(rl).orElse(null) }
        }
        val healAmt = config.healAmount
        if (effectHolder == null && healAmt <= 0f) return

        val npcFaction = npc.data.social.advanced.faction
        val ownerId = npc.roleJob.ownerUuid()
        val box = npc.boundingBox.inflate(config.range.toDouble())
        val candidates = serverLevel.getEntitiesOfClass(LivingEntity::class.java, box) { it.isAlive }

        for (target in candidates) {
            val isOwner = ownerId != null && target.uuid == ownerId
            val otherFaction = if (target is GlbNpc) target.data.social.advanced.faction else 0
            val isSameFaction = target is GlbNpc && FactionRules.sharesFaction(npcFaction, otherFaction)
            val isRivalFaction = target is GlbNpc && FactionRules.isRivalFaction(npcFaction, otherFaction)
            val affect = HealerJobRules.shouldAffect(
                mode = mode,
                isSelf = target === npc,
                isOwner = isOwner,
                isSameFaction = isSameFaction,
                isRivalFaction = isRivalFaction,
                isPlayer = target is Player,
                isHostileMob = target is Enemy,
            )
            if (!affect) continue
            if (healAmt > 0f && mode != HealerTargetMode.ENEMIES) {
                target.heal(healAmt)
            }
            if (effectHolder != null) {
                target.addEffect(
                    MobEffectInstance(effectHolder, config.durationSeconds * 20, config.amplifier, true, true),
                    npc,
                )
            }
        }
    }

    companion object {
        const val KEY_RANGE = "Range"
        const val KEY_INTERVAL = "IntervalTicks"
        const val KEY_TARGET_MODE = "TargetMode"
        const val KEY_EFFECT_ID = "EffectId"
        const val KEY_DURATION_SEC = "DurationSec"
        const val KEY_AMPLIFIER = "Amplifier"
        const val KEY_HEAL_AMOUNT = "HealAmount"

        fun writeConfig(cfg: HealerConfig): CompoundTag = CompoundTag().also { tag ->
            val clean = cfg.coerced()
            tag.putInt(KEY_RANGE, clean.range)
            tag.putInt(KEY_INTERVAL, clean.intervalTicks)
            tag.putInt(KEY_TARGET_MODE, clean.targetMode)
            tag.putString(KEY_EFFECT_ID, clean.effectId)
            tag.putInt(KEY_DURATION_SEC, clean.durationSeconds)
            tag.putInt(KEY_AMPLIFIER, clean.amplifier)
            tag.putFloat(KEY_HEAL_AMOUNT, clean.healAmount)
        }

        fun readConfig(tag: CompoundTag): HealerConfig {
            val defaults = HealerConfig()
            return HealerConfig(
                range = if (tag.contains(KEY_RANGE)) tag.getInt(KEY_RANGE) else defaults.range,
                intervalTicks = if (tag.contains(KEY_INTERVAL)) tag.getInt(KEY_INTERVAL) else defaults.intervalTicks,
                targetMode = if (tag.contains(KEY_TARGET_MODE)) tag.getInt(KEY_TARGET_MODE) else defaults.targetMode,
                effectId = if (tag.contains(KEY_EFFECT_ID)) tag.getString(KEY_EFFECT_ID) else defaults.effectId,
                durationSeconds = if (tag.contains(KEY_DURATION_SEC)) tag.getInt(KEY_DURATION_SEC) else defaults.durationSeconds,
                amplifier = if (tag.contains(KEY_AMPLIFIER)) tag.getInt(KEY_AMPLIFIER) else defaults.amplifier,
                healAmount = if (tag.contains(KEY_HEAL_AMOUNT)) tag.getFloat(KEY_HEAL_AMOUNT) else defaults.healAmount,
            ).coerced()
        }

        val DESCRIPTOR = NpcJobDescriptor(
            id = JobIds.HEALER,
            wireId = JobIds.WIRE_HEALER,
            displayName = "Healer",
            order = 100,
            hasEditor = true,
            defaultConfig = { writeConfig(HealerConfig()) },
            sanitizeConfig = { writeConfig(readConfig(it)) },
            factory = { HealerJob() },
        )
    }
}
