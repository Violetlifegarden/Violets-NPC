package com.huashanlunjian.glbrender.npc.component

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcInventory
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.combat.LootModes
import com.huashanlunjian.glbrender.npc.combat.NpcRespawnClock
import com.huashanlunjian.glbrender.npc.combat.RespawnClockMath
import com.huashanlunjian.glbrender.npc.combat.RestingCorpsePolicy
import com.huashanlunjian.glbrender.npc.movement.SurfaceProjection
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.Mth
import net.minecraft.world.ContainerHelper
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3

/**
 * Pure-JVM spawn-cycle rules shared by [NpcLifecycleComponent] and headless tests.
 */
object LifecycleRules {
    fun respawns(spawnCycle: Int): Boolean =
        spawnCycle != GlbNpcStats.SPAWN_NO && spawnCycle != GlbNpcStats.SPAWN_NATURALLY

    fun spawnAllowedNow(spawnCycle: Int, isDay: Boolean): Boolean = when (spawnCycle) {
        GlbNpcStats.SPAWN_DAY -> isDay
        GlbNpcStats.SPAWN_NIGHT -> !isDay
        else -> true
    }

    fun despawnsNaturally(spawnCycle: Int): Boolean =
        spawnCycle == GlbNpcStats.SPAWN_NATURALLY
}

/**
 * Owns NPC storage persistence, extended death loot drops ([LootModes]), delayed corpse hiding,
 * resting-corpse collision removal ([RestingCorpsePolicy]), monotonic game-tick respawning ([NpcRespawnClock]),
 * ground-projected respawn positioning, and natural distance despawn opt-in.
 */
class NpcLifecycleComponent(private val npc: GlbNpc) : NpcComponent {
    override val id: String = ID

    private var respawnDueClockTick = 0L
    private var hiddenCorpse = false

    fun isRestingCorpse(): Boolean {
        val stats = npc.data.combat.stats
        return RestingCorpsePolicy.isRestingCorpse(
            isDead = npc.isDeadOrDying,
            respawns = LifecycleRules.respawns(stats.spawnCycle),
            corpseNoCollision = stats.corpseNoCollision,
        )
    }

    override fun onClientTick(npc: GlbNpc) {
        if (npc.deathTime > 0 && npc.health > 0f) {
            npc.deathTime = 0
        }
    }

    override fun onDie(npc: GlbNpc, source: DamageSource) {
        if (npc.level().isClientSide) return
        npc.combat.resetCombatState()
        dropConfiguredLoot(npc)
        val stats = npc.data.combat.stats
        val serverLevel = npc.level() as? ServerLevel
        if (serverLevel != null && LifecycleRules.respawns(stats.spawnCycle)) {
            val now = NpcRespawnClock.currentTick(serverLevel)
            respawnDueClockTick = RespawnClockMath.computeDueTick(now, stats.respawnTime)
        }
        if (RestingCorpsePolicy.shouldHideCorpse(stats.hideKilledBody, deathTicks = 0, hideDelayTicks = stats.corpseHideDelay)) {
            hiddenCorpse = true
            npc.isInvisible = true
        }
        npc.syncHitboxGeometry()
    }

    fun handleDeathTick(superTickDeath: () -> Unit, clearDeadFlag: () -> Unit) {
        if (npc.level().isClientSide) {
            if (npc.deathTime < DEATH_TICKS) npc.deathTime++
            return
        }
        val stats = npc.data.combat.stats
        if (!LifecycleRules.respawns(stats.spawnCycle)) {
            superTickDeath()
            return
        }
        npc.deathTime++
        if (!hiddenCorpse && RestingCorpsePolicy.shouldHideCorpse(stats.hideKilledBody, npc.deathTime, stats.corpseHideDelay)) {
            hiddenCorpse = true
            npc.isInvisible = true
        }
        val serverLevel = npc.level() as? ServerLevel ?: return
        val currentClockTick = NpcRespawnClock.currentTick(serverLevel)
        if (respawnDueClockTick <= 0L && npc.deathTime >= DEATH_TICKS) {
            respawnDueClockTick = RespawnClockMath.computeDueTick(currentClockTick, stats.respawnTime)
        }
        if (npc.deathTime >= DEATH_TICKS &&
            RespawnClockMath.isReadyToRespawn(
                currentTick = currentClockTick,
                dueTick = respawnDueClockTick,
                spawnAllowedNow = LifecycleRules.spawnAllowedNow(stats.spawnCycle, serverLevel.isDay),
            )
        ) {
            respawnNpc(clearDeadFlag)
        }
    }

    fun shouldDespawnNaturally(): Boolean =
        LifecycleRules.despawnsNaturally(npc.data.combat.stats.spawnCycle)

