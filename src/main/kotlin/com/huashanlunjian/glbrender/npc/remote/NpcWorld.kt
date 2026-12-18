package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.AbortableIterationConsumer.Continuation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.PI

/** Read-only snapshots for the server tick. All spatial queries stay local to the controlled NPC. */
object NpcWorld {
    private const val RANGE = 32.0
    private const val SEARCH_RADIUS = 8
    private const val MAX_RESULTS = 64
    private const val MAX_CANDIDATES = 512

    val methods: Set<String> = setOf(
        "entities", "nearestEntity", "players", "entityAtCursor",
        "blockAt", "blockAtCursor", "blockAtEntityCursor", "blockInSight", "canSeeBlock",
        "findBlock", "findBlocks", "scanLoadedBlocks",
        "time", "game", "weather", "isRaining", "isThundering", "rainState", "thunderState",
    )

    fun call(npc: GlbNpc, method: String, args: JsonObject): JsonElement {
        val level = serverLevel(npc)
        return when (method) {
            "entities", "nearestEntity", "players" -> entities(npc, level, method, args)
            "entityAtCursor" -> entityAtCursor(npc, level, args)
            "blockAt" -> Terrain(npc, level).describeBlock(target(npc, args), args.bool("extraInfos", true)) ?: JsonNull.INSTANCE
            "blockAtCursor", "blockAtEntityCursor", "blockInSight" -> Terrain(npc, level).cursor(method, args)
            "canSeeBlock" -> JsonPrimitive(Terrain(npc, level).canSee(target(npc, args)))
            "findBlock", "findBlocks" -> Terrain(npc, level).find(method == "findBlock", args)
            "scanLoadedBlocks" -> Terrain(npc, level).scan(args)
            "time" -> time(level)
            "game" -> game(level)
            "weather" -> obj(
                "isRaining" to level.isRaining, "isThundering" to level.isThundering,
                "rainState" to level.getRainLevel(1f), "thunderState" to level.getThunderLevel(1f),
            )
            "isRaining" -> JsonPrimitive(level.isRaining)
            "isThundering" -> JsonPrimitive(level.isThundering)
            "rainState" -> JsonPrimitive(level.getRainLevel(1f))
            "thunderState" -> JsonPrimitive(level.getThunderLevel(1f))
            else -> throw IllegalArgumentException("Unknown world method: $method")
        }
    }

    private fun serverLevel(npc: GlbNpc): ServerLevel {
        val level = npc.level() as? ServerLevel ?: error("NPC requires a server level")
        check(level.server.isSameThread && !npc.isRemoved) { "NPC is unavailable on this server thread" }
        return level
    }

    private fun time(level: ServerLevel): JsonObject {
        val time = level.dayTime
        val age = level.gameTime
        val day = Math.floorDiv(time, 24000L)
        val timeOfDay = Math.floorMod(time, 24000)
        return obj(
            "time" to time, "bigTime" to time.toString(), "age" to age, "bigAge" to age.toString(),
            "day" to day, "timeOfDay" to timeOfDay, "isDay" to (timeOfDay < 13000),
            "moonPhase" to Math.floorMod(day, 8), "doDaylightCycle" to level.gameRules.getBoolean(GameRules.RULE_DAYLIGHT),
        )
    }

    private fun game(level: ServerLevel): JsonObject {
        val world = level.dimension().location()
        val dimension = level.dimensionTypeRegistration().unwrapKey().map { it.location() }.orElse(world)
        return obj(
            "dimension" to shortName(dimension), "dimensionId" to dimension.toString(), "worldName" to world.toString(),
            "gameMode" to level.server.defaultGameType.serializedName, "difficulty" to level.difficulty.key,
            "hardcore" to level.levelData.isHardcore, "minY" to level.minBuildHeight, "height" to level.height,
            "viewDistance" to level.server.playerList.viewDistance,
        )
    }

    private fun shortName(key: ResourceLocation) = if (key.namespace == "minecraft") key.path else key.toString()

