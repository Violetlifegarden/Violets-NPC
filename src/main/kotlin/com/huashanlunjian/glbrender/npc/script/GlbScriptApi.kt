package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcBehavior
import com.huashanlunjian.glbrender.npc.GlbNpcConfig
import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.mojang.logging.LogUtils
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.network.PacketDistributor

/**
 * The view of an NPC that scripts receive. Everything is a method (not a Kotlin property) so scripts call it the same
 * way they would call any Java object: `event.getNpc().getDisplayName()`.
 *
 * Deliberately narrow: reads are getters, and every mutation is one of the action verbs below, which write into the
 * behavior seam ([com.huashanlunjian.glbrender.npc.GlbNpcBehavior]) or the script timer table. Scripts never get
 * direct field access, so the AI goals and the scripts obey the same ownership rules.
 */
class GlbScriptNpc(@get:JvmSynthetic internal val npc: GlbNpc) {
    fun getUuid(): String = npc.uuid.toString()

    fun getModelId(): String = npc.modelId.ifEmpty { com.huashanlunjian.glbrender.npc.GlbModels.defaultId.orEmpty() }

    fun getDisplayName(): String {
        npc.displayName?.let { return it.string }
        // Unnamed NPC: resolve the type's translation key (the name tag's "GLB NPC") instead of leaking the key.
        return Language.getInstance().getOrDefault(npc.type.descriptionId)
    }

    fun isAlive(): Boolean = npc.isAlive

    fun getHealth(): Float = npc.health

    fun getMaxHealth(): Float = npc.maxHealth

    fun getX(): Double = npc.x

    fun getY(): Double = npc.y

    fun getZ(): Double = npc.z

