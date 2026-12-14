package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// fake stdio json-rpc acp agent spawned by AcpClientTest and AcpMcpToolsTest
object FakeAcpAgent {
    private val out = System.out.bufferedWriter()

    private fun send(obj: JsonObject) {
        out.write(obj.toString())
        out.write("\n")
        out.flush()
    }

    private fun result(id: JsonElement, result: JsonObject) = send(buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    })

    private fun update(sessionId: String, update: JsonObject) = send(buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", "session/update")
        put("params", buildJsonObject {
            put("sessionId", sessionId)
            put("update", update)
        })
    })

    private fun textChunk(kind: String, text: String) = buildJsonObject {
        put("sessionUpdate", kind)
        put("content", buildJsonObject {
            put("type", "text")
            put("text", text)
        })
    }

    private fun runMcpConversation(mcpServers: JsonElement?): String {
        val server = mcpServers?.jsonArray?.firstOrNull()?.jsonObject
            ?: return "mcp:no-server-advertised"
        val url = server["url"]?.jsonPrimitive?.content ?: return "mcp:no-url"
        val type = server["type"]?.jsonPrimitive?.content
        val headers = server["headers"]?.jsonArray.orEmpty().mapNotNull {
            val h = it.jsonObject
            val name = h["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val value = h["value"]?.jsonPrimitive?.content ?: return@mapNotNull null
            name to value
        }
        val http = HttpClient.newHttpClient()
        fun mcpRequest(id: Int, method: String, params: JsonObject): JsonObject {
            val builder = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
            headers.forEach { (name, value) -> builder.header(name, value) }
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            val response = http.send(
                builder.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            check(response.statusCode() == 200) { "HTTP ${response.statusCode()}: ${response.body()}" }
            return Json.parseToJsonElement(response.body()).jsonObject
        }

        val init = mcpRequest(1, "initialize", buildJsonObject {
            put("protocolVersion", "2025-06-18")
            put("capabilities", buildJsonObject {})
            put("clientInfo", buildJsonObject {
                put("name", "fake-acp-agent")
                put("version", "1.0")
            })
        })
        val version = init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content
        val tools = mcpRequest(2, "tools/list", buildJsonObject {})["result"]!!
            .jsonObject["tools"]!!.jsonArray
        val firstTool = tools[0].jsonObject["name"]!!.jsonPrimitive.content
        val call = mcpRequest(3, "tools/call", buildJsonObject {
            put("name", firstTool)
            put("arguments", buildJsonObject { put("msg", "hi") })
        })
        val text = call["result"]!!.jsonObject["content"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
        return "mcp:type=$type;version=$version;tools=${tools.size};first=$firstTool;result=$text"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val mode = args.firstOrNull() ?: "happy"
        var pendingPromptId: JsonElement? = null
        var pendingPromptSession = ""
        var advertisedMcpServers: JsonElement? = null
        var model = "default"
        var effort = "medium"
        var legacyModel = "gpt-a[medium]"
        var authed = false
        var sessions = 0
        var clientFs = false
        var sessionCwd = "."
        val jailAnswers = sortedMapOf<Int, String>()
        fun select(id: String, category: String, current: String, vararg values: String) = buildJsonObject {
            put("id", id)
            put("name", id)
            put("category", category)
            put("type", "select")
            put("currentValue", current)
            put("options", buildJsonArray {
                values.forEach { v ->
                    add(buildJsonObject {
                        put("value", v)
                        put("name", v.uppercase())
                    })
                }
            })
        }

        System.`in`.bufferedReader().forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val msg = Json.parseToJsonElement(line).jsonObject
            val id = msg["id"]
            val method = msg["method"]?.jsonPrimitive?.content
            val params = msg["params"]?.jsonObject

            if (method == null && id != null && mode == "jail") {
                val key = id.jsonPrimitive.content.toInt()
                val error = msg["error"]?.jsonObject
                val outcome = msg["result"]?.let { (it as? JsonObject)?.get("outcome") as? JsonObject }
                jailAnswers[key] = when {
                    error != null -> "err"
                    outcome != null -> outcome["optionId"]?.jsonPrimitive?.content ?: "none"
                    else -> "ok"
                }
                if (jailAnswers.size == 4) {
                    val names = listOf("w_in", "w_out", "r_out", "exec")
                    val text = "fs=$clientFs;" + names.mapIndexed { i, n -> "$n=${jailAnswers[901 + i]}" }.joinToString(";")
                    update(pendingPromptSession, textChunk("agent_message_chunk", text))
                    result(pendingPromptId!!, buildJsonObject { put("stopReason", "end_turn") })
                }
                return@forEachLine
            }

            // client's response to our permission request
            if (method == null && id != null) {
                val outcome = msg["result"]?.jsonObject?.get("outcome")?.jsonObject
                val chosen = outcome?.get("optionId")?.jsonPrimitive?.content
                    ?: outcome?.get("outcome")?.jsonPrimitive?.content ?: "none"
                update(pendingPromptSession, textChunk("agent_message_chunk", "perm=$chosen"))
                result(pendingPromptId!!, buildJsonObject { put("stopReason", "end_turn") })
                return@forEachLine
            }

            when (method) {
                "initialize" -> result(id!!, buildJsonObject {
                    clientFs = params?.get("clientCapabilities")?.jsonObject?.get("fs")?.jsonObject?.get("writeTextFile")?.jsonPrimitive?.content == "true"
                    put("protocolVersion", 1)
                    put("agentCapabilities", buildJsonObject { put("loadSession", false) })
                    put("agentInfo", buildJsonObject {
                        put("name", "fake-acp-agent")
                        put("version", "1.0")
                    })
                    put("authMethods", buildJsonArray {
                        if (mode == "auth") {
                            add(buildJsonObject {
                                put("id", "oauth-personal")
                                put("name", "Log in")
                            })
                            add(buildJsonObject {
                                put("id", "api-key")
                                put("name", "API key")
                            })
                        }
                    })
                })

                "authenticate" -> {
                    authed = params?.get("methodId")?.jsonPrimitive?.content == "api-key"
                    result(id!!, buildJsonObject {})
                }

                "session/set_config_option" -> {
                    val value = params!!["value"]!!.jsonPrimitive.content
                    when (params["configId"]!!.jsonPrimitive.content) {
                        "model" -> model = value
                        "effort", "reasoning_effort" -> effort = value
                    }
                    result(id!!, buildJsonObject {
                        if (mode == "codex") put("configOptions", buildJsonArray {
                            add(select("model", "model", model, "gpt-a", "gpt-b"))
                            if (model == "gpt-b") add(select("reasoning_effort", "thought_level", effort, "low", "medium", "high"))
                        })
                    })
                }

                "session/set_model" -> {
                    legacyModel = params!!["modelId"]!!.jsonPrimitive.content
                    result(id!!, buildJsonObject {})
                }

                "session/new" -> {
                    sessions++
                    sessionCwd = params?.get("cwd")?.jsonPrimitive?.content ?: "."
                    advertisedMcpServers = params?.get("mcpServers")
                    if (mode == "auth" && !authed) send(buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id!!)
                        put("error", buildJsonObject {
                            put("code", -32000)
                            put("message", "Authentication required")
                        })
                    }) else result(id!!, buildJsonObject {
                        put("sessionId", "sess_fake_$sessions")
                        when (mode) {
                            "options" -> put("configOptions", buildJsonArray {
                                add(select("model", "model", model, "default", "sonnet", "opus"))
                                add(select("effort", "thought_level", effort, "low", "medium", "high"))
                            })
                            "codex" -> {
                                model = "gpt-a"
                                put("configOptions", buildJsonArray { add(select("model", "model", model, "gpt-a", "gpt-b")) })
                            }
                            "legacy" -> {
                                put("configOptions", buildJsonArray { add(select("model", "model", "gpt-a", "gpt-a", "gpt-b")) })
                                put("models", buildJsonObject {
                                    put("currentModelId", legacyModel)
                                    put("availableModels", buildJsonArray {
                                        for (m in listOf("gpt-a", "gpt-b")) {
                                            for (e in listOf("low", "medium", "high")) {
                                                add(buildJsonObject {
                                                    put("modelId", "$m[$e]")
                                                    put("name", "$m $e")
                                                })
                                            }
                                        }
                                    })
                                })
                            }
                        }
                    })
                }

                "session/prompt" -> {
                    val sid = params!!["sessionId"]!!.jsonPrimitive.content
                    val text = params["prompt"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
                    when (mode) {
                        "happy" -> {
                            update(sid, textChunk("agent_thought_chunk", "pondering the transcript"))
                            update(sid, buildJsonObject {
                                put("sessionUpdate", "tool_call")
                                put("toolCallId", "call_001")
                                put("title", "Read imaginary file")
                                put("kind", "read")
                                put("status", "pending")
                            })
                            update(sid, textChunk("agent_message_chunk", "ok;"))
                            update(sid, textChunk("agent_message_chunk",
                                "sys=${"MARKER_SYS" in text};user=${"MARKER_USER" in text}"))
                            result(id!!, buildJsonObject {
                                put("stopReason", "end_turn")
                                put("usage", buildJsonObject {
                                    put("inputTokens", 120)
                                    put("outputTokens", 30)
                                    put("totalTokens", 150)
                                })
                            })
                        }
                        "jail" -> {
                            pendingPromptId = id
                            pendingPromptSession = sid
                            jailAnswers.clear()
                            fun ask(rid: Int, method: String, p: JsonObject) = send(buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", rid)
                                put("method", method)
                                put("params", p)
                            })
                            ask(901, "fs/write_text_file", buildJsonObject {
                                put("sessionId", sid)
                                put("path", "$sessionCwd/tools/ok.js")
                                put("content", "// ok")
                            })
                            ask(902, "fs/write_text_file", buildJsonObject {
                                put("sessionId", sid)
                                put("path", "$sessionCwd/../escape.txt")
                                put("content", "x")
                            })
                            ask(903, "fs/read_text_file", buildJsonObject {
                                put("sessionId", sid)
                                put("path", "$sessionCwd/../secret.txt")
                            })
                            ask(904, "session/request_permission", buildJsonObject {
                                put("sessionId", sid)
                                put("toolCall", buildJsonObject {
                                    put("toolCallId", "c1")
                                    put("title", "Run ls")
                                    put("kind", "execute")
                                })
                                put("options", buildJsonArray {
                                    add(buildJsonObject {
                                        put("optionId", "allow-once")
                                        put("name", "Allow")
                                        put("kind", "allow_once")
                                    })
                                    add(buildJsonObject {
                                        put("optionId", "reject-once")
                                        put("name", "Reject")
                                        put("kind", "reject_once")
                                    })
                                })
                            })
                        }
                        "permission" -> {
                            pendingPromptId = id
                            pendingPromptSession = sid
                            send(buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", 999)
                                put("method", "session/request_permission")
                                put("params", buildJsonObject {
                                    put("sessionId", sid)
                                    put("toolCall", buildJsonObject {
                                        put("toolCallId", "call_001")
                                        put("title", "Write a file")
                                    })
                                    put("options", buildJsonArray {
                                        add(buildJsonObject {
                                            put("optionId", "allow-once")
                                            put("name", "Allow once")
                                            put("kind", "allow_once")
                                        })
                                        add(buildJsonObject {
                                            put("optionId", "reject-once")
                                            put("name", "Reject")
                                            put("kind", "reject_once")
                                        })
                                    })
                                })
                            })
                        }
                        "options", "auth", "codex" -> {
                            update(sid, textChunk("agent_message_chunk", "model=$model;effort=$effort"))
                            result(id!!, buildJsonObject { put("stopReason", "end_turn") })
                        }
                        "legacy" -> {
                            update(sid, textChunk("agent_message_chunk", "model=$model;legacy=$legacyModel"))
                            result(id!!, buildJsonObject { put("stopReason", "end_turn") })
                        }
                        "count" -> {
                            val seen = Regex("MARKER_\\w+").findAll(text).map { it.value }.toList().joinToString(",")
                            update(sid, textChunk("agent_message_chunk", "sessions=$sessions;pid=${ProcessHandle.current().pid()};seen=$seen"))
                            result(id!!, buildJsonObject { put("stopReason", "end_turn") })
                        }
                        "slow" -> {
                            for (i in 1..7) {
                                Thread.sleep(1000)
                                update(sid, textChunk("agent_thought_chunk", "still working $i"))
                            }
                            update(sid, textChunk("agent_message_chunk", "done"))
                            result(id!!, buildJsonObject { put("stopReason", "end_turn") })
                        }
                        "hang" -> {
                            pendingPromptId = id
                            pendingPromptSession = sid
                            // stay quiet so the client times out and sends session/cancel
                        }
                        "mcp" -> {
                            val report = try {
                                runMcpConversation(advertisedMcpServers)
                            } catch (e: Exception) {
                                "mcp:error=${e.message}"
                            }
                            update(sid, textChunk("agent_message_chunk", report))
                            result(id!!, buildJsonObject { put("stopReason", "end_turn") })
                        }
                    }
                }

                "session/cancel" -> pendingPromptId?.let {
                    result(it, buildJsonObject { put("stopReason", "cancelled") })
                    pendingPromptId = null
                }
            }
        }
    }
}
