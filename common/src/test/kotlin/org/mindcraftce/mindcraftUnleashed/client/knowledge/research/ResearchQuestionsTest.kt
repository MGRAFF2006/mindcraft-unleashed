package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import java.nio.file.Path

class ResearchQuestionsTest {
    @TempDir
    lateinit var dir: Path

    @BeforeEach
    fun setUp() {
        Library.overrideRoot = dir
    }

    @AfterEach
    fun tearDown() {
        Library.overrideRoot = null
    }

    @Test
    fun deduplicatesQuestionsAnswersOldest() {
        val a = ResearchQuestions.ask("Andy", "What does the grinder need?", "somemod:grinder", "somemod", now = 1000)!!
        assertEquals(a.id, ResearchQuestions.ask("Andy", "what does the grinder need?", "somemod:grinder", "somemod", now = 2000)!!.id)
        val b = ResearchQuestions.ask("Bea", "How do cables connect?", null, "somemod", now = 3000)!!
        assertEquals(a.id, ResearchQuestions.nextOpen()!!.id)

        ResearchQuestions.update(a.id) { it.copy(status = ResearchQuestion.RESEARCHING) }
        assertEquals(b.id, ResearchQuestions.nextOpen()!!.id)
        ResearchQuestions.answer(a.id, "It needs power from the side.")
        assertEquals(listOf("It needs power from the side."), ResearchQuestions.collect("Andy").map { it.answer })
        assertTrue(ResearchQuestions.collect("Andy").isEmpty())
        assertTrue(ResearchQuestions.collect("Bea").isEmpty())
    }

    @Test
    fun capsOpenQuestionsAtFivePerBot() {
        repeat(5) { assertTrue(ResearchQuestions.ask("Andy", "question $it", null, null) != null) }
        assertNull(ResearchQuestions.ask("Andy", "one more", null, null))
        assertTrue(ResearchQuestions.ask("Bea", "mine", null, null) != null)
    }

    @Test
    fun reopensInterruptedResearchingQuestions() {
        val q = ResearchQuestions.ask("Andy", "x", null, null)!!
        ResearchQuestions.update(q.id) { it.copy(status = ResearchQuestion.RESEARCHING) }
        assertNull(ResearchQuestions.nextOpen())
        ResearchQuestions.reopenInterrupted()
        assertEquals(q.id, ResearchQuestions.nextOpen()!!.id)
    }

    @Test
    fun deliversModBroadcastOncePerMatchingBot() {
        ResearchQuestions.broadcast("somemod", "somemod done", now = 5)
        assertEquals(listOf("somemod done"), ResearchQuestions.notesFor("Andy", setOf("somemod")).map { it.text })
        assertTrue(ResearchQuestions.notesFor("Andy", setOf("somemod")).isEmpty())
        assertTrue(ResearchQuestions.notesFor("Bea", setOf("othermod")).isEmpty())
        assertEquals(1, ResearchQuestions.notesFor("Bea", setOf("somemod", "othermod")).size)
    }
}
