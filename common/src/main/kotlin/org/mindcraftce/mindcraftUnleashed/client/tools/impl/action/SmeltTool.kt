package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.item.crafting.RecipePropertySet
import net.minecraft.world.level.GameType
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object SmeltTool : TypedTool {
    override val name = "smelt"
    override val description = "Smelt items. Handles everything itself: finds the nearest usable furnace, or " +
        "places/crafts one if there's none free, adds fuel from your inventory, and collects the output. " +
        "Returns a clear reason if you lack the item or fuel. No need to manage furnaces yourself"
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to smelt, like 'raw_iron', 'cobblestone'"),
        ToolParameter("count", "integer", "Number to smelt", required = false),
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val itemName = args.stringArg("item") ?: return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
        val count = args.intArg("count") ?: 1
        val itemId = ItemNames.resolve(itemName) ?: onMainThread {
            if (!agent.activeSurvivalHelper()) return@onMainThread null
            inventoryLabel(itemName) { id ->
                val held = agent.client.player?.inventory?.nonEmptyStacks()
                    ?.any { (slot, stack) -> slot in 0..35 && stack.itemId == id } == true
                if (held) ItemNames.displayNameIfDifferent(id) else null
            }
        } ?: return ToolResult.failed("No item named '$itemName'", ToolCodes.BAD_ARGS)

        if (count > 0) onMainThread { checkInput(agent, itemId, directRequest = true) }?.let { return it }
        val result = agent.crafting.smelt(itemId, count)
        return when {
            !result.success -> ToolResult.failed(result.message, ToolCodes.SMELT_FAILED)
            result.amountSmelted < count -> ToolResult.partial(result.message, ToolCodes.INCOMPLETE)
            else -> ToolResult.ok(result.message)
        }
    }

    // A worker can copy the ID and quoted translation together from BotState.getInventoryText.
    internal fun inventoryLabel(name: String, heldLabel: (Identifier) -> String?): Identifier? {
        val id = Identifier.tryParse(name.substringBefore(" \"")) ?: return null
        val label = heldLabel(id) ?: return null
        return id.takeIf { name == "${idString(id)} \"$label\"" }
    }

    // The helper may start walking to a furnace before it calls smelt. Check at pickup too.
    internal fun pickupHint(agent: Agent, gains: Map<Identifier, Int>): String {
        if (!agent.activeSurvivalHelper()) return ""
        val player = agent.client.player ?: return ""
        val hungry = FoodPolicy.shouldEat(player.foodData.foodLevel, player.health, player.maxHealth, hostileClose = false)
        val autoMeal = if (agent.config.behavior.autoEat && hungry) {
            agent.inventoryOps.findFood()?.let { player.inventory.getItem(it).itemId }
        } else null
        return mealAdvice(gains, autoMeal, { agent.inventoryOps.countItem(it) > 0 }) { checkInput(agent, it) }
    }

    internal fun mealAdvice(
        gains: Map<Identifier, Int>, autoMeal: Identifier?,
        held: (Identifier) -> Boolean, check: (Identifier) -> ToolResult?
    ): String = buildString {
        val fish = Identifier.parse("tropical_fish")
        // A multi-kill hunt reports cumulative pickups, including meals already eaten.
        val missing = gains.filter { (id, count) ->
            count > 0 && id.namespace == Identifier.DEFAULT_NAMESPACE &&
                (id == fish || AcquisitionRegistry.SMELT_INPUT["cooked_${id.path}"] == id.path) && !held(id)
        }
        if (missing.isNotEmpty()) {
            append(" No ${missing.keys.joinToString { it.path }} left in inventory. Skip the furnace for these drops.")
        }
        val uncookableFish = (gains[fish] ?: 0) > 0 && fish !in missing && check(fish) != null
        if (uncookableFish) append(" Skip the furnace for tropical_fish. The smelt tool cannot cook it.")
        if (autoMeal == null || autoMeal.namespace != Identifier.DEFAULT_NAMESPACE ||
            autoMeal in missing || (gains[autoMeal] ?: 0) <= 0) return@buildString
        if (autoMeal != fish && autoMeal.path !in AcquisitionRegistry.SMELT_INPUT.values) return@buildString
        append(" Auto-eat may use ${autoMeal.path} immediately.")
        if (autoMeal != fish || !uncookableFish)
            append(" Check inventory before cooking. The smelt tool handles furnace travel.")
    }

    // A previous pickup is not proof that the fish survived auto-eat during the walk.
    internal fun missingInput(item: Identifier, directRequest: Boolean, autoEat: Boolean): ToolResult? {
        if (!directRequest || item != Identifier.parse("tropical_fish")) return null
        val warning = if (autoEat) " Auto-eat may have used it." else ""
        return ToolResult.failed("No tropical_fish in hotbar or backpack.$warning Check hunger and inventory. " +
            "For cooked fish use cod or salmon. Skip the furnace trip until you have food to cook.", ToolCodes.SMELT_FAILED)
    }

    private fun checkInput(agent: Agent, item: Identifier, directRequest: Boolean = false): ToolResult? {
        val client = agent.client
        val published = client.singleplayerServer?.isPublished
        val survival = client.gameMode?.playerMode == GameType.SURVIVAL
        if (!shouldCheckRecipes(agent.config.behavior.agentMode, published, survival)) return null
        val player = client.player ?: return null
        val stack = player.inventory.nonEmptyStacks()
            .firstOrNull { (slot, held) -> slot in 0..35 && held.itemId == item }?.value
            ?: return missingInput(item, directRequest && agent.activeSurvivalHelper(), agent.config.behavior.autoEat)
        val recipes = client.level?.recipeAccess() ?: return null
        // Use the same synced inputs as furnace menus, including mod and datapack recipes.
        // EMPTY is the client's fallback before an input set has arrived.
        fun accepts(key: ResourceKey<RecipePropertySet>): Boolean? =
            recipes.propertySet(key).takeUnless { it === RecipePropertySet.EMPTY }?.test(stack)
        return inputFailure(item, accepts(RecipePropertySet.FURNACE_INPUT),
            accepts(RecipePropertySet.SMOKER_INPUT), accepts(RecipePropertySet.BLAST_FURNACE_INPUT))
    }

    internal fun shouldCheckRecipes(mode: AgentMode, published: Boolean?, survival: Boolean) =
        mode == AgentMode.HELPER && published == false && survival

    internal fun inputFailure(item: Identifier, furnace: Boolean?, smoker: Boolean?, blast: Boolean?): ToolResult? {
        if (furnace != false || smoker != false || blast != false) return null
        val reason = "No recipe for ${idString(item)} in a furnace, smoker or blast furnace."
        val advice = if (item == Identifier.parse("rotten_flesh")) {
            " Hunt a nearby cow or pig for fresh food. " +
                "At ${FoodPolicy.STARVING}/20 food or below, use eat as a last resort."
        } else ""
        return ToolResult.failed(reason + advice, ToolCodes.SMELT_FAILED)
    }
}
