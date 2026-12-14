package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.double
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.llm.MindcraftScreenshots
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str

internal object DecisionWire {

    enum class ImageMode { ASSETS, CONTENT_PARTS }

    fun encodeSystemOne(model: String, request: DecisionRequest, imageMode: ImageMode): JsonObject = buildJsonObject {
        put("model", model)
        val image = request.image
        when {
            image == null -> put("state", request.state)
            imageMode == ImageMode.ASSETS -> {
                put("state", buildJsonObject {
                    put("context", request.state)
                    put("view", "frame")
                })
                putJsonObject("assets") {
                    putJsonObject("frame") {
                        put("type", "image")
                        put("format", if (image.mimeType.endsWith("png")) "png" else "jpg")
                        put("data_base64", image.base64)
                    }
                }
            }
            else -> putJsonArray("state") {
                addJsonObject {
                    put("type", "text")
                    put("text", request.state.toString())
                }
                addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", image.dataUrl()) }
                }
            }
        }
        putJsonObject("questions") {
            for ((id, q) in request.questions) putJsonObject(id) {
                put("instructions", q.instructions)
                when (q) {
                    is Question.YesNo -> {
                        put("type", "noul")
                        if (q.ifYes != null || q.ifNo != null) putJsonObject("criteria") {
                            put("true", q.ifYes ?: "Yes")
                            put("false", q.ifNo ?: "No")
                        }
                    }
                    is Question.Choice -> {
                        put("type", "choice")
                        putJsonObject("criteria") { q.options.forEach { (option, meaning) -> put(option, meaning) } }
                    }
                    is Question.Score -> {
                        put("type", "score")
                        putJsonArray("criteria") { q.levels.forEach { add(it) } }
                    }
                }
            }
        }
    }

    fun decodeSystemOne(body: String, questions: Map<String, Question>): DecisionResult {
        val json = LenientJson.parseToJsonElement(body).jsonObject
        val answers = json.obj("answers") ?: error("no answers in response: ${body.take(300)}")
        return DecisionResult(
            answers = questions.mapNotNull { (id, q) ->
                val a = answers.obj(id) ?: return@mapNotNull null
                when (q) {
                    is Question.YesNo -> a.double("noul")?.let { Answer.YesNo(it) }
                    is Question.Choice -> a.str("choice")?.let {
                        Answer.Choice(it, probabilities(a["probabilities"], "value"), a.double("confidence") ?: 0.0)
                    }
                    is Question.Score -> a.double("score")?.let { Answer.Score(it, a.double("confidence") ?: 0.0) }
                }?.let { id to it }
            }.toMap(),
            model = json.str("model"),
            inputTokens = json.obj("usage")?.int("input_tokens") ?: 0,
            costUsd = json.obj("usage")?.double("cost")
        )
    }

    fun encodeOpenAi(model: String, request: DecisionRequest): JsonObject = buildJsonObject {
        put("model", model)
        val text = request.state.let { if (it is JsonPrimitive && it.isString) it.content else it.toString() }
        val image = request.image
        if (image == null) {
            put("input", text)
        } else {
            putJsonArray("input") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "input_text")
                            put("text", text)
                        }
                        addJsonObject {
                            put("type", "input_image")
                            put("image_url", image.dataUrl())
                        }
                    }
                }
            }
        }
        putJsonArray("questions") {
            for ((id, q) in request.questions) addJsonObject {
                put("name", id)
                when (q) {
                    is Question.YesNo -> {
                        put("type", "predicate")
                        put("instructions", q.instructions +
                            (q.ifYes?.let { "\nTrue when: $it" } ?: "") + (q.ifNo?.let { "\nFalse when: $it" } ?: ""))
                    }
                    is Question.Choice -> {
                        put("type", "choice")
                        put("instructions", q.instructions)
                        putJsonArray("choices") {
                            q.options.forEach { (option, meaning) ->
                                addJsonObject {
                                    put("value", option)
                                    put("description", meaning)
                                }
                            }
                        }
                    }
                    is Question.Score -> {
                        put("type", "score")
                        put("instructions", q.instructions)
                        putJsonArray("levels") {
                            q.levels.forEach {
                                addJsonObject { put("label", it) }
                            }
                        }
                    }
                }
            }
        }
    }

    fun decodeOpenAi(body: String, questions: Map<String, Question>): DecisionResult {
        var json = LenientJson.parseToJsonElement(body).jsonObject
        // some gateways wrap the payload as a json string in output
        if (json.arr("answers") == null) json.str("output")?.let { json = LenientJson.parseToJsonElement(it).jsonObject }
        val answers = json.arr("answers") ?: error("no answers in response: ${body.take(300)}")
        val byName = answers.mapNotNull { it as? JsonObject }.associateBy { it.str("name") }
        return DecisionResult(
            answers = questions.mapNotNull { (id, q) ->
                val a = byName[id]?.takeIf { it.str("type") != "refusal" } ?: return@mapNotNull null
                when (q) {
                    is Question.YesNo -> a.double("probability")?.let { Answer.YesNo(it) }
                    is Question.Choice -> a.str("choice")?.let {
                        Answer.Choice(it, probabilities(a["probabilities"], "value"), a.double("confidence") ?: 0.0)
                    }
                    is Question.Score -> a.double("score")?.let { Answer.Score(it, a.double("confidence") ?: 0.0) }
                }?.let { id to it }
            }.toMap(),
            model = json.str("model") ?: json.obj("metadata")?.str("model"),
            inputTokens = json.obj("usage")?.let { it.int("input_tokens") ?: it.int("prompt_tokens") } ?: 0,
            costUsd = json.obj("usage")?.double("cost")
        )
    }

    fun encodeMindcraft(
        model: String, request: DecisionRequest, frameSource: ((ByteArray) -> String?)?, head: JsonObjectBuilder.() -> Unit = {}
    ): JsonObject = buildJsonObject {
        head()
        val shots = MindcraftScreenshots(frameSource)
        val shot = request.image?.let { shots.add(it, -1) }
        putJsonObject("contains") {
            put("questions", request.questions.size)
            put("screenshots", shots.size)
        }
        put("model", model)
        putJsonObject("decision") {
            put("kind", request.purpose)
            put("state", request.state)
            shot?.let { put("screenshot", it) }
            putJsonObject("questions") {
                for ((id, q) in request.questions) putJsonObject(id) {
                    put("instructions", q.instructions)
                    when (q) {
                        is Question.YesNo -> {
                            put("type", "yesno")
                            q.ifYes?.let { put("ifYes", it) }
                            q.ifNo?.let { put("ifNo", it) }
                        }
                        is Question.Choice -> {
                            put("type", "choice")
                            putJsonObject("options") { q.options.forEach { (option, meaning) -> put(option, meaning) } }
                        }
                        is Question.Score -> {
                            put("type", "score")
                            putJsonArray("levels") { q.levels.forEach { add(it) } }
                        }
                    }
                }
            }
        }
        put("screenshots", shots.toJson())
    }

    fun decodeMindcraft(body: String, questions: Map<String, Question>): DecisionResult {
        val json = LenientJson.parseToJsonElement(body).jsonObject
        json["error"]?.let { e -> error("endpoint error: ${(e as? JsonObject)?.str("message") ?: e.toString()}") }
        val answers = json.obj("answers") ?: error("no answers in response: ${body.take(300)}")
        return DecisionResult(
            answers = questions.mapNotNull { (id, q) ->
                val a = answers.obj(id) ?: return@mapNotNull null
                when (q) {
                    is Question.YesNo -> a.double("probability")?.let { Answer.YesNo(it.coerceIn(0.0, 1.0)) }
                    is Question.Choice -> a.str("choice")?.takeIf { it in q.options }?.let {
                        Answer.Choice(it, probabilities(a["probabilities"], "choice"), a.double("confidence") ?: 0.0)
                    }
                    is Question.Score -> a.double("score")?.let { Answer.Score(it, a.double("confidence") ?: 0.0) }
                }?.let { id to it }
            }.toMap(),
            model = json.str("model"),
            inputTokens = json.obj("usage")?.int("promptTokens") ?: 0,
            costUsd = json.obj("usage")?.double("costUsd")
        )
    }

    private fun probabilities(element: JsonElement?, key: String): Map<String, Double> = when (element) {
        is JsonObject -> element.keys.mapNotNull { k -> element.double(k)?.let { k to it } }.toMap()
        is JsonArray -> element.mapNotNull { it as? JsonObject }
            .mapNotNull { o -> (o.str(key) ?: o.str("label"))?.let { k -> o.double("probability")?.let { k to it } } }.toMap()
        else -> emptyMap()
    }

    private fun ImageAttachment.dataUrl() = "data:$mimeType;base64,$base64"
}