    /** Sends [text] to players within 16 blocks, the same range the dialog lines use. */
    fun say(text: String) {
        if (text.isBlank() || npc.level().isClientSide) return
        val message = Component.literal(text)
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= SAY_RANGE_SQR) player.displayClientMessage(message, false)
        }
    }

    // ---- Perception (queries) ----
    // Server-side reads a script branches on: who is nearby, can I see them, how hurt am I, what time is it. Nothing
    // is cached, so these are safe in any event or stage beat; ranges are clamped so a script cannot scan the world.

    /** Health as a fraction of max health (`0..1`) — the usual "is it worth attacking" test. */
    fun getHealthFraction(): Double =
        if (npc.maxHealth <= 0f) 0.0 else (npc.health / npc.maxHealth).toDouble().coerceIn(0.0, 1.0)

    /** World faction id (`0` = none), the same id the Advanced tab assigns. */
    fun getFactionId(): Int = npc.config.advanced.faction

    /** Display name of the world faction, or `""` when factionless. */
    fun getFactionName(): String {
        val id = getFactionId()
        if (id == GlbNpcAdvanced.FACTION_NONE) return ""
        val server = npc.level().server ?: return ""
        return GlbNpcWorldData.get(server).faction(id)?.name ?: ""
    }

    /** Dimension key, e.g. `minecraft:overworld`. */
    fun getDimension(): String = npc.level().dimension().location().toString()

    /** Time of day in ticks (`0` = sunrise, `6000` = noon, `18000` = midnight). */
    fun getDayTime(): Long = Math.floorMod(npc.level().dayTime, TICKS_PER_DAY)

    fun isDaytime(): Boolean = npc.level().isDay

    fun isRaining(): Boolean = npc.level().isRaining

    /** Straight-line distance in blocks to [other]. */
    fun getDistanceTo(other: GlbScriptNpc): Double = Math.sqrt(npc.distanceToSqr(other.npc))

    /** Straight-line distance in blocks to [player]. */
    fun getDistanceTo(player: GlbScriptPlayer): Double = Math.sqrt(npc.distanceToSqr(player.entity))

    /** True when nothing solid blocks the line of sight from this NPC to [other]. */
    fun canSee(other: GlbScriptNpc): Boolean = npc.sensing.hasLineOfSight(other.npc)

    /** True when nothing solid blocks the line of sight from this NPC to [player]. */
    fun canSee(player: GlbScriptPlayer): Boolean = npc.sensing.hasLineOfSight(player.entity)

    /** Living NPCs within [range] blocks (default 16), nearest first, excluding itself. */
    @JvmOverloads
    fun nearbyActors(range: Double = DEFAULT_PERCEPTION_RANGE): Array<GlbScriptNpc> {
        val r = clampRange(range)
        if (r <= 0.0) return emptyArray()
        val rSqr = r * r
        return npc.level()
            .getEntitiesOfClass(GlbNpc::class.java, npc.boundingBox.inflate(r)) {
                it !== npc && it.isAlive && it.distanceToSqr(npc) <= rSqr
            }
            .sortedBy { it.distanceToSqr(npc) }
            .map { GlbScriptNpc(it) }
            .toTypedArray()
    }

    /** Living players within [range] blocks (default 16), nearest first. */
    @JvmOverloads
    fun nearbyPlayers(range: Double = DEFAULT_PERCEPTION_RANGE): Array<GlbScriptPlayer> {
        val r = clampRange(range)
        if (r <= 0.0) return emptyArray()
        val rSqr = r * r
        return npc.level().players()
            .filter { it.isAlive && it.distanceToSqr(npc) <= rSqr }
            .sortedBy { it.distanceToSqr(npc) }
            .map { GlbScriptPlayer(it) }
            .toTypedArray()
    }

    /** The entity this NPC is currently fighting (an NPC or a player), or null when it has no target. */
    fun getTarget(): Any? = when (val target = npc.target) {
        is GlbNpc -> GlbScriptNpc(target)
        is Player -> GlbScriptPlayer(target)
        else -> null
    }

    private fun clampRange(range: Double): Double =
        if (!range.isFinite()) 0.0 else range.coerceIn(MIN_PERCEPTION_RANGE, MAX_PERCEPTION_RANGE)

    // ---- Stage effects (transient; every tracking player sees them, nothing is saved) ----
    // The model-side effects are client-local and time-based: a flash that was running when the world closed is simply
    // gone. Particles are vanilla, spawned server-side, so they need no client code of ours at all.

    /**
     * Tints the model toward [color] (`0xRRGGBB`) for [ticks], fading back to its normal look. The hit-flash verb:
     * `npc.flash(0xFF4040)` on damage. It multiplies the configured tint, so it works whatever the model looked like.
     */
    @JvmOverloads
    fun flash(color: Int, ticks: Int = DEFAULT_FLASH_TICKS) {
        if (npc.level().isClientSide) return
        sendEffect(
            ScriptEffectPacket(npc.id, ScriptEffectPacket.KIND_FLASH, color and 0xFFFFFF, "", clampEffectTicks(ticks)),
        )
    }

    /** Shows [text] in a speech bubble above this NPC's head for [ticks]; a later bubble replaces it. */
    @JvmOverloads
    fun bubble(text: String, ticks: Int = DEFAULT_BUBBLE_TICKS) {
        if (npc.level().isClientSide) return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        sendEffect(
            ScriptEffectPacket(
                npc.id,
                ScriptEffectPacket.KIND_BUBBLE,
                0,
                trimmed.take(ScriptEffectPacket.MAX_TEXT),
                clampEffectTicks(ticks),
            ),
        )
    }

    /**
     * Emits [count] vanilla particles called [name] around this NPC — `"flame"`, `"minecraft:heart"`,
     * `"minecraft:end_rod"`. [spread] is the box half-size (blocks) the particles fill, [speed] their outward push.
     * Only parameterless particles work (dust/block/item need a payload); an unknown or unsupported name is reported
     * in chat and the log once instead of failing silently.
     */
    @JvmOverloads
    fun particles(
        name: String,
        count: Int = DEFAULT_PARTICLE_COUNT,
        spread: Double = DEFAULT_PARTICLE_SPREAD,
        speed: Double = 0.0,
    ) {
        val level = npc.level()
        if (level.isClientSide) return
        val trimmed = name.trim().lowercase()
        if (trimmed.isEmpty()) return
        val id = ResourceLocation.tryParse(if (trimmed.contains(':')) trimmed else "minecraft:$trimmed")
        val type = id?.let { BuiltInRegistries.PARTICLE_TYPE.get(it) }
        if (type == null) {
            warnParticle(name.trim(), "unknown particle")
            return
        }
        // A bare ParticleType is not itself spawnable: the ones that are (flame, heart, end_rod…) implement
        // ParticleOptions, while parameterized ones (dust, block, item) need a payload this verb does not take.
        if (type !is ParticleOptions) {
            warnParticle(name.trim(), "needs parameters, unsupported")
            return
        }
        val serverLevel = level as? ServerLevel ?: return
        val radius = if (spread.isFinite()) spread.coerceIn(0.0, MAX_PARTICLE_SPREAD) else DEFAULT_PARTICLE_SPREAD
        val velocity = if (speed.isFinite()) speed.coerceIn(0.0, MAX_PARTICLE_SPEED) else 0.0
        serverLevel.sendParticles(
            type,
            npc.x, npc.y + npc.bbHeight * 0.5, npc.z,
            count.coerceIn(1, MAX_PARTICLES), radius, radius, radius, velocity,
        )
    }

    private fun sendEffect(packet: ScriptEffectPacket) {
        PacketDistributor.sendToPlayersTrackingEntity(npc, packet)
    }

    /** Once per NPC and name: a bad particle id would otherwise do nothing and say nothing, every time it is called. */
    private fun warnParticle(name: String, reason: String) {
        val warned = warnedParticles.getOrPut(npc) { HashSet() }
        if (!warned.add(name.lowercase())) return
        LOGGER.warn("glbrender: npc {}: particle \"{}\" ignored: {}", npc.uuid.toString().take(8), name, reason)
        val message = Component.literal("[glbrender] particle \"$name\" ignored: $reason (try minecraft:flame)")
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= SAY_RANGE_SQR) player.displayClientMessage(message, false)
        }
    }

    private fun clampEffectTicks(ticks: Int): Int = ticks.coerceIn(1, ScriptEffectPacket.MAX_TICKS)

    // ---- Actions (the behavior vocabulary: locomotion, follow, look, teleport, clip override) ----
    // All server-side. Each action writes an intent into the NPC's GlbNpcBehavior; a movement/look claim pauses the
    // AI's wander/follow/combat until `releaseMovement()`, so a staged scene is not interrupted. `walkTo` only needs
    // one call per leg; `followPlayer` keeps tracking until released or the player leaves.

    /**
     * Walks to the point at [speed] (vanilla path speed, 1.0 ≈ walk), then stands there. AI movement pauses.
     *
     * [radius] is how close counts as arrived (default 1.5 blocks; pass e.g. 0.3 for a tight stage mark). The leg also
     * ends when the route runs out, because pathfinding stops at a block centre — read [getMoveError] for the residual
     * and [getMoveState] for which ending happened. Wait for it with `stage.until`, do not guess a tick count.
     */
    @JvmOverloads
    fun walkTo(
        x: Double,
        y: Double,
        z: Double,
        speed: Double = 1.0,
        radius: Double = GlbNpcBehavior.ARRIVE_RADIUS,
    ) {
        npc.behavior.moveTo(x, y, z, speed, radius)
    }

    /** Walks to wherever [player] stands right now — the common scene case without plumbing coordinates by hand. */
    @JvmOverloads
    fun walkToPlayer(player: GlbScriptPlayer, speed: Double = 1.0) {
        val target = player.entity
        walkTo(target.x, target.y, target.z, speed)
    }

    /** Walks to wherever [actor] stands right now; [radius] is the arrival tolerance, as in [walkTo]. */
    @JvmOverloads
    fun walkToActor(
        actor: GlbScriptNpc,
        speed: Double = 1.0,
        radius: Double = GlbNpcBehavior.ARRIVE_RADIUS,
    ) {
        val target = actor.npc
        walkTo(target.x, target.y, target.z, speed, radius)
    }

    /**
     * Walks a route of points, e.g. `npc.walkPath([[0,64,0],[5,64,0],[5,64,5]], 1.0, "loop")`. Each inner array is one
     * `[x,y,z]` mark; the next leg starts as soon as the previous one ends, and `getMoveState()` only reports
     * `"arrived"` once the whole route is done.
     *
     * [mode] is `"once"` (default), `"loop"` or `"pingpong"` (back-and-forth). A looping route never finishes, so end
     * it with `stopMoving()` rather than waiting for arrival. Returns false for an empty route, a malformed point, or
     * more than 64 points.
     */
    @JvmOverloads
    fun walkPath(
        points: Array<DoubleArray>,
        speed: Double = 1.0,
        mode: String = "once",
        radius: Double = GlbNpcBehavior.ARRIVE_RADIUS,
    ): Boolean {
        if (npc.level().isClientSide || points.isEmpty() || points.size > MAX_PATH_POINTS) return false
        val marks = ArrayList<Vec3>(points.size)
        for (point in points) {
            if (point.size < 3 || !point[0].isFinite() || !point[1].isFinite() || !point[2].isFinite()) return false
            marks += Vec3(point[0], point[1], point[2])
        }
        val repeat = when (mode.trim().lowercase()) {
            "loop" -> GlbNpcBehavior.PATH_LOOP
            "pingpong", "ping-pong" -> GlbNpcBehavior.PATH_PINGPONG
            else -> GlbNpcBehavior.PATH_ONCE
        }
        return npc.behavior.walkPath(marks, speed, repeat, radius)
    }

    /** Abandons the rest of the route and stands where the NPC is; the script still owns locomotion. */
    fun stopPath() {
        npc.behavior.hold()
    }

    /** Which mark of the current route is being walked (0-based), or -1 when no route is running. */
    fun getPathIndex(): Int = npc.behavior.routeIndex

    /**
     * Walks [blocks] blocks along the direction the body currently faces — "step forward" without computing yaw
     * trigonometry in the script. Uses the claimed facing when one is active.
     */
    @JvmOverloads
    fun walkForward(blocks: Double, speed: Double = 1.0) {
        if (!blocks.isFinite()) return
        val yaw = Math.toRadians(npc.yBodyRot.toDouble())
        walkTo(npc.x - Math.sin(yaw) * blocks, npc.y, npc.z + Math.cos(yaw) * blocks, speed)
    }

    /** Walks to a point offset from where the NPC stands now, e.g. `walkRelative(3, 0, 0)` for three blocks east. */
    @JvmOverloads
    fun walkRelative(
        dx: Double,
        dy: Double,
        dz: Double,
        speed: Double = 1.0,
        radius: Double = GlbNpcBehavior.ARRIVE_RADIUS,
    ) {
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return
        walkTo(npc.x + dx, npc.y + dy, npc.z + dz, speed, radius)
    }

    /**
     * Makes the NPC jump once. Returns false when it is airborne or on the client. No clip is forced: the animation
     * table already picks the airborne clip from the entity's own on-ground state.
     */
    fun jump(): Boolean = npc.behavior.jump()

    /**
     * Keeps closing in on [player], standing once within the follow distance, until another movement action or
     * `releaseMovement()`. Unlike [walkToPlayer] it follows a moving target instead of one snapshot position.
     */
    @JvmOverloads
    fun followPlayer(player: GlbScriptPlayer, speed: Double = 1.0) {
        npc.behavior.follow(player.entity, speed)
    }

    /** Keeps closing in on [actor] the same way [followPlayer] does a player — the "stay by your partner" verb. */
    @JvmOverloads
    fun followActor(actor: GlbScriptNpc, speed: Double = 1.0) {
        npc.behavior.follow(actor.npc, speed)
    }

    /** How close a follow intent gets before standing, in blocks (default 3, clamped to 0.5..16). */
    fun setFollowDistance(blocks: Double) {
        npc.behavior.setFollowDistance(blocks)
    }

    /** Stops the current path and holds position; the NPC stays script-owned until `releaseMovement()`. */
    fun stopMoving() {
        npc.behavior.hold()
    }

    /**
     * Runs (`true`) or walks (`false`). This is vanilla's sprinting flag, which is what the animation table's `run`
     * row tests, so it switches the legs to the run clip; the leg's own [walkTo] speed still decides how fast the
     * actor actually covers ground. Match the two (a run leg is about 3.5 in `walkTo` for the shipped clip set) or the
     * feet slide. `stopMoving` and `releaseMovement` put the flag back to walking on their own.
     */
    fun setSprint(on: Boolean) {
        npc.behavior.setSprint(on)
    }

    /** Hands locomotion and look back to the NPC's AI (wander/follow/combat resume). */
    fun releaseMovement() {
        npc.behavior.release()
    }

    /** True while the NPC still has a destination to walk/follow to; holding or an ended leg reads false. */
    fun isMoving(): Boolean = npc.behavior.isMoving

    /**
     * What locomotion is doing: `"ai"` (no script claim), `"hold"` (standing, script-owned), `"walk"` (a leg is still
     * running), `"arrived"` (the leg ended at the mark), `"blocked"` (no route could be found), `"follow"`.
     *
     * Both `"arrived"` and `"blocked"` mean the leg is over, so a scene waits on either and then cues the next beat:
     * `stage.until(function () { var s = npc.getMoveState(); return s == "arrived" || s == "blocked"; }, next)`.
     * The value stays until the next movement verb, so it is safe to read one tick late.
     */
    fun getMoveState(): String = npc.behavior.moveState.name.lowercase()

    /**
     * Blocks still between the NPC and the last leg's requested point when that leg ended (0 while it is running).
     * Pathfinding stops at a block centre, so a tight [walkTo] radius is a request, not a promise; a script that needs
     * an exact mark can check this and [teleport] the residual.
     */
    fun getMoveError(): Double = npc.behavior.arriveError

    /**
     * Strikes [target] once with this NPC's melee strength (`Stats - Melee`, the ATTACK_DAMAGE attribute) when it is
     * within [range] blocks (default 3). Returns true when the hit landed.
     *
     * This is the same vanilla path the AI's melee goals use, so armor, resistances, hurt feedback and the target's
     * `damaged` event all apply, and faction teammates refuse to hit each other. There is no cooldown: the script owns
     * the rhythm, so a staged duel can trade blows on its beats. Out of reach (or a dead target) returns false and
     * changes nothing — walk closer first, e.g. with [walkTo].
     */
    @JvmOverloads
    fun attack(target: GlbScriptNpc, range: Double = DEFAULT_ATTACK_RANGE): Boolean {
        if (npc.level().isClientSide) return false
        val other = target.npc
        if (other === npc || !other.isAlive || !npc.isAlive) return false
        if (other.level() !== npc.level() || !range.isFinite()) return false
        val reach = range.coerceIn(MIN_ATTACK_RANGE, MAX_ATTACK_RANGE)
        if (npc.distanceToSqr(other) > reach * reach) return false
        npc.swing(InteractionHand.MAIN_HAND)
        return npc.doHurtTarget(other)
    }

    /** Keeps the head turned toward the point until another look action or `releaseMovement()`. */
    fun lookAt(x: Double, y: Double, z: Double) {
        npc.behavior.lookAt(x, y, z)
    }

    /** Keeps the head turned toward [player] until another look action or `releaseMovement()`. */
    fun lookAtPlayer(player: GlbScriptPlayer) {
        npc.behavior.lookAt(player.entity)
    }

    // ---- Facing (which way the body points) ----
    // `lookAt` only turns the head; these turn the whole actor, which is what "two actors face each other" needs. The
    // claim is independent of movement, so an actor can hold a facing while walking, and it lasts until clearFace(),
    // another facing verb, or releaseMovement(). A look claim still wins for the head, so "body to the audience, head
    // tracking the partner" is expressible by calling both.

    /**
     * Turns the body to [yaw] degrees over [turnTicks] (0 snaps, default 10 = half a second). Vanilla convention:
     * 0 = south (+Z), 90 = west (-X), 180 = north, 270 = east — the same numbers [getYaw] reports.
     */
    @JvmOverloads
    fun face(yaw: Double, turnTicks: Int = GlbNpcBehavior.DEFAULT_FACE_TICKS) {
        npc.behavior.face(yaw, turnTicks)
    }

    /** Turns the body toward the horizontal point ([x],[z]); yaw needs no height. */
    @JvmOverloads
    fun facePoint(x: Double, z: Double, turnTicks: Int = GlbNpcBehavior.DEFAULT_FACE_TICKS) {
        npc.behavior.facePoint(x, z, turnTicks)
    }

    /** Keeps the body turned toward [actor], re-aiming as it moves — the "face your scene partner" verb. */
    @JvmOverloads
    fun faceActor(actor: GlbScriptNpc, turnTicks: Int = GlbNpcBehavior.DEFAULT_FACE_TICKS) {
        npc.behavior.faceEntity(actor.npc, turnTicks)
    }

    /** Keeps the body turned toward [player], re-aiming as they move. */
    @JvmOverloads
    fun facePlayer(player: GlbScriptPlayer, turnTicks: Int = GlbNpcBehavior.DEFAULT_FACE_TICKS) {
        npc.behavior.faceEntity(player.entity, turnTicks)
    }

    /** Hands the body's orientation back to vanilla, which follows the direction of travel again. */
    fun clearFace() {
        npc.behavior.clearFace()
    }

    /** The body's current yaw in degrees wrapped to `-180..180` — what the model is actually facing. */
    fun getYaw(): Double = Mth.wrapDegrees(npc.yBodyRot).toDouble()

    /** Moves the NPC immediately (server-side teleport, synced to clients) and drops any path it was walking. */
    fun teleport(x: Double, y: Double, z: Double) {
        if (!isFinite(x, y, z) || npc.level().isClientSide) return
        npc.behavior.hold()
        npc.teleportTo(x, y, z)
    }

    // ---- One-shot actions (what the NPC performs) ----

    /**
     * Performs [action] once, then returns to the automatic locomotion clips on its own. Returns true when it
     * started, false for a blank name or on the client.
     *
     * Built-ins: `attack`, `dance`, `leap`, `dash_leap`, `jump`, `land`. Any other name plays the glTF clip of that
     * name once, so a newly baked motion works without a code change (a missing clip is reported once with the names
     * the model does ship). `dance` roots the NPC for its length; the others leave movement alone, so a gesture can
     * play while walking. Calling it again restarts the performance, even with the same name.
     *
     * Unlike [playClip] this is runtime state: it is not saved, not shown in the editor, and expires by itself.
     */
    fun perform(action: String): Boolean = npc.behavior.perform(action)

    /** Stops the current performance early, handing locomotion back to the AI if the action had taken it. */
    fun cancelAction() {
        npc.behavior.cancelAction()
    }

    /** The action currently playing, or `""` when the locomotion table owns the pose. */
    fun getAction(): String = npc.behavior.currentAction ?: ""

    /** Forces a clip by name (case-insensitive), looping. Unknown names fall back to the automatic state machine. */
    fun playClip(name: String) {
        forceClip(name, GlbNpcConfig.CLIP_LOOP)
    }

    /**
     * Forces a clip by name (case-insensitive) with an explicit loop [mode]: `"loop"` (default) or `"once"`, which
     * stops on the last frame until the script picks another clip or clears it. Unknown modes mean `"loop"`.
     *
     * Every call starts the clip from the beginning, so re-playing a finished one-shot or restarting a loop works.
     * Unknown clip names fall back to the automatic state machine and are reported once with the available names.
     */
    fun playClip(name: String, mode: String) {
        val key = mode.trim().lowercase()
        val clipMode = if (key == "once" || key == "hold") GlbNpcConfig.CLIP_ONCE else GlbNpcConfig.CLIP_LOOP
        forceClip(name, clipMode)
    }

    /** Returns to the automatic locomotion clip selection. */
    fun clearClip() {
        if (npc.level().isClientSide) return
        npc.config.clip = ""
    }

    /** Playback speed of the forced clip; 1.0 is the authored speed (clamped to 0.05..8). */
    fun setClipSpeed(speed: Double) {
        if (npc.level().isClientSide || !speed.isFinite()) return
        npc.config.clipSpeed = speed.toFloat()
    }

    /**
     * Jumps the forced clip to [phase] (`0..1` of its length) on every client. Call it right after [playClip] to start
     * several actors on the same frame of the same animation — a late-joining player seeks too, because the phase
     * rides the synced config rather than a one-off packet. No effect without a forced clip.
     */
    fun syncClip(phase: Double) {
        if (npc.level().isClientSide || !phase.isFinite()) return
        npc.config.clipPhase = phase.toFloat()
        npc.config.clipEpoch = npc.config.clipEpoch + 1
    }

    // ---- Staging clock (freezes / scales every clip, not just a forced one) ----
    // Runtime-only like `perform`: not saved and not shown in the editor, so a scene that fails mid-beat cannot leave
    // an actor frozen across a world reload. An in-flight transition still settles, and the swing overlay / head look
    // are pose layers that keep responding — the clock governs clip playback, not the whole pose.

    /** Freezes clip playback for a tableau beat; `setAnimPaused(false)` resumes it. */
    fun setAnimPaused(paused: Boolean) {
        if (!npc.level().isClientSide) npc.entityData.set(GlbNpc.DATA_ANIM_PAUSED, paused)
    }

    /**
     * Scales every clip's playback (0.05..8, default 1.0), on top of any [setClipSpeed] — slow motion for a dramatic
     * beat. It does not change how fast the NPC actually walks, so a slowed actor's feet slip against the ground.
     */
    fun setAnimSpeed(scale: Double) {
        if (npc.level().isClientSide || !scale.isFinite()) return
        npc.entityData.set(
            GlbNpc.DATA_ANIM_SPEED,
            scale.toFloat().coerceIn(GlbNpcConfig.CLIP_SPEED_MIN, GlbNpcConfig.CLIP_SPEED_MAX),
        )
    }

    // ---- Render intents (how the NPC looks) ----
    // These write the same synced config the editor's controls write, so every tracking client sees the change with
    // no per-frame channel. A scene sets them per beat, not per tick.

    /** Shows or hides the model, shadow, name tag and marks. AI, targeting and interaction are unaffected. */
    fun setVisible(visible: Boolean) {
        if (!npc.level().isClientSide) npc.config.visible = visible
    }

    /** Multiplies the model's colors by [rgb] (`0xRRGGBB`, opaque); [clearTint] restores the original colors. */
    fun setTint(rgb: Int) {
        if (npc.level().isClientSide) return
        npc.config.tint = (rgb and 0xFFFFFF) or OPAQUE_ALPHA
    }

    /** Removes the color multiply, returning to the model's authored colors. */
    fun clearTint() {
        if (!npc.level().isClientSide) npc.config.tint = GlbNpcConfig.NO_TINT
    }

    /** Renders at full brightness (the glow look) or with normal world lighting. */
    fun setGlow(glow: Boolean) {
        if (!npc.level().isClientSide) npc.config.glowing = glow
    }

    /** Shading model, case-insensitive: `"pbr"`, `"vanilla"` or `"unlit"`. Unknown values are ignored. */
    fun setShading(mode: String) {
        if (npc.level().isClientSide) return
        npc.config.materialMode = when (mode.trim().lowercase()) {
            "pbr" -> GlbNpcConfig.MATERIAL_PBR
            "vanilla" -> GlbNpcConfig.MATERIAL_VANILLA
            "unlit" -> GlbNpcConfig.MATERIAL_UNLIT
            else -> return
        }
    }

    /** Per-instance render scale (clamped to the accepted range); [clearScale] inherits the model's default. */
    fun setScale(scale: Double) {
        if (npc.level().isClientSide || !scale.isFinite()) return
        npc.config.scale = scale.toFloat().coerceIn(GlbNpcConfig.SCALE_MIN, GlbNpcConfig.SCALE_MAX)
    }

    /** Returns to the model descriptor's scale. */
    fun clearScale() {
        if (!npc.level().isClientSide) npc.config.scale = Float.NaN
    }

    /**
     * Adds [degrees] to the model's facing, on top of the descriptor's own yaw offset. The rescue verb for an asset
     * that faces backwards, without editing its descriptor JSON.
     */
    fun setYawOffset(degrees: Double) {
        if (npc.level().isClientSide || !degrees.isFinite()) return
        npc.config.yawOffset = degrees.toFloat().coerceIn(-MAX_YAW_OFFSET, MAX_YAW_OFFSET)
    }

    /** Raises or lowers the model by [blocks] relative to its feet, on top of the descriptor's ground offset. */
    fun setGroundOffset(blocks: Double) {
        if (npc.level().isClientSide || !blocks.isFinite()) return
        npc.config.groundOffsetY = blocks.toFloat().coerceIn(-MAX_GROUND_OFFSET, MAX_GROUND_OFFSET)
    }

    /** Drops both offsets back to the model descriptor's values. */
    fun clearOffsets() {
        if (npc.level().isClientSide) return
        npc.config.yawOffset = Float.NaN
        npc.config.groundOffsetY = Float.NaN
    }

    private fun forceClip(name: String, mode: Int) {
        if (npc.level().isClientSide) return
        npc.config.clip = name.trim()
        npc.config.clipMode = mode
        // Rewind explicitly: writing the same name twice is a no-op to the synced config, but a beat sheet calling
        // playClip again means "play it again". The epoch is what makes every client seek, exactly once.
        npc.config.clipPhase = 0f
        npc.config.clipEpoch = npc.config.clipEpoch + 1
    }

    // ---- Timers (layer 2) ----
    // Per-NPC and runtime-only; they stop when the NPC dies, when its script is edited or disabled, or when the world
    // scripts reload. Starting an id that is already running restarts it, so a one-shot leg can be repeated by id.

    /** Fires the `timer` event after [ticks] ticks; with [repeat] it keeps firing every [ticks] ticks until stopped. */
    @JvmOverloads
    fun startTimer(id: String, ticks: Int, repeat: Boolean = false) {
        if (npc.level().isClientSide) return
        val key = id.trim()
        if (key.isEmpty()) return
        GlbNpcScripts.startTimer(npc, key.take(MAX_TIMER_ID), ticks, repeat)
    }

    /** Cancels [id]; safe to call for an id that is not running. */
    fun stopTimer(id: String) {
        GlbNpcScripts.stopTimer(npc, id.trim())
    }

    fun isTimerRunning(id: String): Boolean = GlbNpcScripts.hasTimer(npc, id.trim())

    private fun isFinite(x: Double, y: Double, z: Double): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    private companion object {
        const val SAY_RANGE_SQR = 16.0 * 16.0
        const val MAX_TIMER_ID = 64
        /** Bounds a route so a script cannot hand the behavior seam an unbounded list of marks. */
        const val MAX_PATH_POINTS = 64
        const val OPAQUE_ALPHA = 0xFF000000.toInt()
        /** Bounds for the per-instance transform offsets, so a script cannot fling the model out of the world. */
        const val MAX_YAW_OFFSET = 360f
        const val MAX_GROUND_OFFSET = 16f
        const val DEFAULT_ATTACK_RANGE = 3.0
        const val MIN_ATTACK_RANGE = 0.5
        const val MAX_ATTACK_RANGE = 6.0
        const val DEFAULT_PERCEPTION_RANGE = 16.0
        const val MIN_PERCEPTION_RANGE = 1.0
        const val MAX_PERCEPTION_RANGE = 64.0
        private const val TICKS_PER_DAY = 24000L
        private const val DEFAULT_FLASH_TICKS = 8
        private const val DEFAULT_BUBBLE_TICKS = 60
        private const val DEFAULT_PARTICLE_COUNT = 8
        private const val DEFAULT_PARTICLE_SPREAD = 0.5
        private const val MAX_PARTICLES = 256
        private const val MAX_PARTICLE_SPREAD = 8.0
        private const val MAX_PARTICLE_SPEED = 4.0
        private val warnedParticles = java.util.WeakHashMap<GlbNpc, MutableSet<String>>()
    }
}

