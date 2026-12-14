package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.modknowledge.PromptPackLoader
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import java.nio.file.Path

class KnowledgeLibrary(
    private val promptFiles: PromptFiles,
    private val gameDir: Path,
    private val packKnowledge: () -> String = { "" },
    private val packOverview: () -> String = { "" },
    private val maxPackChars: () -> Int = { Int.MAX_VALUE },
    private val cardsLine: () -> String = { "" },
) {

    fun toText(): String {
        val sb = StringBuilder()
        sb.appendLine("RESOURCE GATHERING CHAINS:")
        sb.appendLine(promptFiles.load("resource-chains"))
        val packs = PromptPackLoader.load(gameDir)
        if (packs.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("MOD / SERVER KNOWLEDGE PACKS:")
            sb.appendLine(packs)
        }
        return sb.toString().trim()
    }

    fun dynamicCatalogText(savedSkills: List<String> = emptyList()): String {
        val parts = mutableListOf<String>()
        val overview = packOverview().trim()
        if (overview.isNotBlank()) {
            val cap = maxPackChars().coerceAtLeast(256)
            val body = if (overview.length <= cap) overview
            else overview.take(cap).trimEnd() + "\n...(truncated; use knowledge(query) for details)"
            parts += "Loaded mod packs (use knowledge(query) for full notes):\n$body"
        }
        cardsLine().trim().takeIf { it.isNotBlank() }?.let { parts += it }
        if (savedSkills.isNotEmpty()) {
            parts += "Saved skills (Task can invoke via useTool or directly): ${savedSkills.joinToString(", ")}"
        }
        return parts.joinToString("\n\n")
    }
}