    private fun type(e: Entity) = when (e) {
        is Player -> "player"
        is LivingEntity -> "mob"
        else -> "object"
    }

    fun describe(e: Entity): JsonObject {
        val key = EntityType.getKey(e.type)
        var yaw = (PI - Math.toRadians(e.yRot.toDouble())) % (2 * PI)
        if (yaw < 0) yaw += 2 * PI
        return obj(
            "id" to e.id, "uuid" to e.stringUUID, "type" to type(e), "name" to shortName(key),
            "registryName" to key.toString(), "displayName" to (e.displayName ?: e.name).string,
            "kind" to e.type.category.serializedName, "position" to vector(e.position()), "velocity" to vector(e.deltaMovement),
            "yaw" to yaw, "pitch" to -Math.toRadians(e.xRot.toDouble()),
            "width" to e.bbWidth, "height" to e.bbHeight, "eyeHeight" to e.eyeHeight,
            "onGround" to e.onGround(), "isValid" to !e.isRemoved, "isAlive" to e.isAlive,
            "isInvisible" to e.isInvisible, "isSneaking" to (e.isCrouching || e.isShiftKeyDown), "isSprinting" to e.isSprinting,
        ).apply {
            e.team?.let { addProperty("team", it.name) }
            if (e is Player) addProperty("username", e.gameProfile.name)
            if (e is LivingEntity) {
                addProperty("health", e.health)
                addProperty("maxHealth", e.maxHealth)
                addProperty("armor", e.armorValue)
            }
            if (e is ItemEntity) add("item", stack(e.item))
        }
    }

    private fun local(npc: GlbNpc, level: ServerLevel, e: Entity): Boolean =
        e.level() === level && !e.isRemoved && !e.isSpectator && e.position().distanceToSqr(npc.position()) <= RANGE * RANGE &&
            level.chunkSource.getChunkNow(e.blockX shr 4, e.blockZ shr 4) != null

    // Query the spatial index directly. Level.getEntities also walks all multipart entities in the dimension.
    private fun <T : Entity> candidates(level: ServerLevel, box: AABB, type: Class<T>): List<T> {
        val result = ArrayList<T>()
        level.getEntities().get(EntityTypeTest.forClass<Entity, T>(type), box) { e ->
            result.add(e)
            if (result.size == MAX_CANDIDATES) Continuation.ABORT else Continuation.CONTINUE
        }
        return result
    }

    private fun around(point: Vec3, radius: Double): AABB = AABB(point, point).inflate(radius + 0.001)

    private fun order(point: Vec3) = compareBy<Entity> { it.position().distanceToSqr(point) }.thenBy { it.id }

    /** Prefer the snapshot UUID so reusing a numeric entity ID cannot silently retarget an old snapshot. */
    fun resolve(npc: GlbNpc, args: JsonObject, key: String = "entity"): Entity {
        val level = serverLevel(npc)
        val input = args.get(key)
        val entity = when {
            input is JsonObject && input.has("uuid") -> level.getEntity(UUID.fromString(input.str("uuid")))
            input is JsonObject && input.has("id") -> level.getEntity(input.int("id"))
            input is JsonPrimitive && input.isNumber -> level.getEntity(args.int(key))
            else -> {
                val value = if (input is JsonObject) input.str(if (input.has("username")) "username" else "name") else args.str(key)
                require(value.isNotBlank() && value.length <= 256) { "Invalid $key name or UUID" }
                val uuid = if (value.length == 36) runCatching { UUID.fromString(value) }.getOrNull() else null
                if (uuid != null) level.getEntity(uuid) else {
                    candidates(level, around(npc.position(), RANGE), Entity::class.java).asSequence()
                        .filter { local(npc, level, it) && (it.name.string == value || it is Player && it.gameProfile.name == value) }
                        .minWithOrNull(order(npc.position()))
                }
            }
        }
        return entity?.takeIf { local(npc, level, it) } ?: error("Entity is not loaded near this NPC")
    }

    private fun matchesName(e: Entity, name: String): Boolean {
        val key = EntityType.getKey(e.type)
        return name == shortName(key) || name == key.toString() || name == e.name.string
    }

