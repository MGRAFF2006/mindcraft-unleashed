package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson

@Serializable
data class ResearchQuestion(
    val id: String,
    val from: String,
    val question: String,
    val item: String? = null,
    val mod: String? = null,
    val asked: Long = 0,
    val status: String = OPEN,
    val answer: String? = null,
    val answeredAt: Long? = null,
    val delivered: Boolean = false,
) {
    companion object {
        const val OPEN = "open"
        const val RESEARCHING = "researching"
        const val ANSWERED = "answered"
        const val FAILED = "failed"
    }
}

@Serializable
data class ResearchNote(val id: String, val mod: String, val text: String, val time: Long, val deliveredTo: List<String> = emptyList())

@Serializable
data class ResearchMail(val questions: List<ResearchQuestion> = emptyList(), val notes: List<ResearchNote> = emptyList())

object ResearchQuestions {
    private val store = LockedJson("questions.json", ResearchMail.serializer()) { ResearchMail() }
    private const val KEEP = 200
    private const val MAX_OPEN_PER_BOT = 5

    fun all(): ResearchMail = store.read()

    // returns existing open duplicate or null if the bot hit MAX_OPEN_PER_BOT
    fun ask(from: String, question: String, item: String?, mod: String?, now: Long = System.currentTimeMillis()): ResearchQuestion? {
        return store.modify { m ->
            val duplicate = m.questions.firstOrNull {
                it.from == from &&
                    it.status in setOf(ResearchQuestion.OPEN, ResearchQuestion.RESEARCHING) &&
                    it.question.equals(question, ignoreCase = true) &&
                    it.item == item
            }
            if (duplicate != null) return@modify m to duplicate
            if (m.questions.count { it.from == from && it.status == ResearchQuestion.OPEN } >= MAX_OPEN_PER_BOT) {
                return@modify m to null
            }
            val q = ResearchQuestion(
                "q" + now.toString(36).takeLast(6) + (m.questions.size % 100),
                from,
                question.take(500),
                item,
                mod,
                now,
            )
            m.copy(questions = (m.questions + q).takeLast(KEEP)) to q
        }
    }

    fun reopenInterrupted() {
        store.modify { m ->
            val reopened = m.questions.map {
                if (it.status == ResearchQuestion.RESEARCHING) it.copy(status = ResearchQuestion.OPEN) else it
            }
            m.copy(questions = reopened) to Unit
        }
    }

    fun nextOpen(): ResearchQuestion? = store.read().questions
        .filter { it.status == ResearchQuestion.OPEN }
        .minByOrNull { it.asked }

    fun update(id: String, change: (ResearchQuestion) -> ResearchQuestion) {
        store.modify { m ->
            m.copy(questions = m.questions.map { if (it.id == id) change(it) else it }) to Unit
        }
    }

    fun answer(id: String, text: String, failed: Boolean = false, now: Long = System.currentTimeMillis()) {
        update(id) {
            it.copy(
                status = if (failed) ResearchQuestion.FAILED else ResearchQuestion.ANSWERED,
                answer = text.take(4000),
                answeredAt = now,
            )
        }
    }

    fun collect(bot: String): List<ResearchQuestion> {
        return store.modify { m ->
            val mine = m.questions.filter { it.from == bot && it.answer != null && !it.delivered }
            if (mine.isEmpty()) return@modify m to emptyList()
            val ids = mine.map { it.id }.toSet()
            val updated = m.questions.map { if (it.id in ids) it.copy(delivered = true) else it }
            m.copy(questions = updated) to mine
        }
    }

    fun broadcast(mod: String, text: String, now: Long = System.currentTimeMillis()) {
        store.modify { m ->
            m.copy(notes = (m.notes + ResearchNote("n$now", mod, text, now)).takeLast(50)) to Unit
        }
    }

    fun notesFor(bot: String, mods: Set<String>): List<ResearchNote> {
        return store.modify { m ->
            val fresh = m.notes.filter { it.mod in mods && bot !in it.deliveredTo }
            if (fresh.isEmpty()) return@modify m to emptyList()
            val ids = fresh.map { it.id }.toSet()
            val updated = m.notes.map { if (it.id in ids) it.copy(deliveredTo = it.deliveredTo + bot) else it }
            m.copy(notes = updated) to fresh
        }
    }
}