/** The player on the other side of an event (currently only [GlbScriptInteractEvent]). */
class GlbScriptPlayer(@get:JvmSynthetic internal val entity: Player) {
    fun getUuid(): String = entity.uuid.toString()

    fun getName(): String = entity.name.string

    fun getX(): Double = entity.x

    fun getY(): Double = entity.y

    fun getZ(): Double = entity.z

    fun getHealth(): Float = entity.health

    /** Which way the player looks, in degrees (0 = south / +Z, 90 = west / -X) — the axis to stage a scene on. */
    fun getYaw(): Double = Mth.wrapDegrees(entity.yRot).toDouble()

    /** Health as a fraction of max health (`0..1`). */
    fun getHealthFraction(): Double =
        if (entity.maxHealth <= 0f) 0.0 else (entity.health / entity.maxHealth).toDouble().coerceIn(0.0, 1.0)

    fun sendMessage(text: String) {
        if (text.isNotBlank()) entity.displayClientMessage(Component.literal(text), false)
    }

    // ---- Camera (one player's view; the client glides and holds the shot) ----
    // A shot survives until cameraReset or another shot replaces it. Only affects this player, so a scene must be
    // started by the player who should see it (e.g. from `interact`).

    /**
     * Moves this player's camera to ([x],[y],[z]) looking at ([lookX],[lookY],[lookZ]). [ticks] is the glide length;
     * 0 cuts straight to the shot. The camera then holds there.
     */
    @JvmOverloads
    fun cameraTo(
        x: Double,
        y: Double,
        z: Double,
        lookX: Double,
        lookY: Double,
        lookZ: Double,
        ticks: Int = DEFAULT_CAMERA_TICKS,
    ) {
        if (!isFinite(x, y, z, lookX, lookY, lookZ)) return
        sendCamera(
            ScriptCameraPacket(
                ScriptCameraPacket.MODE_SET, x, y, z, lookX, lookY, lookZ,
                ScriptCameraPacket.NO_ENTITY, clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * Keeps looking at [actor] while it moves. The eye stays where the camera currently is, so pair it with
     * [cameraTo] to place the camera first. [ticks] is how long the aim takes to settle.
     */
    @JvmOverloads
    fun cameraTrack(actor: GlbScriptNpc, ticks: Int = DEFAULT_CAMERA_TICKS) {
        val target = actor.npc
        if (target.level() !== entity.level()) return
        val eye = target.eyePosition
        sendCamera(
            ScriptCameraPacket(
                ScriptCameraPacket.MODE_TRACK, eye.x, eye.y, eye.z, eye.x, eye.y, eye.z,
                target.id, clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * Glides back to the player's own camera and hands control back, including the lens (FOV, roll, clipping). Call it
     * when a scene ends: an unrestored camera leaves the player watching a fixed point.
     */
    @JvmOverloads
    fun cameraReset(ticks: Int = DEFAULT_CAMERA_TICKS) {
        sendCamera(
            ScriptCameraPacket(
                ScriptCameraPacket.MODE_RESET, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                ScriptCameraPacket.NO_ENTITY, clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * Possesses [actor]: the camera sits at its eyes and aims along its head, following both every frame — a true
     * first-person shot that walks and turns with the actor. Unlike [cameraTrack], which keeps the eye planted and only
     * moves the aim, this is what a "view from Anon's eyes" beat means. [ticks] is the glide into the head; end the
     * possession with [cameraReset] like any other shot. The eye is pushed slightly ahead of the head so the actor's
     * own model does not fill the frame.
     */
    @JvmOverloads
    fun cameraAttach(actor: GlbScriptNpc, ticks: Int = DEFAULT_CAMERA_TICKS) {
        val target = actor.npc
        if (target.level() !== entity.level() || target.isRemoved) return
        sendCamera(
            ScriptCameraPacket(
                ScriptCameraPacket.MODE_ATTACH, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                target.id, clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * A fixed eye at ([x],[y],[z]) whose aim is the eye centroid of [actors], re-read on the client every frame — the
     * wide shot that cannot lose an actor who walks or is knocked out of where it stood when the shot was cut.
     * `actors` is a JavaScript array (`player.cameraFrame(x, y, z, [anon, sakiko], 10)`); actors in another dimension
     * or already removed are skipped, and the shot is ignored when none is left. [ticks] is the glide into the shot.
     */
    @JvmOverloads
    fun cameraFrame(
        x: Double,
        y: Double,
        z: Double,
        actors: Array<GlbScriptNpc>,
        ticks: Int = DEFAULT_CAMERA_TICKS,
    ) {
        if (!isFinite(x, y, z)) return
        val ids = ArrayList<Int>(actors.size)
        for (actor in actors) {
            val target = actor.npc
            if (target.level() !== entity.level() || target.isRemoved) continue
            ids += target.id
            if (ids.size >= ScriptCameraPacket.MAX_FOCUS) break
        }
        if (ids.isEmpty()) return
        sendCamera(
            ScriptCameraPacket(
                ScriptCameraPacket.MODE_FRAME, x, y, z, 0.0, 0.0, 0.0,
                ScriptCameraPacket.NO_ENTITY, clampCameraTicks(ticks), ids,
            ),
        )
    }

    /**
     * Sets this player's field of view (zoom) and holds it; [ticks] is the fade length, 0 snaps. Usable with or
     * without a shot. Below ~30° reads as a telescope, above ~100° as a wide lens; the range is 10..170.
     */
    @JvmOverloads
    fun cameraFov(fov: Double, ticks: Int = DEFAULT_CAMERA_TICKS) {
        if (!fov.isFinite()) return
        sendCameraLens(
            ScriptCameraLensPacket(
                fov = fov.coerceIn(
                    ScriptCameraLensPacket.MIN_FOV.toDouble(),
                    ScriptCameraLensPacket.MAX_FOV.toDouble(),
                ).toFloat(),
                roll = ScriptCameraLensPacket.ROLL_UNCHANGED,
                obstacle = ScriptCameraLensPacket.OBSTACLE_UNCHANGED,
                ticks = clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * Tips the view around its own axis by [degrees] — a Dutch angle, the camera still aims where it did. Negative
     * tilts the other way; ±180 is the limit. [ticks] fades it in, 0 snaps.
     */
    @JvmOverloads
    fun cameraRoll(degrees: Double, ticks: Int = DEFAULT_CAMERA_TICKS) {
        if (!degrees.isFinite()) return
        sendCameraLens(
            ScriptCameraLensPacket(
                fov = ScriptCameraLensPacket.FOV_UNCHANGED,
                roll = degrees.coerceIn(
                    -ScriptCameraLensPacket.MAX_ROLL.toDouble(),
                    ScriptCameraLensPacket.MAX_ROLL.toDouble(),
                ).toFloat(),
                obstacle = ScriptCameraLensPacket.OBSTACLE_UNCHANGED,
                ticks = clampCameraTicks(ticks),
            ),
        )
    }

    /**
     * Turns collision-aware camera placement on or off. While on, a shot's eye stops short of the first block between
     * the player's eye and the requested position instead of ending up inside/behind a wall.
     */
    fun cameraClip(enabled: Boolean) {
        sendCameraLens(
            ScriptCameraLensPacket(
                fov = ScriptCameraLensPacket.FOV_UNCHANGED,
                roll = ScriptCameraLensPacket.ROLL_UNCHANGED,
                obstacle = if (enabled) ScriptCameraLensPacket.OBSTACLE_ON else ScriptCameraLensPacket.OBSTACLE_OFF,
                ticks = 0,
            ),
        )
    }

    private fun sendCamera(packet: ScriptCameraPacket) {
        val player = entity as? ServerPlayer ?: return
        PacketDistributor.sendToPlayer(player, packet)
    }

    private fun sendCameraLens(packet: ScriptCameraLensPacket) {
        val player = entity as? ServerPlayer ?: return
        PacketDistributor.sendToPlayer(player, packet)
    }

    private fun isFinite(vararg values: Double): Boolean = values.all { it.isFinite() }

    private fun clampCameraTicks(ticks: Int): Int = ticks.coerceIn(0, ScriptCameraPacket.MAX_TICKS)

    companion object {
        const val DEFAULT_CAMERA_TICKS = 20
    }
}

open class GlbScriptEvent(private val npc: GlbScriptNpc) {
    fun getNpc(): GlbScriptNpc = npc
}

class GlbScriptInteractEvent(npc: GlbScriptNpc, private val player: GlbScriptPlayer) : GlbScriptEvent(npc) {
    fun getPlayer(): GlbScriptPlayer = player
}

/**
 * Shared surface of the damage-driven events (`damaged` and `death`). Damage is not cancellable: these events run
 * before the hit is applied, so a script can react but cannot veto it.
 */
open class GlbScriptHurtEvent(npc: GlbScriptNpc, private val source: DamageSource) : GlbScriptEvent(npc) {
    /** Damage type id, e.g. `mob_attack`, `fall`, `lava`. */
    fun getSource(): String = source.msgId

    /** Name of the entity credited for the damage, or null for environmental damage. */
    fun getAttackerName(): String? = source.entity?.name?.string

    /** The attacking player when a player dealt the damage; otherwise null. */
    fun getAttacker(): GlbScriptPlayer? = (source.entity as? Player)?.let { GlbScriptPlayer(it) }
}

class GlbScriptDamagedEvent(npc: GlbScriptNpc, source: DamageSource, private val amount: Float) :
    GlbScriptHurtEvent(npc, source) {
    /** Requested damage before armor/absorption; the NPC's resistance multiplier is already applied. */
    fun getAmount(): Float = amount
}

class GlbScriptDeathEvent(npc: GlbScriptNpc, source: DamageSource) : GlbScriptHurtEvent(npc, source)

/** Fired once per elapsed timer; [getId] is the id passed to `startTimer`. */
class GlbScriptTimerEvent(npc: GlbScriptNpc, private val timerId: String) : GlbScriptEvent(npc) {
    fun getId(): String = timerId
}

private val LOGGER = LogUtils.getLogger()