    override fun save(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        val inventoryTag = CompoundTag()
        ContainerHelper.saveAllItems(inventoryTag, npc.storage.items, registries)
        tag.put(KEY_INVENTORY, inventoryTag)
        if (respawnDueClockTick > 0L) {
            tag.putLong(KEY_RESPAWN_DUE_CLOCK, respawnDueClockTick)
        }
        if (hiddenCorpse) {
            tag.putBoolean(KEY_HIDDEN_CORPSE, true)
        }
    }

    override fun load(npc: GlbNpc, tag: CompoundTag, registries: HolderLookup.Provider) {
        npc.storage.clearContent()
        if (tag.contains(KEY_INVENTORY)) {
            ContainerHelper.loadAllItems(tag.getCompound(KEY_INVENTORY), npc.storage.items, registries)
        }
        respawnDueClockTick = if (tag.contains(KEY_RESPAWN_DUE_CLOCK)) tag.getLong(KEY_RESPAWN_DUE_CLOCK) else 0L
        hiddenCorpse = tag.getBoolean(KEY_HIDDEN_CORPSE)
    }

    private fun respawnNpc(clearDeadFlag: () -> Unit) {
        npc.deathTime = 0
        clearDeadFlag()
        respawnDueClockTick = 0L
        if (hiddenCorpse) {
            hiddenCorpse = false
            npc.isInvisible = false
        }
        npc.remainingFireTicks = 0
        npc.hurtTime = 0
        npc.target = null
        npc.combat.resetCombatState()
        npc.movement.cancelReturnHome()
        npc.navigation.stop()
        npc.isSprinting = false
        npc.deltaMovement = Vec3.ZERO
        npc.health = npc.maxHealth

        // Ground-projected home anchor teleport on respawn (prevents CNPC's +1.0 vertical respawn hop).
        val home = npc.movement.homeAnchor()
        if (home != null && npc.data.ai.ai.returnToStart) {
            val hx = home.x + 0.5
            val hz = home.z + 0.5
            val hy = SurfaceProjection.projectGroundY(npc.level(), hx, home.y.toDouble(), hz)
            npc.setPos(hx, hy, hz)
        }

        npc.combat.applyCombatStats(npc)
        npc.syncHitboxGeometry()
    }

    private fun dropConfiguredLoot(npc: GlbNpc) {
        val level = npc.level()
        val loot = npc.data.combat.loot
        val mode = npc.data.combat.stats.lootMode
        for (index in 0 until GlbNpcInventory.LOOT_SLOTS) {
            val storageIndex = GlbNpcInventory.LOOT_START + index
            val stack = npc.storage.getItem(storageIndex)
            if (stack.isEmpty || npc.random.nextFloat() * 100f >= loot.chance(index)) continue
            val dropped = stack.copy()
            npc.storage.setItem(storageIndex, ItemStack.EMPTY)
            val spawnX: Double
            val spawnY: Double
            val spawnZ: Double
            val velX: Double
            val velY: Double
            val velZ: Double
            when (mode) {
                LootModes.AT_FEET -> {
                    spawnX = npc.x
                    spawnY = npc.y + 0.1
                    spawnZ = npc.z
                    velX = 0.0
                    velY = 0.0
                    velZ = 0.0
                }
                LootModes.SPREAD -> {
                    spawnX = npc.x + (npc.random.nextDouble() * 2.0 - 1.0)
                    spawnY = npc.y + 0.2
                    spawnZ = npc.z + (npc.random.nextDouble() * 2.0 - 1.0)
                    velX = 0.0
                    velY = 0.0
                    velZ = 0.0
                }
                LootModes.BURST -> {
                    spawnX = npc.x
                    spawnY = npc.y + npc.eyeHeight * 0.6
                    spawnZ = npc.z
                    val angle = npc.random.nextFloat() * 2f * Math.PI.toFloat()
                    velX = (-Mth.sin(angle) * 0.65).toDouble()
                    velY = 0.35 + npc.random.nextDouble() * 0.25
                    velZ = (Mth.cos(angle) * 0.65).toDouble()
                }
                else -> {
                    spawnX = npc.x
                    spawnY = npc.y - 0.3 + npc.eyeHeight
                    spawnZ = npc.z
                    val speed = npc.random.nextFloat() * 0.5f
                    val angle = npc.random.nextFloat() * 2f * Math.PI.toFloat()
                    velX = (-Mth.sin(angle) * speed).toDouble()
                    velY = 0.2
                    velZ = (Mth.cos(angle) * speed).toDouble()
                }
            }
            val itemEntity = ItemEntity(level, spawnX, spawnY, spawnZ, dropped)
            itemEntity.setPickUpDelay(40)
            itemEntity.setDeltaMovement(velX, velY, velZ)
            level.addFreshEntity(itemEntity)
        }
    }

    companion object {
        const val ID = "lifecycle"
        private const val DEATH_TICKS = 20
        private const val KEY_INVENTORY = "GlbInventory"
        private const val KEY_RESPAWN_DUE_CLOCK = "GlbRespawnDueClock"
        private const val KEY_HIDDEN_CORPSE = "GlbHiddenCorpse"
    }
}
