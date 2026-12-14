package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.serialization.json.JsonElement
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment

sealed interface Question {
    val instructions: String

    data class YesNo(override val instructions: String, val ifYes: String? = null, val ifNo: String? = null) : Question

    data class Choice(override val instructions: String, val options: Map<String, String>) : Question

    data class Score(override val instructions: String, val levels: List<String>) : Question
}

sealed interface Answer {
    data class YesNo(val probability: Double) : Answer

    data class Choice(val choice: String, val probabilities: Map<String, Double>, val confidence: Double) : Answer

    // probability-weighted level index (0 = lowest)
    data class Score(val score: Double, val confidence: Double) : Answer
}

data class DecisionRequest(
    val state: JsonElement,
    val questions: Map<String, Question>,
    val image: ImageAttachment? = null,
    val purpose: String = ""
)

data class DecisionResult(
    val answers: Map<String, Answer>,
    val model: String?,
    val inputTokens: Int = 0,
    val costUsd: Double? = null
) {
    fun yesNo(id: String): Double? = (answers[id] as? Answer.YesNo)?.probability
    fun choice(id: String): Answer.Choice? = answers[id] as? Answer.Choice
    fun score(id: String): Answer.Score? = answers[id] as? Answer.Score
}