    private fun filter(args: JsonObject): (Entity) -> Boolean {
        val selector = args.get("filter")
        if (selector is JsonPrimitive && selector.isString) {
            val name = selector.asString
            return { name == type(it) || matchesName(it, name) }
        }
        require(selector == null || selector is JsonObject) { "filter must be a string or an object" }
        val f = selector as? JsonObject ?: args
        val name = f.str("name", "")
        val category = f.str("type", "")
        val kind = f.str("kind", "")
        val username = f.str("username", "")
        val uuid = f.str("uuid", "")
        val team = f.str("team", "")
        val id = if (f.has("id")) f.int("id") else null
        val alive = if (f.has("alive")) f.bool("alive") else null
        val invisible = if (f.has("invisible")) f.bool("invisible") else null
        return { e ->
            (id == null || id == e.id) && (alive == null || e.isAlive == alive) &&
                (invisible == null || e.isInvisible == invisible) && (category.isEmpty() || type(e) == category) &&
                (name.isEmpty() || matchesName(e, name)) && (kind.isEmpty() || e.type.category.serializedName == kind) &&
                (username.isEmpty() || e is Player && username == e.gameProfile.name) &&
                (uuid.isEmpty() || e.stringUUID.equals(uuid, ignoreCase = true)) && (team.isEmpty() || e.team?.name == team)
        }
    }

    private fun entities(npc: GlbNpc, level: ServerLevel, method: String, args: JsonObject): JsonElement {
        val nearest = method == "nearestEntity"
        val players = method == "players"
        val point = if (args.has("point")) args.vec("point") else npc.position()
        require(point.distanceToSqr(npc.position()) <= RANGE * RANGE) { "point exceeds NPC range" }
        val radius = args.distance(RANGE)
        val limit = if (nearest) 1 else args.bounded("limit", MAX_RESULTS, MAX_RESULTS)
        val includeSelf = args.bool("includeSelf", !nearest)
        val match = filter(args)
        val box = around(point, radius).intersect(around(npc.position(), RANGE))
        val type = if (players) ServerPlayer::class.java else Entity::class.java
        val found = candidates(level, box, type).asSequence()
            .filter { (includeSelf || it !== npc) && it.position().distanceToSqr(point) <= radius * radius }
            .filter { local(npc, level, it) && match(it) }
            .sortedWith(order(point)).take(limit)
        if (nearest) return found.firstOrNull()?.let(::describe) ?: JsonNull.INSTANCE
        val result = JsonObject()
        for (e in found) {
            if (players && e is ServerPlayer) {
                val name = e.gameProfile.name
                val mode = e.gameMode.gameModeForPlayer
                val entry = obj(
                    "username" to name, "uuid" to e.stringUUID, "displayName" to (e.displayName ?: e.name).string,
                    "gamemode" to mode.id, "gameMode" to mode.serializedName, "entity" to describe(e),
                )
                e.team?.let { entry.addProperty("team", it.name) }
                result.add(name, entry)
            } else if (!players) result.add(e.id.toString(), describe(e))
        }
        return result
    }

    private fun entityAtCursor(npc: GlbNpc, level: ServerLevel, args: JsonObject): JsonElement {
        val distance = args.distance(3.5)
        val from = npc.eyePosition
        val to = from.add(npc.lookAngle.scale(distance))
        val match = filter(args)
        var best: Entity? = null
        var hit = to
        for (e in candidates(level, AABB(from, to).inflate(1.0), Entity::class.java)) {
            if (e === npc || !e.isPickable || !local(npc, level, e) || !match(e)) continue
            val box = e.boundingBox.inflate(e.pickRadius.toDouble())
            val point = if (box.contains(from)) from else box.clip(from, to).orElse(null) ?: continue
            if (best == null || from.distanceToSqr(point) < from.distanceToSqr(hit)) {
                best = e
                hit = point
            }
        }
        if (best == null || Terrain(npc, level).trace(npc, from, hit) != null) return JsonNull.INSTANCE
        return describe(best)
    }

