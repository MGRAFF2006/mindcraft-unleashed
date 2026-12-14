package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import java.lang.reflect.Modifier

data class Observation(
    val blocks: Map<String, String>,
    val entities: Map<String, Int>,
    val inventory: Map<String, Int>,
    val screen: String?,
) {
    companion object {
        // game thread
        fun take(agent: Agent, origin: BlockPos, radius: Int = 6): Observation {
            val p = agent.client.player ?: error("no player")
            val level = agent.client.level ?: error("no level")
            val blocks = LinkedHashMap<String, String>()
            for (dx in -radius..radius) {
                for (dy in -1..radius) {
                    for (dz in -radius..radius) {
                        val info = BlockStates.read(level, origin.offset(dx, dy, dz))
                        if (info.id.path == "air" || (dy == -1 && info.id.namespace == "minecraft")) continue
                        val props = info.properties.takeIf { it.isNotEmpty() }
                            ?.entries
                            ?.sortedBy { it.key }
                            ?.joinToString(",", "[", "]") { "${it.key}=${it.value}" }
                            ?: ""
                        val be = info.blockEntity?.let { " +be" } ?: ""
                        blocks["$dx,$dy,$dz"] = "${info.id}$props$be"
                    }
                }
            }
            val maxDistSq = (radius + 4.0) * (radius + 4.0)
            val center = Vec3.atCenterOf(origin)
            val entities = level.entitiesForRendering()
                .filter { it !== p && it.distanceToSqr(center) < maxDistSq }
                .groupBy { e ->
                    if (e is ItemEntity) "item ${e.item.itemId}"
                    else BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString()
                }
                .mapValues { it.value.size }
            val inv = p.inventory.nonEmptyStacks()
                .groupBy({ it.value.itemId.toString() }, { it.value.count })
                .mapValues { it.value.sum() }
            val menu = p.containerMenu.takeIf { it !== p.inventoryMenu }
            val screen = menu?.let { m ->
                val type = runCatching { BuiltInRegistries.MENU.getKey(m.type)?.toString() }.getOrNull() ?: "?"
                val filled = m.slots
                    .filter { it.container !is Inventory && it.hasItem() }
                    .joinToString { "${it.index}=${it.item.itemId} x${it.item.count}" }
                "menu $type (${m.javaClass.name})" + if (filled.isEmpty()) ", its own slots empty" else ", slots $filled"
            } ?: agent.client.currentScreen()?.let { "screen ${it.javaClass.name}" }
            return Observation(blocks, entities, inv, screen)
        }

        fun diff(before: Observation, after: Observation): String {
            val out = mutableListOf<String>()
            val keys = (before.blocks.keys + after.blocks.keys)
                .filter { before.blocks[it] != after.blocks[it] }
                .sortedWith(compareBy({ k -> k.split(',').sumOf { it.toInt() * it.toInt() } }, { it }))
            if (keys.isNotEmpty()) {
                val head = keys.take(12).joinToString("; ") { "$it: ${before.blocks[it] ?: "air"} -> ${after.blocks[it] ?: "air"}" }
                val tail = if (keys.size > 12) "; ... ${keys.size - 12} more" else ""
                out += "blocks (offset from the area): $head$tail"
            }
            counts("entities", before.entities, after.entities)?.let { out += it }
            counts("inventory", before.inventory, after.inventory)?.let { out += it }
            if (before.screen != after.screen) out += "open now: ${after.screen ?: "no screen"}"
            return out.joinToString("\n").ifEmpty { "nothing changed" }
        }

        private fun counts(label: String, a: Map<String, Int>, b: Map<String, Int>): String? {
            val changed = (a.keys + b.keys).sorted().mapNotNull { k ->
                val d = (b[k] ?: 0) - (a[k] ?: 0)
                if (d == 0) null else "$k ${if (d > 0) "+$d" else "$d"}"
            }
            return changed.takeIf { it.isNotEmpty() }?.let { "$label: ${it.joinToString()}" }
        }

        // instance fields on target declared by classes matching own, up to depth levels
        fun fields(target: Any, own: (String) -> Boolean, depth: Int = 1, maxChars: Int = 3_000): String {
            val lines = mutableListOf<String>()
            var c: Class<*>? = target.javaClass
            while (c != null && c != Any::class.java) {
                if (own(c.name)) {
                    for (f in c.declaredFields.sortedBy { it.name }) {
                        if (Modifier.isStatic(f.modifiers) || f.isSynthetic) continue
                        val v = runCatching {
                            f.isAccessible = true
                            f.get(target)
                        }.getOrElse {
                            lines += "${f.name}: (not readable)"
                            continue
                        }
                        lines += "${f.name}: ${render(v, own, depth)}"
                    }
                }
                c = c.superclass
            }
            val body = lines.joinToString("\n") { "  $it" }.let {
                if (it.length > maxChars) it.take(maxChars) + "\n  ..." else it
            }
            return "${target.javaClass.name}\n$body"
        }

        private fun render(v: Any?, own: (String) -> Boolean, depth: Int): String = when (v) {
            null -> "null"
            is Number, is Boolean, is Char, is Enum<*> -> v.toString()
            is CharSequence -> "\"${v.toString().take(80)}\""
            is ItemStack -> if (v.isEmpty) "empty stack" else "${v.itemId} x${v.count}"
            is BlockPos -> "(${v.x}, ${v.y}, ${v.z})"
            is Identifier -> v.toString()
            is Collection<*> -> {
                val preview = if (v.isEmpty()) "" else {
                    " " + v.take(4).joinToString(", ", "{", if (v.size > 4) ", ...}" else "}") { render(it, own, 0) }
                }
                "${v.javaClass.simpleName}[${v.size}]$preview"
            }
            is Map<*, *> -> "${v.javaClass.simpleName}[${v.size}]"
            is Array<*> -> "array[${v.size}]"
            is IntArray -> v.take(8).toString()
            else -> if (depth > 0 && own(v.javaClass.name)) {
                val inner = generateSequence<Class<*>>(v.javaClass) { it.superclass }
                    .takeWhile { own(it.name) }
                    .flatMap { it.declaredFields.asSequence() }
                    .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
                    .take(10)
                    .mapNotNull { f ->
                        runCatching {
                            f.isAccessible = true
                            "${f.name}=${render(f.get(v), own, 0)}"
                        }.getOrNull()
                    }
                    .toList()
                "${v.javaClass.simpleName}{${inner.joinToString()}}"
            } else {
                v.javaClass.simpleName.ifEmpty { v.javaClass.name.substringAfterLast('.') }
            }
        }
    }
}
