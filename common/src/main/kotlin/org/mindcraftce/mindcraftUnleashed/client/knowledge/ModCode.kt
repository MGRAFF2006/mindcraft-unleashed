package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

object ModCode {
    private val logger = LoggerFactory.getLogger("MindcraftModCode")
    private const val KEEP = 3
    private val indexes = object : LinkedHashMap<String, CodeIndex>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CodeIndex>) = size > KEEP
    }

    @Volatile var source: (String) -> Pair<String, List<Path>>? = ::loaded

    fun source(modId: String): Pair<String, List<Path>>? = source.invoke(modId)

    private fun loaded(modId: String): Pair<String, List<Path>>? {
        val p = runCatching { Platform.INSTANCE }.getOrNull() ?: return null
        val version = p.loadedMods().firstOrNull { it.id == modId }?.version ?: return null
        return version to (p.modRoots()[modId] ?: return null)
    }

    fun index(modId: String): CodeIndex? {
        synchronized(indexes) { indexes[modId]?.let { return it } }
        val (version, roots) = source.invoke(modId) ?: return null
        val started = System.currentTimeMillis()
        val built = CodeIndex.build(modId, version, roots)
        logger.info("Indexed {} {}: {} classes in {} ms", modId, version, built.classes.size, System.currentTimeMillis() - started)
        runCatching { storeSignatures(built) }.onFailure { logger.warn("Could not store signatures of {}: {}", modId, it.message) }
        synchronized(indexes) { indexes[modId] = built }
        return built
    }

    fun clear() = synchronized(indexes) { indexes.clear() }

    private val signaturesSerializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    private fun storeSignatures(index: CodeIndex) {
        val file = Library.cache(index.modId, index.version).resolve("signatures.json")
        if (file.exists()) return
        file.parent.createDirectories()
        file.writeText(FileJson.encodeToString(signaturesSerializer, index.signatures()))
    }

    fun storedVersions(modId: String, except: String?): List<String> {
        val dir = Library.cacheVersions(modId)
        if (!dir.isDirectory()) return emptyList()
        return dir.listDirectoryEntries().filter { it.resolve("signatures.json").exists() }.map { it.name }.filter { it != except?.let(Library::safe) }.sorted()
    }

    fun storedSignatures(modId: String, version: String): Map<String, List<String>>? {
        val file = Library.cache(modId, version).resolve("signatures.json")
        if (!Files.isRegularFile(file)) return null
        return runCatching { LenientJson.decodeFromString(signaturesSerializer, file.readText()) }.getOrNull()
    }

    data class Diff(val addedClasses: List<String>, val removedClasses: List<String>, val changed: Map<String, Pair<List<String>, List<String>>>)

    fun diff(old: Map<String, List<String>>, new: Map<String, List<String>>): Diff {
        val changed = LinkedHashMap<String, Pair<List<String>, List<String>>>()
        for ((cls, members) in new) {
            val before = old[cls] ?: continue
            val removed = before - members.toSet()
            val added = members - before.toSet()
            if (removed.isNotEmpty() || added.isNotEmpty()) changed[cls] = removed to added
        }
        return Diff((new.keys - old.keys).sorted(), (old.keys - new.keys).sorted(), changed)
    }
}