    private fun JsonObject.bounded(key: String, fallback: Int, max: Int) = int(key, fallback).also {
        require(it in 1..max) { "$key must be in 1..$max" }
    }

    private fun JsonObject.distance(fallback: Double, max: Double = RANGE) = num("maxDistance", fallback).also {
        require(it in 0.0..max) { "maxDistance must be in 0..$max" }
    }

    private fun target(npc: GlbNpc, args: JsonObject, key: String? = null): BlockPos {
        val field = key ?: listOf("block", "point", "position", "absolutePoint").firstOrNull(args::has) ?: "block"
        val pos = BlockPos.containing(args.vec(field))
        require(npc.blockPosition().distSqr(pos) <= RANGE * RANGE) { "$field exceeds NPC range" }
        return pos
    }

    private fun coordinates(pos: BlockPos) = obj("x" to pos.x, "y" to pos.y, "z" to pos.z)

    internal fun reachable(npc: GlbNpc, pos: BlockPos, face: Direction? = null): Boolean {
        val eye = npc.eyePosition
        val center = Vec3.atCenterOf(pos)
        if (eye.distanceToSqr(center) > 5.0 * 5.0) return false
        val end = if (face == null) center else center.add(Vec3.atLowerCornerOf(face.normal).scale(0.499))
        val hit = Terrain(npc, serverLevel(npc)).trace(npc, eye, end) ?: return false
        return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos && (face == null || hit.direction == face) &&
            eye.distanceToSqr(hit.location) <= 4.5 * 4.5
    }

    private fun <T : Comparable<T>> propertyValue(state: BlockState, property: Property<T>): String =
        property.getName(state.getValue(property))

    private fun block(input: JsonElement): Block {
        val ref = if (input is JsonObject) {
            input.get("registryName") ?: input.get("name") ?: input.get("type") ?: input.get("id")
        } else input
        val registry = BuiltInRegistries.BLOCK
        if (ref is JsonPrimitive && ref.isString) {
            val key = ResourceLocation.tryParse(ref.asString)
            if (key != null && registry.containsKey(key)) return registry.get(key)
        } else if (ref is JsonPrimitive && ref.isNumber) {
            val id = obj("block" to ref).int("block")
            if (id >= 0) registry.byId(id)?.takeIf { registry.getId(it) == id }?.let { return it }
        }
        throw IllegalArgumentException("Expected a registered block name, ID or snapshot")
    }

    private fun matcher(args: JsonObject, key: String): (BlockState) -> Boolean {
        val raw = args.get(key) ?: throw IllegalArgumentException("Missing $key")
        val blocks = if (raw is JsonArray) {
            require(raw.size() in 1..64) { "$key requires 1..64 blocks" }
            raw.mapTo(mutableSetOf(), ::block)
        } else setOf(block(raw))
        val properties = args.get("properties") ?: return { it.block in blocks }
        require(properties is JsonObject && properties.size() <= 16) { "properties requires an object of up to 16 entries" }
        val values = properties.entrySet().map { (name, value) ->
            require(value.isJsonPrimitive) { "Block property values must be scalar" }
            name to value.asString
        }
        return { state ->
            state.block in blocks && values.all { (name, value) ->
                val property = state.block.stateDefinition.getProperty(name)
                property != null && propertyValue(state, property) == value
            }
        }
    }

    // Visit at most 2,109 offsets and stop as soon as the nearest requested matches are known.
    private val offsets by lazy {
        val r = SEARCH_RADIUS
        BlockPos.betweenClosed(-r, -r, -r, r, r, r).asSequence()
            .filter { it.distSqr(BlockPos.ZERO) <= r * r }
            .map { it.immutable() }.sortedWith(compareBy<BlockPos> { it.distSqr(BlockPos.ZERO) }.thenBy { it }).toList()
    }

    /** One request only. Shape and fluid calculations may query neighbors, so give them the same restricted view. */
    private class Terrain(private val npc: GlbNpc, private val level: ServerLevel) : BlockGetter {
        private val origin = npc.blockPosition()
        private val chunks = HashMap<Long, LevelChunk?>()

