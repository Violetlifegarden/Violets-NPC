package com.huashanlunjian.glbrender.npc.builder

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.rolejob.JobIds
import com.huashanlunjian.glbrender.npc.rolejob.NpcJobDescriptor
import com.huashanlunjian.glbrender.npc.rolejob.NpcWorkJob
import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.world.damagesource.DamageSource

/** The saved site is fixed in world space. The world itself is the progress record on reload. */
class BuilderJob : NpcWorkJob {
    override val id = JobIds.BUILDER
    private var config = BuilderConfig()
    private var marker: BlockPos? = null
    private var dimension = ""
    private var resources: ResourceManager? = null
    private var cells: List<NpcBlueprint.Cell> = emptyList()
    private var navigation: NpcWorkNavigation? = null
    private var cursor = 0
    private var matched = 0
    private var placed = 0
    private var problem: String? = null
    private var retryAt = 0L
    private var placeAfter = 0L
    private var finished = false
    private var message = "Paused"

    override fun applyConfig(npc: GlbNpc, config: CompoundTag) {
        val next = BuilderConfig.fromTag(config)
        if (this.config == next) return
        if (this.config.siteRevision != next.siteRevision) marker = null
        this.config = next
        resetPlan()
        if (next.enabled) markSite(npc)
    }

    private fun markSite(npc: GlbNpc) {
        if (marker != null) return
        marker = npc.blockPosition().immutable()
        dimension = npc.level().dimension().location().toString()
    }

    private fun resetPlan() {
        interruptWork()
        cells = emptyList()
        startPass()
        finished = false
        retryAt = 0L
        message = if (config.enabled) "Waiting to start" else "Paused"
    }

    private fun startPass() {
        cursor = 0
        matched = 0
        placed = 0
        problem = null
    }

    override fun onServerTick(npc: GlbNpc) {
        if (!config.enabled) return
        val level = npc.level() as? ServerLevel ?: return
        // New resource manager on /reload, including when a previously missing blueprint is installed.
        if (resources !== level.server.resourceManager) {
            resources = level.server.resourceManager
            resetPlan()
        }
        markSite(npc)
        if (level.dimension().location().toString() != dimension) {
            interruptWork()
            message = "Site is in $dimension"
        }
    }

    override fun wantsWork(npc: GlbNpc): Boolean = config.enabled && !finished && marker != null &&
        resources != null && npc.level().dimension().location().toString() == dimension && npc.level().gameTime >= retryAt

    override fun workTick(npc: GlbNpc) {
        val level = npc.level() as? ServerLevel ?: return
        val base = marker ?: return
        val origin = base.offset(config.offsetX, config.offsetY, config.offsetZ)
        if (cells.isEmpty() && !loadCells(base, origin)) return
        // Cheap readbacks may be batched. At most one approach or placement is issued in a tick.
        repeat(READS_PER_TICK) {
            if (cursor == cells.size) {
                finishPass(level.gameTime)
                return
            }
            val cell = cells[cursor]
            val pos = origin.offset(cell.offset)
            if (!level.isInWorldBounds(pos) || !level.worldBorder.isWithinBounds(pos)) {
                defer(pos, "Outside build area")
            } else if (!level.isLoaded(pos)) {
                defer(pos, "Chunk unloaded")
            } else {
                val actual = level.getBlockState(pos)
                when {
                    cell.matches(actual) -> {
                        matched++
                        cursor++
                    }
                    !actual.isAir && !actual.canBeReplaced() -> defer(pos, "Occupied")
                    !NpcBlockPlacement.hasSupport(npc, pos) -> defer(pos, "Missing support")
                    else -> {
                        workAt(npc, level, pos, cell)
                        return
                    }
                }
            }
        }
    }

