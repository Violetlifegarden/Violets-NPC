package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcEquipmentContainer
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.LOOT_START
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.MENU_LOOT_START
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.MENU_MAIN_HAND
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.MENU_OFF_HAND
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.MENU_PROJECTILE
import com.huashanlunjian.glbrender.npc.GlbNpcInventory.NPC_SLOT_COUNT
import com.huashanlunjian.glbrender.npc.builder.NpcBlockPlacement
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.GameMasterBlock
import net.neoforged.neoforge.event.EventHooks

/** Uses the NPC side of the editor's slot numbering, without opening a menu or accessing a player. */
object NpcItems {
    val methods: Set<String> = setOf(
        "inventory", "heldItem", "getEquipmentDestSlot", "equip", "unequip", "putAway", "moveSlotItem", "placeBlock", "till", "pickup",
    )

    private val storageSlots = MENU_LOOT_START until NPC_SLOT_COUNT

    fun call(npc: GlbNpc, method: String, args: JsonObject): JsonElement {
        check((npc.level() as? ServerLevel)?.server?.isSameThread == true && npc.isAlive) { "NPC is unavailable" }
        return when (method) {
            "inventory" -> {
                args.only()
                Inventory(npc).snapshot()
            }
            "heldItem" -> {
                args.only()
                describe(MENU_MAIN_HAND, npc.mainHandItem)
            }
            "getEquipmentDestSlot" -> {
                args.only("destination")
                JsonPrimitive(destination(args))
            }
            "equip" -> {
                args.only("destination", "slot", "item", "itemType")
                val dest = destination(args)
                val inventory = Inventory(npc)
                inventory.move(inventory.source(args, dest), dest)
            }
            "unequip" -> {
                args.only("destination")
                Inventory(npc).putAway(destination(args), allowEmpty = true)
            }
            "putAway" -> {
                args.only("slot")
                Inventory(npc).putAway(args.int("slot"), allowEmpty = false)
            }
            "moveSlotItem" -> {
                args.only("sourceSlot", "destSlot")
                Inventory(npc).move(args.int("sourceSlot"), args.int("destSlot"))
            }
            "placeBlock" -> placeBlock(npc, args)
            "till" -> {
                args.only("point")
                NpcTilling.till(npc, args)
            }
            "pickup" -> {
                args.only("entity")
                val drop = NpcWorld.resolve(npc, args) as? ItemEntity ?: throw IllegalArgumentException("Expected a dropped item")
                check(!drop.hasPickUpDelay() && (drop.target == null || drop.target == npc.uuid) &&
                    npc.distanceToSqr(drop) <= 4.0 && npc.hasLineOfSight(drop) && EventHooks.canEntityGrief(npc.level(), npc)) {
                    "Drop is reserved, out of reach or unavailable"
                }
                val item = drop.item.copy()
                check(!item.isEmpty && drop.isAlive) { "Drop is no longer available" }
                val slots = storageSlots.map { npc.storage.getItem(LOOT_START + it - MENU_LOOT_START).copy() }.toMutableList()
                insert(slots, item)
                for (i in slots.indices) npc.storage.setItem(LOOT_START + i, slots[i])
                npc.onItemPickup(drop)
                npc.take(drop, item.count)
                drop.discard()
                stack(item)
            }
            else -> throw IllegalArgumentException("Unknown NPC item method: $method")
        }
    }

    private fun JsonObject.only(vararg keys: String) {
        for (key in keySet()) require(key in keys) { "Unsupported item option: $key" }
    }

    /** Only called on a scratch inventory, so an exception cannot leave a half-inserted stack. */
    internal fun insert(slots: MutableList<ItemStack>, item: ItemStack) {
        var left = item.count
        for (empty in listOf(false, true)) for (i in slots.indices) {
            val here = slots[i]
            if (here.isEmpty != empty || (!empty && !ItemStack.isSameItemSameComponents(here, item))) continue
            val amount = minOf(left, item.maxStackSize - here.count)
            if (amount <= 0) continue
            slots[i] = item.copyWithCount(here.count + amount)
            left -= amount
            if (left == 0) return
        }
        error("Insufficient NPC storage space")
    }

    private fun destination(args: JsonObject): Int = when (args.str("destination", "hand")) {
        "head" -> 0
        "torso", "chest" -> 1
        "legs" -> 2
        "feet" -> 3
        "hand", "mainhand", "main-hand" -> MENU_MAIN_HAND
        "off-hand", "offhand" -> MENU_OFF_HAND
        else -> throw IllegalArgumentException("Unknown equipment destination")
    }