        private fun chunk(pos: BlockPos): LevelChunk? {
            if (origin.distSqr(pos) > RANGE * RANGE || !level.isInWorldBounds(pos)) return null
            val x = pos.x shr 4
            val z = pos.z shr 4
            val key = ChunkPos.asLong(x, z)
            if (!chunks.containsKey(key)) chunks[key] = level.chunkSource.getChunkNow(x, z)
            return chunks[key]
        }

        override fun getHeight() = level.height
        override fun getMinBuildHeight() = level.minBuildHeight
        override fun getBlockState(pos: BlockPos): BlockState = chunk(pos)?.getBlockState(pos) ?: Blocks.AIR.defaultBlockState()
        override fun getFluidState(pos: BlockPos) = getBlockState(pos).fluidState
        override fun getBlockEntity(pos: BlockPos): BlockEntity? = chunk(pos)?.blockEntities?.get(pos)

        fun describeBlock(pos: BlockPos, extra: Boolean): JsonObject? {
            val chunk = chunk(pos) ?: return null
            val state = chunk.getBlockState(pos)
            val block = state.block
            val key = BuiltInRegistries.BLOCK.getKey(block)
            val properties = JsonObject()
            for (property in state.properties) properties.addProperty(property.name, propertyValue(state, property))
            val hardness = state.getDestroySpeed(this, pos)
            val shape = state.getCollisionShape(this, pos)
            val result = obj(
                "type" to BuiltInRegistries.BLOCK.getId(block), "stateId" to Block.getId(state),
                "name" to shortName(key), "registryName" to key.toString(), "displayName" to block.name.string,
                "position" to coordinates(pos), "properties" to properties, "hardness" to hardness,
                "diggable" to (!state.isAir && block !is LiquidBlock && hardness >= 0),
                "boundingBox" to if (shape.isEmpty) "empty" else "block", "transparent" to !state.isSolidRender(this, pos),
                "light" to level.getBrightness(LightLayer.BLOCK, pos), "skyLight" to level.getBrightness(LightLayer.SKY, pos),
            )
            if (!extra) return result
            val boxes = JsonArray()
            for (box in shape.toAabbs().take(64)) {
                boxes.add(JsonArray().apply {
                    add(box.minX); add(box.minY); add(box.minZ)
                    add(box.maxX); add(box.maxY); add(box.maxZ)
                })
            }
            result.add("shapes", boxes)
            // The stored quart biome is available without consulting a neighboring chunk or the generator.
            chunk.getNoiseBiome(pos.x shr 2, pos.y shr 2, pos.z shr 2).unwrapKey().ifPresent {
                result.addProperty("biome", it.location().toString())
            }
            getBlockEntity(pos)?.let {
                result.addProperty("blockEntityType", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(it.type).toString())
            }
            return result
        }

        // Null is a clear path. A MISS stops the ray at the first unknown or out-of-range cell.
        fun trace(
            observer: Entity, from: Vec3, to: Vec3,
            match: ((BlockState) -> Boolean)? = null, fluids: Boolean = false,
        ): BlockHitResult? {
            val context = ClipContext(from, to, ClipContext.Block.OUTLINE, if (fluids) ClipContext.Fluid.ANY else ClipContext.Fluid.NONE, observer)
            return BlockGetter.traverseBlocks<BlockHitResult?, ClipContext>(from, to, context, { clip, pos ->
                val state = chunk(pos)?.getBlockState(pos)
                    ?: return@traverseBlocks BlockHitResult.miss(from, Direction.UP, pos.immutable())
                if (match != null && !match(state)) return@traverseBlocks null
                val outline = clip.getBlockShape(state, this, pos)
                val hit = clipWithInteractionOverride(from, to, pos, outline, state)
                if (!fluids || state.fluidState.isEmpty) return@traverseBlocks hit
                val fluid = clip.getFluidShape(state.fluidState, this, pos).clip(from, to, pos)
                if (hit == null || fluid != null && from.distanceToSqr(fluid.location) < from.distanceToSqr(hit.location)) fluid else hit
            }, { null })
        }

