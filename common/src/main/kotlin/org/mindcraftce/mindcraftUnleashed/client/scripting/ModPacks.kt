package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.client.skills.ProcessInput
import org.mindcraftce.mindcraftUnleashed.client.skills.ProcessRecipe
import org.mindcraftce.mindcraftUnleashed.core.str
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

const val GLOBAL_PACK = "_global"

// mod pack dir (human pack in mindcraft/mods/<id>/ or bot layer in <library>/packs/<id>/)
data class ModPack(val id: String, val dir: Path, val auto: Boolean = false, val staging: Boolean = false) {
    val namespace: String? get() = if (id == GLOBAL_PACK) null else id

    val owner: String get() = if (staging) id + STAGING_SUFFIX else if (auto) id + AUTO_SUFFIX else id

    fun scripts(): List<Path> = listFiles(dir) { it.extension == "js" } +
        (if (auto) AUTO_SCRIPT_DIRS.flatMap { d -> listFiles(dir.resolve(d)) { it.extension == "js" } } else emptyList()) +
        (if (staging) listFiles(dir.resolve("tests")) { it.extension == "js" } else emptyList())

    fun machineFiles(): List<Path> = listFiles(dir.resolve("machines")) { it.extension == "json" }

    fun knowledgeFiles(): List<Path> = listFiles(dir) { it.extension == "md" } +
        (if (auto) listFiles(dir.resolve("knowledge")) { it.extension == "md" } else emptyList())

    val actionsFile: Path get() = dir.resolve(ACTIONS_FILE)
    val storeFile: Path get() = dir.resolve(STORE_FILE)

    fun scriptName(file: Path): String = dir.relativize(file).invariantSeparatorsPathString

    companion object {
        const val ACTIONS_FILE = "actions.json"
        const val STORE_FILE = "store.json"
        const val AUTO_SUFFIX = "+auto"
        const val STAGING_SUFFIX = "+staging"
        val AUTO_SCRIPT_DIRS = listOf("tools", "providers", "recipes")

        private fun listFiles(dir: Path, keep: (Path) -> Boolean): List<Path> {
            if (!dir.isDirectory()) return emptyList()
            return Files.list(dir).use { s -> s.filter { !it.isDirectory() && keep(it) }.sorted().toList() }
        }
    }
}

object PackDiscovery {
    data class Found(val enabled: List<ModPack>, val disabled: List<String>)

    private val ID = Regex("[a-z0-9_.-]+")

    fun discover(root: Path, auto: Boolean = false, isModLoaded: (String) -> Boolean): Found {
        if (!root.isDirectory()) return Found(emptyList(), emptyList())
        val dirs = Files.list(root).use { s ->
            s.filter { it.isDirectory() }
                .map { it.name.trimEnd('/') }
                .toList()
        }
            .filter { it.matches(ID) && !it.startsWith(".") }
            .sortedWith(compareBy({ it != GLOBAL_PACK }, { it }))
        val (on, off) = dirs.partition { it == GLOBAL_PACK || isModLoaded(it) }
        return Found(on.map { ModPack(it, root.resolve(it), auto) }, off)
    }

    fun fingerprint(root: Path): List<String> {
        if (!root.isDirectory()) return emptyList()
        return Files.walk(root).use { s ->
            s.filter { !it.isDirectory() && it.name != ModPack.STORE_FILE && !root.relativize(it).toString().startsWith(".") }
                .map { "${root.relativize(it).invariantSeparatorsPathString}:${Files.size(it)}:${it.getLastModifiedTime().toMillis()}" }
                .sorted()
                .toList()
        }
    }
}

class PackStore(private val file: Path) {
    private val values = LinkedHashMap<String, JsonElement>()

    init {
        if (file.exists()) {
            runCatching {
                values.putAll(LenientJson.decodeFromString(MapSerializer(String.serializer(), JsonElement.serializer()), file.readText()))
            }
        }
    }

    @Synchronized fun get(key: String): JsonElement? = values[key]

    @Synchronized fun keys(): List<String> = values.keys.toList()

