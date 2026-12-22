package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AcquisitionHintTest {
    @Test fun oneMissingObsidianMeansFourTotal() {
        val hint = acquisitionHint("enchanting_table", mapOf(Identifier.parse("obsidian") to 1)) { 3 }
        assertTrue(hint.take(100).contains("""obtain(item="obsidian", count=4)"""))
        assertTrue(hint.contains("have 3, need 1 more"))
    }

    @Test fun keepOtherDeficitsAndTheModNamespace() {
        val missing = linkedMapOf(Identifier.parse("mod:crystal") to 2, Identifier.parse("stick") to 3)
        val hint = acquisitionHint("wand", missing) { 0 }
        assertTrue(hint.contains("""obtain(item="mod:crystal", count=2)"""))
        assertTrue(hint.contains("3x stick"))
    }
}