        fun canSee(pos: BlockPos): Boolean {
            if (chunk(pos) == null) return false
            val hit = trace(npc, npc.eyePosition, Vec3.atCenterOf(pos)) ?: return true
            return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
        }

        fun cursor(method: String, args: JsonObject): JsonElement {
            val observer = if (method == "blockAtEntityCursor" && args.has("entity")) resolve(npc, args) else npc
            val fallback = if (method == "blockInSight") {
                val step = args.num("vectorLength", 5.0 / 16)
                require(step > 0 && step.isFinite()) { "vectorLength must be positive and finite" }
                minOf(RANGE, args.bounded("maxSteps", 256, 65536) * step)
            } else RANGE
            val from = observer.eyePosition
            val to = from.add(observer.lookAngle.scale(args.distance(fallback)))
            val match = if (args.get("matcher")?.isJsonNull == false) matcher(args, "matcher") else null
            val hit = trace(observer, from, to, match, args.bool("includeFluids")) ?: return JsonNull.INSTANCE
            if (hit.type != HitResult.Type.BLOCK) return JsonNull.INSTANCE
            val result = describeBlock(hit.blockPos, args.bool("extraInfos", true)) ?: return JsonNull.INSTANCE
            result.add("intersect", vector(hit.location))
            result.addProperty("face", hit.direction.get3DDataValue())
            result.addProperty("faceName", hit.direction.serializedName)
            return result
        }

        fun find(single: Boolean, args: JsonObject): JsonElement {
            val point = if (args.has("point")) target(npc, args, "point") else origin
            val radius = args.distance(SEARCH_RADIUS.toDouble(), SEARCH_RADIUS.toDouble())
            val count = if (single) 1 else args.bounded("count", 1, MAX_RESULTS)
            val extra = args.bool("useExtraInfo", true)
            val match = matcher(args, "matching")
            val result = JsonArray()
            val pos = BlockPos.MutableBlockPos()
            for (offset in offsets) {
                if (offset.distSqr(BlockPos.ZERO) > radius * radius) break
                pos.setWithOffset(point, offset)
                val state = chunk(pos)?.getBlockState(pos) ?: continue
                if (!match(state)) continue
                if (single) return describeBlock(pos.immutable(), extra) ?: JsonNull.INSTANCE
                result.add(coordinates(pos))
                if (result.size() == count) break
            }
            return if (single) JsonNull.INSTANCE else result
        }

        fun scan(args: JsonObject): JsonObject {
            val a = target(npc, args, "min")
            val b = target(npc, args, "max")
            val min = BlockPos(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z))
            val max = BlockPos(maxOf(a.x, b.x), maxOf(a.y, b.y), maxOf(a.z, b.z))
            val dx = max.x - min.x + 1
            val dy = max.y - min.y + 1
            val dz = max.z - min.z + 1
            require(dx * dy * dz <= 4096) { "Box exceeds 4096 cells" }
            val limit = args.bounded("limit", 1024, 1024)
            val rows = JsonArray()
            var unloaded = 0
            var truncated = false
            val pos = BlockPos.MutableBlockPos()
            scan@ for (x in min.x..max.x) for (z in min.z..max.z) for (y in min.y..max.y) {
                pos.set(x, y, z)
                val state = chunk(pos)?.getBlockState(pos)
                if (state == null) {
                    unloaded++
                    continue
                }
                if (state.isAir) continue
                if (rows.size() == limit) {
                    truncated = true
                    break@scan
                }
                rows.add(JsonArray().apply {
                    add(x); add(y); add(z); add(shortName(BuiltInRegistries.BLOCK.getKey(state.block)))
                })
            }
            val size = JsonArray().apply { add(dx); add(dy); add(dz) }
            return obj("min" to coordinates(min), "size" to size, "blocks" to rows, "truncated" to truncated, "unloadedCells" to unloaded)
        }
    }
}