    @Synchronized fun set(key: String, value: JsonElement): Boolean {
        val previous = values.put(key, value)
        val text = encode()
        if (text.length > MAX_BYTES) {
            if (previous == null) values.remove(key) else values[key] = previous
            return false
        }
        write(text)
        return true
    }

    @Synchronized fun remove(key: String): Boolean {
        if (values.remove(key) == null) return false
        write(encode())
        return true
    }

    private fun encode() = FileJson.encodeToString(MapSerializer(String.serializer(), JsonElement.serializer()), values)

    private fun write(text: String) {
        file.parent.createDirectories()
        file.writeText(text)
    }

    companion object {
        const val MAX_BYTES = 256 * 1024
    }
}

data class PackToolSpec(
    val name: String,
    val description: String,
    val parameters: List<ToolParameter>,
    val isAction: Boolean = true,
    val timeoutMs: Long = 0,
    val file: String? = null,
)

data class PackTestSpec(val name: String, val setup: List<String> = emptyList(), val timeoutMs: Long = 0, val file: String? = null)

data class PackProviderSpec(val key: String, val description: String, val file: String? = null)

data class PackScriptResult(
    val tools: List<PackToolSpec> = emptyList(),
    val providers: List<PackProviderSpec> = emptyList(),
    val recipeTypes: List<String> = emptyList(),
    val eventHandlers: Int = 0,
    val errors: List<String> = emptyList(),
    val recipeTypeFiles: Map<String, String> = emptyMap(),
    val tests: List<PackTestSpec> = emptyList(),
)

data class PackStatus(
    val id: String,
    val scripts: Int,
    val machines: List<String>,
    val tools: List<String>,
    val providers: List<String>,
    val recipeTypes: List<String>,
    val actions: List<String>,
    val eventHandlers: Int,
    val knowledge: Boolean,
    val errors: List<String>,
    val javaAccessRequested: List<String> = emptyList(),
    val javaAccessGranted: List<String> = emptyList(),
    val voiceRequested: List<String> = emptyList(),
    val voiceGranted: List<String> = emptyList(),
    val defaultTools: Boolean = false,
    val auto: Boolean = false,
)

object PackActions {
    private val serializer = ListSerializer(SavedActionData.serializer())

    fun read(file: Path): List<SavedActionData> =
        if (!file.exists()) emptyList() else LenientJson.decodeFromString(serializer, file.readText())

    fun write(file: Path, actions: List<SavedActionData>) {
        file.parent.createDirectories()
        file.writeText(FileJson.encodeToString(serializer, actions))
    }
}

object PackRecipes {
    fun fromScriptJson(text: String, defaultMachine: String?, source: String, tags: (String) -> List<String>): List<ProcessRecipe> {
        val root = runCatching { LenientJson.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val list = when (root) {
            is JsonArray -> root
            is JsonObject -> JsonArray(listOf(root))
            else -> return emptyList()
        }
        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val out = o.str("output")?.let(Identifier::tryParse) ?: return@mapNotNull null
            val machine = o.str("machine") ?: defaultMachine ?: return@mapNotNull null
            val inputs = (o["inputs"] as? JsonArray)?.mapNotNull { inEl ->
                val i = inEl as? JsonObject ?: return@mapNotNull null
                val names = i.str("item")?.let { listOf(it) }
                    ?: i.str("tag")?.let { tags(it.removePrefix("#")) }
                    ?: (i["items"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?: emptyList()
                val accepted = names.mapNotNull(Identifier::tryParse).toCollection(LinkedHashSet())
                if (accepted.isEmpty()) null else ProcessInput(accepted, i.int("count") ?: 1, i.str("role"), i["keep"] == JsonPrimitive(true))
            }.orEmpty()
            if (inputs.isEmpty()) null else ProcessRecipe(out, (o.int("count") ?: 1).coerceAtLeast(1), inputs, machine, source)
        }
    }
}

// regex fallback to find provider keys when graaljs isn't installed
object PackSourceScan {
    private val PROVIDER = Regex("""registerProvider\s*\(\s*\{[^}]*?\b(?:item|tag)\s*:\s*["']([^"']+)["']""")

    fun providerKeys(source: String): List<String> = PROVIDER.findAll(source).map { it.groupValues[1] }.toList()
}