    private fun workAt(npc: GlbNpc, level: ServerLevel, pos: BlockPos, cell: NpcBlueprint.Cell) {
        val nav = navigation ?: NpcWorkNavigation(npc, config.flying).also { navigation = it }
        when (nav.approach(pos)) {
            WorkApproach.MOVING -> message = "Seeking work position at ${pos.toShortString()}"
            WorkApproach.UNREACHABLE -> defer(pos, "No reachable work position")
            WorkApproach.READY -> {
                if (level.gameTime < placeAfter) return
                val result = NpcBlockPlacement.tryPlace(npc, pos, cell.state)
                if (result != NpcBlockPlacement.Result.PLACED && result != NpcBlockPlacement.Result.ALREADY_MATCHES) {
                    defer(pos, result.name.lowercase().replace('_', ' '))
                    return
                }
                if (!cell.matches(level.getBlockState(pos))) {
                    defer(pos, "State changed after placement")
                    return
                }
                matched++
                if (result == NpcBlockPlacement.Result.PLACED) placed++
                cursor++
                placeAfter = level.gameTime + PLACE_INTERVAL
                message = "Building at ${pos.toShortString()}"
            }
        }
    }

    private fun loadCells(base: BlockPos, origin: BlockPos): Boolean {
        val manager = resources ?: return false
        try {
            val id = ResourceLocation.tryParse(config.blueprint) ?: throw IllegalArgumentException("Invalid blueprint ID")
            val blueprint = NpcBlueprint.load(manager, id)
            // Lay the far side of each storey first, leaving the approach side open as long as possible.
            cells = blueprint.cells.sortedWith(compareBy<NpcBlueprint.Cell> { it.offset.y }
                .thenByDescending { origin.offset(it.offset).distSqr(base) })
        } catch (ex: IllegalArgumentException) {
            message = ex.message ?: "Invalid blueprint"
            finished = true
            return false
        }
        return true
    }

    private fun defer(pos: BlockPos, why: String) {
        problem = problem ?: "$why at ${pos.toShortString()}"
        message = "$why at ${pos.toShortString()}"
        cursor++
    }

    private fun finishPass(now: Long) {
        interruptWork()
        if (matched == cells.size && placed == 0) {
            finished = true
            message = "Complete"
            return
        }
        val blocked = placed == 0
        message = if (blocked) "Waiting ($matched/${cells.size} correct). $problem" else "Checking the site again"
        retryAt = if (blocked) now + BLOCKED_RETRY else now + 1
        startPass()
    }

    override fun interruptWork() {
        navigation?.close()
        navigation = null
    }

    override fun workStatus(): String = buildString {
        append("Builder: ").append(message)
        if (cursor != 0 && !finished) append(" ($matched/${cells.size} checked correct)")
        marker?.let { append(" | Site ").append(it.offset(config.offsetX, config.offsetY, config.offsetZ).toShortString()) }
    }

    override fun onDie(npc: GlbNpc, source: DamageSource) = interruptWork()
    override fun onDetach(npc: GlbNpc) = interruptWork()

    override fun saveState(tag: CompoundTag, registries: HolderLookup.Provider) {
        marker?.let {
            tag.putLong("Marker", it.asLong())
            tag.putString("Dimension", dimension)
            tag.putInt("SiteRevision", config.siteRevision)
        }
    }

    override fun loadState(tag: CompoundTag, registries: HolderLookup.Provider) {
        if (tag.contains("Marker") && tag.getInt("SiteRevision") == config.siteRevision && tag.getString("Dimension").isNotBlank()) {
            marker = BlockPos.of(tag.getLong("Marker"))
            dimension = tag.getString("Dimension")
            resetPlan()
        }
    }

    companion object {
        private const val READS_PER_TICK = 24
        private const val PLACE_INTERVAL = 6L
        private const val BLOCKED_RETRY = 100L

        fun writeConfig(config: BuilderConfig) = config.toTag()
        val DESCRIPTOR = NpcJobDescriptor(JobIds.BUILDER, JobIds.WIRE_BUILDER, "Builder Robot", 110, true,
            defaultConfig = { BuilderConfig().toTag() }, sanitizeConfig = { BuilderConfig.fromTag(it).toTag() }, factory = ::BuilderJob)
    }
}