    private fun describe(slot: Int, item: ItemStack): JsonElement = stack(item).also {
        if (it is JsonObject) it.addProperty("slot", slot)
    }

    internal fun resolve(value: JsonElement): Item {
        require(value is JsonPrimitive) { "Expected item registry name or numeric id" }
        val registry = BuiltInRegistries.ITEM
        val item = when {
            value.isNumber -> {
                val id = obj("id" to value).int("id")
                require(id >= 0) { "Invalid item id" }
                registry.byId(id)
            }
            value.isString -> ResourceLocation.tryParse(value.asString)?.let { registry.getOptional(it).orElse(null) }
            else -> null
        }
        require(item != null && item !== Items.AIR) { "Unknown or empty item" }
        return item
    }

    private class Inventory(private val npc: GlbNpc) {
        private val equipment = GlbNpcEquipmentContainer(npc)

        private fun container(slot: Int): Container = if (slot in storageSlots) npc.storage else equipment

        private fun index(slot: Int): Int = when (slot) {
            in 0..MENU_MAIN_HAND -> slot
            MENU_OFF_HAND -> GlbNpcEquipmentContainer.SLOTS.lastIndex
            in storageSlots -> LOOT_START + slot - MENU_LOOT_START
            else -> throw IllegalArgumentException("Invalid or reserved NPC slot: $slot")
        }

        private operator fun get(slot: Int): ItemStack = container(slot).getItem(index(slot))

        private fun capacity(slot: Int, item: ItemStack): Int {
            val container = container(slot)
            if (!container.canPlaceItem(index(slot), item)) return 0
            return if (slot < MENU_MAIN_HAND) 1 else container.getMaxStackSize(item)
        }

        fun snapshot(): JsonObject {
            val slots = JsonArray()
            for (i in 0 until NPC_SLOT_COUNT) {
                slots.add(if (i == MENU_PROJECTILE) JsonNull.INSTANCE else describe(i, get(i)))
            }
            return obj(
                "id" to 0, "type" to "glbrender:glb_npc_editor", "title" to "NPC Inventory", "slots" to slots,
                "inventoryStart" to MENU_LOOT_START, "inventoryEnd" to NPC_SLOT_COUNT,
                "selectedItem" to JsonNull.INSTANCE, "hotbarStart" to -1, "quickBarSlot" to -1,
            )
        }

        /** A returned stack is a selector, never a source of items, counts or components to write. */
        fun source(args: JsonObject, dest: Int): Int {
            require(!args.has("item") || !args.has("itemType")) { "Use either item or itemType" }
            val raw = args.get("item") ?: args.get("itemType")
            val ref = raw as? JsonObject
            ref?.only("slot", "registryName", "name", "type", "id", "count", "damage", "maxDamage", "stackSize", "displayName")
            val item = when {
                raw == null -> null
                ref == null -> resolve(raw)
                else -> {
                    val ids = listOf("registryName", "name", "type", "id").mapNotNull { ref.get(it) }.map(::resolve)
                    require(ids.distinct().size <= 1) { "Conflicting item identifiers" }
                    ids.firstOrNull()
                }
            }
            val slot = if (args.has("slot")) args.int("slot") else if (ref?.has("slot") == true) ref.int("slot") else null
            if (slot != null && ref?.has("slot") == true) require(ref.int("slot") == slot) { "Conflicting source slots" }
            require(item != null || slot != null) { "Expected an item or source slot" }
            fun expected(key: String, min: Int = 0): Int? = ref?.takeIf { it.has(key) }?.int(key)?.also {
                require(it >= min) { "Invalid item $key" }
            }
            val count = expected("count", 1)
            val size = expected("stackSize", 1)
            val damage = expected("damage")
            val maxDamage = expected("maxDamage")
            val displayName = ref?.takeIf { it.has("displayName") }?.str("displayName")
            fun matches(i: Int): Boolean {
                val live = get(i)
                return !live.isEmpty && (item == null || live.item === item) &&
                    (count == null || count == live.count) && (size == null || size == live.maxStackSize) &&
                    (damage == null || damage == live.damageValue) && (maxDamage == null || maxDamage == live.maxDamage) &&
                    (displayName == null || displayName == live.hoverName.string)
            }
            if (slot != null) {
                check(matches(slot)) { "NPC stack no longer matches the requested slot" }
                return slot
            }
            if (matches(dest)) return dest
            return storageSlots.firstOrNull(::matches) ?: listOf(MENU_MAIN_HAND, MENU_OFF_HAND).firstOrNull(::matches)
                ?: error("Item not found in NPC inventory")
        }

