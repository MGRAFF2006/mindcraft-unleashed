package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.util.concurrent.CopyOnWriteArrayList

@Serializable
data class MachineInputDef(val item: String? = null, val tag: String? = null, val count: Int = 1)

@Serializable
data class MachineRecipeDef(val output: String, val count: Int = 1, val inputs: List<MachineInputDef>)

// loaded from mindcraft/mods/<modid>/machines/<name>.json
// omitted input/fuel slots let the menu route items, omitted output slots check all other block slots
@Serializable
data class MachineDef(
    val id: String = "",
    val blocks: List<String>,
    val item: String? = null,
    val inputSlots: List<Int>? = null,
    val inputRoles: Map<String, Int>? = null,
    val fuelSlot: Int? = null,
    val fuel: List<String>? = null,
    val outputSlots: List<Int>? = null,
    val button: Int? = null,
    val selectByButton: Boolean = false,
    val secondsPerBatch: Double = 10.0,
    val timeoutSeconds: Int = 300,
    val recipes: List<MachineRecipeDef> = emptyList(),
    val recipeTypes: List<String> = emptyList(),
) {
    val placeItem: String get() = item ?: blocks.first()

    fun problems(): List<String> = buildList {
        if (blocks.isEmpty()) add("'blocks' must name at least one block")
        if (recipes.isEmpty() && recipeTypes.isEmpty()) add("needs 'recipes' or 'recipeTypes'")
        if (timeoutSeconds <= 0) add("'timeoutSeconds' must be positive")
        if (button != null && selectByButton) add("use either 'button' or 'selectByButton', not both")
        recipes.forEachIndexed { i, r ->
            if (r.inputs.isEmpty()) add("recipes[$i] has no inputs")
            if (r.count <= 0) add("recipes[$i].count must be positive")
            r.inputs.forEachIndexed { j, input ->
                if ((input.item == null) == (input.tag == null)) add("recipes[$i].inputs[$j] needs exactly one of 'item' or 'tag'")
                if (input.count <= 0) add("recipes[$i].inputs[$j].count must be positive")
            }
        }
    }

    companion object {
        fun parse(text: String, id: String): Result<MachineDef> = try {
            val def = LenientJson.decodeFromString(serializer(), text).copy(id = id)
            val problems = def.problems()
            if (problems.isEmpty()) Result.success(def)
            else Result.failure(IllegalArgumentException(problems.joinToString("; ")))
        } catch (e: SerializationException) {
            Result.failure(IllegalArgumentException(e.message?.lineSequence()?.firstOrNull() ?: "invalid JSON"))
        } catch (e: IllegalArgumentException) {
            Result.failure(IllegalArgumentException(e.message ?: "invalid JSON"))
        }
    }
}

object Machines {
    private class Entry(val owner: String, val def: MachineDef)
    private val entries = CopyOnWriteArrayList<Entry>()

    fun register(owner: String, def: MachineDef) {
        entries.removeIf { it.def.id == def.id }
        entries.add(Entry(owner, def))
    }

    fun unregisterOwner(owner: String) { entries.removeIf { it.owner == owner } }

    fun get(id: String): MachineDef? = entries.firstOrNull { it.def.id == id }?.def

    fun all(): List<MachineDef> = entries.map { it.def }
}
