package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatRepeatsTest {
    @Test
    fun secondCompletionReportRepeats() {
        assertTrue(ChatRepeats.similar("All set, slept through the night.", "Done! I found a nearby bed and slept through the night."))
        assertTrue(ChatRepeats.similar("ok", "OK "))
    }

    @Test
    fun differentNewsIsNotRepeat() {
        assertFalse(ChatRepeats.similar("All set, slept through the night.", "Heading out to mine some iron now."))
        assertFalse(ChatRepeats.similar("7 times 6 is 42.", "On my way to the lake."))
    }
}
