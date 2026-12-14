package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.Question

@Serializable
data class TraceDecision(
    val callId: String,
    val purpose: String,
    val ts: Long,
    val latencyMs: Long,
    val provider: String,
    val model: String,
    val state: JsonElement,
    val questions: JsonObject,
    val answers: JsonObject,
    val image: String? = null,
    val costUsd: Double? = null,
    val eventsAfter: Long,
)

object DecisionJson {
    fun questions(questions: Map<String, Question>): JsonObject = JsonObject(questions.mapValues { (_, q) ->
        when (q) {
            is Question.YesNo -> buildJsonObject {
                put("type", "yes_no")
                put("instructions", q.instructions)
                q.ifYes?.let { put("ifYes", it) }
                q.ifNo?.let { put("ifNo", it) }
            }
            is Question.Choice -> buildJsonObject {
                put("type", "choice")
                put("instructions", q.instructions)
                putJsonObject("options") { q.options.forEach { (k, v) -> put(k, v) } }
            }
            is Question.Score -> buildJsonObject {
                put("type", "score")
                put("instructions", q.instructions)
                putJsonArray("levels") { q.levels.forEach { add(JsonPrimitive(it)) } }
            }
        }
    })

    fun answers(answers: Map<String, Answer>): JsonObject = JsonObject(answers.mapValues { (_, a) ->
        when (a) {
            is Answer.YesNo -> buildJsonObject { put("probability", a.probability) }
            is Answer.Choice -> buildJsonObject {
                put("choice", a.choice)
                putJsonObject("probabilities") { a.probabilities.forEach { (k, v) -> put(k, v) } }
                put("confidence", a.confidence)
            }
            is Answer.Score -> buildJsonObject {
                put("score", a.score)
                put("confidence", a.confidence)
            }
        }
    })

    fun answerSchema(questions: JsonObject): JsonObject = buildJsonObject {
        put("name", "answer")
        put("description", "Answer every question about the state.")
        putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
                for ((id, q) in questions) {
                    val obj = q as? JsonObject ?: continue
                    val type = (obj["type"] as? JsonPrimitive)?.content
                    put(id, when (type) {
                        "choice" -> buildJsonObject {
                            put("type", "object")
                            putJsonObject("properties") {
                                putJsonObject("choice") {
                                    put("type", "string")
                                    put("enum", JsonArray((obj["options"] as? JsonObject)?.keys?.map(::JsonPrimitive).orEmpty()))
                                }
                                putJsonObject("probabilities") { put("type", "object") }
                                put("confidence", unit())
                            }
                        }
                        "score" -> buildJsonObject {
                            put("type", "object")
                            putJsonObject("properties") {
                                putJsonObject("score") {
                                    put("type", "number")
                                    put("minimum", 0)
                                    put("maximum", ((obj["levels"] as? JsonArray)?.size ?: 1) - 1)
                                }
                                put("confidence", unit())
                            }
                        }
                        else -> buildJsonObject {
                            put("type", "object")
                            putJsonObject("properties") { put("probability", unit()) }
                        }
                    })
                }
            }
            put("required", JsonArray(questions.keys.map(::JsonPrimitive)))
        }
    }

    private fun unit() = buildJsonObject {
        put("type", "number")
        put("minimum", 0)
        put("maximum", 1)
    }
}
