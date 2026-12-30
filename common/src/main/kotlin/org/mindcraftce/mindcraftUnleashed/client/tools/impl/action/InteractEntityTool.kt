package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.TamableAnimal
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object InteractEntityTool : TypedTool {
    override val name = "interactEntity"
    override val description = "Interact with a nearby entity: feed (breeds the two nearest), tame, " +
        "shear, milk, mount/ride, or dismount. Feed/tame need the right 'item' (like wheat for cows, " +
        "bone for wolves); horses are tamed by mounting repeatedly."
    override val parameters = listOf(
        ToolParameter("action", "string", "What to do",
            enum = listOf("feed", "tame", "shear", "milk", "mount", "dismount")),
        ToolParameter("entity", "string", "Target entity type, like 'cow', 'wolf', 'horse', 'boat' " +
            "(not needed for milk/dismount)", required = false),
        ToolParameter("item", "string", "Item to feed/tame with, like 'wheat', 'bone'", required = false)
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val entity = args.stringArg("entity")
        val item = args.stringArg("item")
        fun missing(what: String) = ToolResult.failed("No $what provided", ToolCodes.BAD_ARGS)
        return when (args.stringArg("action")?.lowercase()) {
            "feed" -> feed(agent, entity ?: return missing("entity type"), item ?: return missing("food item"))
            "tame" -> tame(agent, entity ?: return missing("entity type"), item ?: return missing("taming item"))
            "shear" -> shear(agent, entity ?: "sheep")
            "milk" -> milk(agent)
            "mount" -> mount(agent, entity ?: return missing("entity type"))
            "dismount" -> if (agent.entityInteraction.dismount()) ToolResult.ok("Dismounted")
                else ToolResult.failed("Could not dismount", ToolCodes.ENGAGE_FAILED)
            else -> ToolResult.failed("Unknown action: use feed, tame, shear, milk, mount or dismount", ToolCodes.BAD_ARGS)
        }
    }

    private suspend fun feed(agent: Agent, entityType: String, item: String): ToolResult {
        val world = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val food = Identifier.parse(item)
        if (!agent.inventoryOps.equip(food)) return ToolResult.failed("No '$item' in inventory", ToolCodes.MISSING_ITEM)
        val targets = onMainThread {
            world.entitiesForRendering()
                .filter { it != player && it.distanceToSqr(player) <= 1024.0 }
                .filter { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path.equals(entityType, ignoreCase = true) }
                .filter { agent.worldReader.canSee(it) }
                .sortedBy { it.distanceToSqr(player) }
                .take(2)
        }
        if (targets.isEmpty()) return ToolResult.failed("No '$entityType' found nearby", ToolCodes.NOT_FOUND)
        var fed = 0
        for (t in targets) {
            if (agent.inventoryOps.findItem(food) == null) break
            agent.inventoryOps.equip(food)
            if (agent.entityInteraction.approach(t) && agent.entityInteraction.interact(t)) fed++
        }
        return if (fed > 0) ToolResult.ok("Fed $item to $fed $entityType")
            else ToolResult.failed("Could not feed any $entityType", ToolCodes.ENGAGE_FAILED)
    }

    private suspend fun tame(agent: Agent, entityType: String, item: String): ToolResult {
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return ToolResult.failed("No '$entityType' found nearby", ToolCodes.NOT_FOUND)
        val id = Identifier.parse(item)
        if (!agent.entityInteraction.approach(entity)) return ToolResult.failed("Could not reach $entityType", ToolCodes.UNREACHABLE)
        fun tamed() = entity is TamableAnimal && entity.isTame
        repeat(16) {
            if (tamed()) return ToolResult.ok("Tamed $entityType")
            if (entity.isRemoved) return ToolResult.failed("$entityType is gone", ToolCodes.NOT_FOUND)
            if (agent.inventoryOps.findItem(id) == null) return ToolResult.failed("Ran out of $item before taming", ToolCodes.MISSING_ITEM)
            agent.inventoryOps.equip(id)
            agent.entityInteraction.interact(entity)
        }
        return if (tamed()) ToolResult.ok("Tamed $entityType")
            else ToolResult.failed("Tried to tame $entityType but it didn't work (may need a different item)", ToolCodes.ENGAGE_FAILED)
    }

    internal suspend fun shear(agent: Agent, entityType: String): ToolResult =
        useOnNearest(agent, "shears", entityType, "No shears in inventory", "Sheared $entityType",
            "Could not shear $entityType (already sheared?)")

    internal suspend fun milk(agent: Agent): ToolResult =
        useOnNearest(agent, "bucket", "cow", "No empty bucket in inventory", "Milked the cow", "Could not milk the cow")

    private suspend fun useOnNearest(agent: Agent, tool: String, entityType: String, noTool: String, ok: String, failed: String): ToolResult {
        if (!agent.inventoryOps.equip(Identifier.parse(tool))) return ToolResult.failed(noTool, ToolCodes.MISSING_ITEM)
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return ToolResult.failed("No '$entityType' found nearby", ToolCodes.NOT_FOUND)
        if (!agent.entityInteraction.approach(entity)) return ToolResult.failed("Could not reach $entityType", ToolCodes.UNREACHABLE)
        return if (agent.entityInteraction.interact(entity)) ToolResult.ok(ok) else ToolResult.failed(failed, ToolCodes.ENGAGE_FAILED)
    }

    private suspend fun mount(agent: Agent, entityType: String): ToolResult {
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return ToolResult.failed("No '$entityType' found nearby", ToolCodes.NOT_FOUND)
        return if (agent.entityInteraction.mount(entity)) ToolResult.ok("Mounted $entityType")
        else ToolResult.failed("Could not mount $entityType (may be untamed, or you couldn't reach it)", ToolCodes.ENGAGE_FAILED)
    }
}
