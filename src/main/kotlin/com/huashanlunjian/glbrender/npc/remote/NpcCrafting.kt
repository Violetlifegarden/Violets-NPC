package com.huashanlunjian.glbrender.npc.remote

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.GlbNpcInventory
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.player.StackedContents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingInput
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.item.crafting.ShapelessRecipe
import net.minecraft.world.level.block.Blocks

/** Plan ordinary server recipes on copies of the nine NPC storage slots. Only commit a complete plan. */
internal object NpcCrafting {
    val methods = setOf("recipesFor", "recipesAll", "craft")
    private const val MAX_BATCHES = 64

    fun call(npc: GlbNpc, method: String, args: JsonObject): JsonElement {
        val level = npc.level()
        val table = args.get("craftingTable")
        val size = when {
            table == null || table.isJsonNull -> 2
            table.isJsonPrimitive -> {
                val enabled = args.bool("craftingTable")
                require(!enabled || method != "craft") { "Use the coordinates of a nearby crafting table" }
                if (enabled) 3 else 2
            }
            else -> {
                val pos = BlockPos.containing(args.vec("craftingTable"))
                if (method == "craft") {
                    check(NpcWorld.reachable(npc, pos) && level.getBlockState(pos).`is`(Blocks.CRAFTING_TABLE)) { "Crafting table unavailable" }
                }
                3
            }
        }
        val storage = npc.storage
        val before = List(GlbNpcInventory.LOOT_SLOTS) { storage.getItem(GlbNpcInventory.LOOT_START + it).copy() }
        val contents = StackedContents()
        for (item in before) if (item.componentsPatch.isEmpty) contents.accountSimpleStack(item)
        fun supported(recipe: CraftingRecipe) = (recipe is ShapedRecipe || recipe is ShapelessRecipe) &&
            !recipe.isSpecial && !recipe.isIncomplete && recipe.ingredients.size in 1..size * size && recipe.canCraftInDimensions(size, size)
        if (method != "craft") {
            val raw = requireNotNull(args.get("itemType")) { "Expected itemType" }
            val ref = if (raw is JsonObject) raw.get("registryName") ?: raw.get("name") ?: raw.get("id") ?: raw.get("type") else raw
            val item = NpcItems.resolve(requireNotNull(ref) { "Missing item identifier" })
            val minimum = args.int("minResultCount", 1)
            require(minimum > 0) { "minResultCount must be positive" }
            val results = JsonArray()
            for (holder in level.recipeManager.getAllRecipesFor(RecipeType.CRAFTING)) {
                val recipe = holder.value()
                val output = recipe.getResultItem(level.registryAccess())
                if (output.isEmpty || output.item !== item || !supported(recipe)) continue
                val count = 1 + (minimum - 1) / output.count
                if (method == "recipesFor" && (count > MAX_BATCHES || !contents.canCraft(recipe, null, count))) continue
                val cells = recipe.ingredients.map { input ->
                    if (input.isEmpty) obj("id" to -1, "count" to 0) else {
                        val choices = input.items.take(64).filterNot { it.isEmpty }.map(::describe)
                        (choices.firstOrNull()?.deepCopy() ?: obj("count" to 1)).apply {
                            add("choices", JsonArray().also { a -> choices.forEach(a::add) })
                        }
                    }
                }
                val shape = if (recipe is ShapedRecipe) "inShape" to cells.chunked(recipe.width) else "ingredients" to cells
                results.add(obj("id" to holder.id().toString(), "result" to describe(output),
                    "requiresTable" to !recipe.canCraftInDimensions(2, 2), shape))
                if (results.size() >= 32) break
            }
            return results
        }

        val count = args.int("count", 1)
        require(count in 1..MAX_BATCHES) { "count must be 1..$MAX_BATCHES batches" }
        val name = (args.get("recipe") as? JsonObject)?.str("id") ?: args.str("recipe")
        val id = requireNotNull(ResourceLocation.tryParse(name)) { "Invalid recipe id" }
        val recipe = level.recipeManager.byKey(id).orElse(null)?.value() as? CraftingRecipe
        require(recipe != null && supported(recipe)) { "Unknown recipe, unsupported type or missing table" }
        val choices = IntArrayList()
        check(contents.canCraft(recipe, choices, count)) { "Missing plain ingredients" }
        val after = before.map { it.copy() }.toMutableList()
        val width = if (recipe is ShapedRecipe) recipe.width else size
        val cells = MutableList(size * size) { ItemStack.EMPTY }
        for (i in 0 until choices.size) {
            val needed = StackedContents.fromStackingIndex(choices.getInt(i))
            if (needed.isEmpty) continue
            var left = count
            for (slot in after) {
                if (!slot.componentsPatch.isEmpty || !ItemStack.isSameItemSameComponents(slot, needed)) continue
                val take = minOf(left, slot.count)
                slot.shrink(take)
                left -= take
                if (left == 0) break
            }
            check(left == 0) { "Ingredients changed" }
            cells[i / width * size + i % width] = needed.copyWithCount(1)
        }
        val input = CraftingInput.of(size, size, cells)
        check(recipe.matches(input, level)) { "Ingredients do not match recipe" }
        val output = recipe.assemble(input, level.registryAccess())
        check(!output.isEmpty && output.isItemEnabled(level.enabledFeatures()) && ItemStack.matches(output, recipe.getResultItem(level.registryAccess()))) {
            "Dynamic or disabled result"
        }
        val returns = listOf(output) + recipe.getRemainingItems(input)
        repeat(count) { for (item in returns) if (!item.isEmpty) NpcItems.insert(after, item) }
        check(npc.isAlive && before.indices.all { ItemStack.matches(before[it], storage.getItem(GlbNpcInventory.LOOT_START + it)) }) {
            "NPC storage changed"
        }
        for (i in after.indices) storage.setItem(GlbNpcInventory.LOOT_START + i, after[i])
        return obj("recipe" to id.toString(), "count" to count, "result" to describe(output), "total" to count * output.count)
    }

    private fun describe(item: ItemStack) = stack(item).asJsonObject.apply {
        addProperty("id", BuiltInRegistries.ITEM.getId(item.item))
    }
}
