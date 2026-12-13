package com.myaiphone.integrations

import com.myaiphone.core.AppException
import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.appError
import com.myaiphone.data.remote.Http
import com.myaiphone.data.remote.SupabaseAuth
import com.myaiphone.data.remote.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Android-side client for the `agent-mcp` Edge Function, which speaks MCP to the
 * Composio-hosted GitHub/Gmail servers. The Composio key never exists on the device:
 * only the user's own MCP URL travels with a request, and the server allowlists hosts.
 */
class McpClient(
    private val config: SupabaseConfig,
    private val auth: SupabaseAuth
) {

    suspend fun listTools(integration: Integration, mcpUrl: String): List<McpToolDto> {
        val body = buildJsonObject {
            put("action", "tools")
            put("server", integration.provider)
            put("mcp_url", mcpUrl)
        }
        val response = post(body)
        return runCatching {
            Http.json.decodeFromString<McpToolsResponse>(response)
        }.getOrElse {
            throw AppException(appError(ErrorKind.PROVIDER, "Unexpected tool list response from the MCP gateway"))
        }.tools
    }

    suspend fun call(
        integration: Integration,
        mcpUrl: String,
        tool: String,
        arguments: JsonObject
    ): McpCallResponse {
        val body = buildJsonObject {
            put("action", "call")
            put("server", integration.provider)
            put("mcp_url", mcpUrl)
            put("tool", tool)
            put("arguments", arguments)
        }
        val response = post(body)
        return runCatching {
            Http.json.decodeFromString<McpCallResponse>(response)
        }.getOrElse {
            throw AppException(appError(ErrorKind.PROVIDER, "Unexpected tool response from the MCP gateway"))
        }
    }

    suspend fun ping(integration: Integration, mcpUrl: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            post(
                buildJsonObject {
                    put("action", "ping")
                    put("server", integration.provider)
                    put("mcp_url", mcpUrl)
                }
            )
            true
        }.getOrElse {
            Log.w("MCP ping failed for ${integration.provider}", it)
            false
        }
    }

    private suspend fun post(body: JsonObject): String = withContext(Dispatchers.IO) {
        val token = auth.validAccessToken()
            ?: throw AppException(appError(ErrorKind.AUTH, "Sign in again to use integrations"))
        val request = Request.Builder()
            .url("${config.functionsBase}/agent-mcp")
            .post(body.toString().toRequestBody(Http.JSON_MEDIA))
            .addHeader("apikey", config.anonKey)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Accept", "application/json")
            .build()
        try {
            Http.client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw AppException(errorFrom(resp.code, text))
                text
            }
        } catch (e: AppException) {
            throw e
        } catch (t: Throwable) {
            throw AppException(Http.networkError(t))
        }
    }

    private fun errorFrom(code: Int, body: String): AppError {
        val parsed = runCatching {
            val obj = Http.json.parseToJsonElement(body).jsonObject
            obj["error"]?.jsonObject
        }.getOrNull()
        if (parsed != null) {
            val kind = when (parsed["kind"]?.jsonPrimitive?.content) {
                "auth" -> ErrorKind.AUTH
                "config" -> ErrorKind.CONFIG
                "network" -> ErrorKind.NETWORK
                "rate_limit" -> ErrorKind.RATE_LIMIT
                "validation" -> ErrorKind.PROVIDER
                else -> ErrorKind.PROVIDER
            }
            return appError(
                kind,
                parsed["message"]?.jsonPrimitive?.content ?: "Integration call failed",
                parsed["detail"]?.jsonPrimitive?.content,
                code
            )
        }
        return Http.errorFromHttp(code, body)
    }
}
