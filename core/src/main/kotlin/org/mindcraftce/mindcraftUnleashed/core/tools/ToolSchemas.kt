package org.mindcraftce.mindcraftUnleashed.core.tools

import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema

object ToolSchemas {
    // sort by name so the prompt prefix stays stable for caching
    fun schemasFor(list: Collection<ToolSpec>): List<ToolSchema> = list.sortedBy { it.name }.map { tool ->
        ToolSchema(function = ToolFunction(
            name = tool.name,
            description = tool.description,
            parameters = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    tool.parameters.forEach { p ->
                        putJsonObject(p.name) {
                            put("type", p.type)
                            put("description", p.description)
                            p.enum?.let { put("enum", JsonArray(it.map { v -> JsonPrimitive(v) })) }
                        }
                    }
                }
                put("required", JsonArray(
                    tool.parameters.filter { it.required }.map { JsonPrimitive(it.name) }
                ))
            }
        ))
    }

    fun signatureLines(list: Collection<ToolSpec>): String = list.joinToString("\n") { tool ->
        val params = tool.parameters.joinToString(", ") { p ->
            if (p.required) "${p.name}: ${p.type}" else "[${p.name}: ${p.type}]"
        }
        "!${tool.name}($params) - ${tool.description}"
    }
}
