package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TaskHandoffTest {
    @Test fun anExplicitTotalNeedsInventoryEvidence() {
        val target = collectionTotal("Obtain 4 obsidian total for the enchanting table")!!
        assertTrue("""obtain(item="obsidian", count=4)""" in target.shortfall(3).orEmpty())
        assertNull(target.shortfall(4))
        assertNull(target.shortfall(5))
    }

    @Test fun leaveRelativeAndCompoundObjectivesAlone() {
        assertNull(collectionTotal("Obtain 1 more obsidian"))
        assertNull(collectionTotal("Collect 4 obsidian total and craft an enchanting table"))
        assertNull(collectionTotal("Gather 4 obsidian total for the table and place it"))
    }
}
