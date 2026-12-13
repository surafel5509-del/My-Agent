package com.myaiphone.integrations

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One MCP tool as advertised by a Composio-hosted server. */
@Serializable
data class McpToolDto(
    val name: String = "",
    val title: String = "",
    val description: String = "",
    @SerialName("input_schema") val inputSchema: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class McpToolsResponse(
    val server: String = "",
    val tools: List<McpToolDto> = emptyList(),
    val count: Int = 0,
    @SerialName("duration_ms") val durationMs: Long? = null
)

@Serializable
data class McpCallResponse(
    val server: String = "",
    val tool: String = "",
    @SerialName("is_error") val isError: Boolean = false,
    val text: String = "",
    val structured: JsonObject? = null,
    @SerialName("duration_ms") val durationMs: Long? = null
)

/** Only these two integrations exist in this build. */
enum class Integration(val provider: String, val label: String) {
    GITHUB("github", "GitHub"),
    GMAIL("gmail", "Gmail");

    companion object {
        fun fromProvider(value: String?): Integration? =
            entries.firstOrNull { it.provider == value }
    }
}