        // Plan all writes before touching a real slot. In particular, check the reverse half of swaps
        // and the full capacity of putAway before removing anything from the source.
        private fun commit(changes: Map<Int, ItemStack>) {
            check(!npc.isUsingItem) { "NPC is using an item" }
            for ((slot, item) in changes) {
                check(item.isEmpty || item.count <= capacity(slot, item)) { "NPC slot $slot cannot accept this stack" }
            }
            for ((slot, item) in changes) container(slot).setItem(index(slot), item)
        }

        fun move(source: Int, dest: Int): JsonElement {
            val incoming = get(source)
            val existing = get(dest)
            check(!incoming.isEmpty) { "Source slot is empty" }
            if (source == dest) return describe(dest, existing)
            if (existing.isEmpty || ItemStack.isSameItemSameComponents(incoming, existing)) {
                val count = minOf(incoming.count, capacity(dest, incoming) - existing.count)
                check(count > 0) { "Destination cannot accept this item" }
                commit(mapOf(
                    source to incoming.copyWithCount(incoming.count - count),
                    dest to incoming.copyWithCount(existing.count + count),
                ))
            } else {
                commit(mapOf(source to existing.copy(), dest to incoming.copy()))
            }
            return describe(dest, get(dest))
        }

        fun putAway(source: Int, allowEmpty: Boolean): JsonElement {
            val item = get(source)
            if (item.isEmpty && allowEmpty) return JsonNull.INSTANCE
            check(!item.isEmpty) { "Source slot is empty" }
            val before = describe(source, item)
            val changes = linkedMapOf(source to ItemStack.EMPTY)
            var left = item.count
            for (empty in listOf(false, true)) {
                for (i in storageSlots) {
                    if (i == source) continue
                    val here = get(i)
                    if (here.isEmpty != empty || (!empty && !ItemStack.isSameItemSameComponents(item, here))) continue
                    val count = minOf(left, capacity(i, item) - here.count)
                    if (count <= 0) continue
                    changes[i] = item.copyWithCount(here.count + count)
                    left -= count
                    if (left == 0) {
                        commit(changes)
                        return before
                    }
                }
            }
            error("Insufficient NPC storage space")
        }
    }

    internal fun face(args: JsonObject, key: String = "faceVector"): Direction {
        val raw = args.get(key) ?: throw IllegalArgumentException("Missing $key")
        val direction = when {
            raw is JsonPrimitive && raw.isString -> Direction.byName(raw.asString.lowercase())
            raw is JsonPrimitive && raw.isNumber -> args.int(key).takeIf { it in 0..5 }?.let(Direction::from3DDataValue)
            else -> {
                val v = args.vec(key)
                Direction.entries.firstOrNull { v.x == it.stepX.toDouble() && v.y == it.stepY.toDouble() && v.z == it.stepZ.toDouble() }
            }
        }
        return direction ?: throw IllegalArgumentException("$key must identify a single block face")
    }

    private fun placeBlock(npc: GlbNpc, args: JsonObject): JsonElement {
        args.only("referenceBlock", "block", "faceVector", "hand", "offhand")
        require(args.has("referenceBlock") != args.has("block")) { "Provide exactly one referenceBlock or block" }
        require(!args.bool("offhand") && args.str("hand", "main") in setOf("right", "main", "mainHand")) {
            "NPC placement requires the main hand"
        }
        val support = BlockPos.containing(args.vec(if (args.has("referenceBlock")) "referenceBlock" else "block"))
        val face = face(args)
        val held = npc.mainHandItem.copy()
        val item = held.item as? BlockItem ?: error("Hold a block in the main hand")
        val block = item.block
        val desired = block.defaultBlockState()
        // The shared builder places a single state directly. Avoid items needing placement context,
        // custom data, special use logic or operator permissions.
        check(!npc.isUsingItem && !held.isEmpty && held.componentsPatch.isEmpty && item.javaClass == BlockItem::class.java &&
            block.asItem() === item && block !is GameMasterBlock && block.defaultDestroyTime() >= 0f && desired.properties.isEmpty()) {
            "NPC placement requires a plain, stateless block in the main hand"
        }
        val result = NpcBlockPlacement.tryPlace(npc, support.relative(face), desired, face) {
            val current = npc.mainHandItem
            if (!npc.isAlive || npc.isUsingItem || !ItemStack.matches(current, held)) false else {
                current.shrink(1)
                true
            }
        }
        check(result == NpcBlockPlacement.Result.PLACED) { "NPC placement failed: $result" }
        return JsonNull.INSTANCE
    }
}
