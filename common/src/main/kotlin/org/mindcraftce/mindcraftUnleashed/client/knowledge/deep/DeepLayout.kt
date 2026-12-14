package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.mindcraftce.mindcraftUnleashed.client.scripting.LayerChange
import org.mindcraftce.mindcraftUnleashed.core.packs.PackManifest
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

object DeepLayout {
    const val BY = "deep"
    const val PROGRESSION = "knowledge/progression.md"
    const val PITFALLS = "knowledge/pitfalls.md"
    const val CODE_NOTES = "knowledge/code-notes.md"

    fun systemPage(cls: String): String = "knowledge/system-" + cls.substringAfterLast('.').substringAfterLast('$').replace(Regex("[^A-Za-z0-9_-]"), "") + ".md"

    fun crossPage(other: String): String = "knowledge/cross-" + other.replace(Regex("[^A-Za-z0-9_-]"), "") + ".md"

    fun protectedFiles(changelog: List<LayerChange>): Set<String> {
        val first = LinkedHashMap<String, String>()
        changelog.sortedBy { it.version }.forEach { c -> c.files.forEach { f -> first.putIfAbsent(f, c.by) } }
        // skip the shared manifest since every round appends java prefixes to it
        return first.filterValues { it != BY }.keys - PackManifest.FILE
    }

    fun problems(live: Path, stage: Path, protected: Set<String>): List<String> = protected.sorted().mapNotNull { rel ->
        val old = live.resolve(rel).takeIf { it.isRegularFile() }?.let { runCatching { it.readText() }.getOrNull() } ?: return@mapNotNull null
        val now = stage.resolve(rel).takeIf { it.isRegularFile() }?.let { runCatching { it.readText() }.getOrNull() }
            ?: return@mapNotNull "$rel was not written by deep research and may not be deleted (note() the conflict for the owner instead)"
        val kept = now.lines().map { it.trim() }.toSet()
        val lost = old.lines().map { it.trim() }.filter { it.isNotEmpty() && it !in kept }
        if (lost.isEmpty()) null
        else "$rel was not written by deep research: it may only gain lines, and ${lost.size} of its lines are gone or changed " +
            "(first: \"${lost.first().take(100)}\"). Put it back and add yours, write a new file beside it, or note() the conflict for the owner."
    }

    fun brief(protected: Set<String>): String = buildString {
        append("Knowledge layout (short, facts only, with ids; each page names its sources: code classes, experiments):\n")
        append("- knowledge/system-<Name>.md, one per system (<Name> is the system class's simple name): how it works, its rules and ")
        append("limits, what a bot does with it step by step. A system can only be marked covered when its page is in the draft.\n")
        append("- knowledge/cross-<othermod>.md, for cross entries: how this mod works together with that one (what connects to what, ")
        append("which side, what passes), from an experiment with both mods' blocks. A cross entry can only be marked covered with its page.\n")
        append("- $PROGRESSION: what to build first and how to get each key item, as step lists with item ids.\n")
        append("- $CODE_NOTES: which classes, fields and methods hold the state worth reading (energy, progress, contents, ")
        append("network links) and how a tool reaches them, for your tools and for later rounds.\n")
        append("- $PITFALLS: what failed in experiments and why (needs power, needs a channel, wrong side), one line each.\n")
        append("Extend, never rewrite: add to these pages, keep what is there. ")
        if (protected.isNotEmpty()) append("These files were not written by deep research and may only gain lines (packTest refuses a draft ")
            .append("that drops or changes one of their lines): ${protected.sorted().joinToString()}. If one is wrong, note() the conflict.\n")
        else append("\n")
    }
}
