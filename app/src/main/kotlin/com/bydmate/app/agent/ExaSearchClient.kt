package com.bydmate.app.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Exa's free search without a key has run out for this address: a key of one's own lifts it. */
class ExaFreeLimitException : IOException("Exa: free limit reached")

/**
 * Exa client for the web_search tool: api.exa.ai with the user's own key ([search]), or Exa's
 * public MCP server, which answers without a key within a rate limit ([searchWithoutKey]).
 */
@Singleton
class ExaSearchClient @Inject constructor(private val http: OkHttpClient) {

    /** Up to [MAX_RESULTS] results, text truncated to keep the tool JSON compact for the LLM. */
    suspend fun search(apiKey: String, query: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("query", query)
                put("numResults", MAX_RESULTS)
                put("contents", JSONObject().put("text", true))
            }
            val request = Request.Builder()
                .url(SEARCH_URL)
                .addHeader("x-api-key", apiKey)
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body?.string().takeUnless { it.isNullOrBlank() }
                    ?: throw IOException("empty body")
                val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
                resultsJson(results, urlKey = "url", textKey = "text")
            }
        }
    }

    /**
     * The anonymous search of Exa's hosted MCP server: one JSON-RPC tools/call, no session. The
     * limit is counted per network address, so it can already be used up by somebody else behind
     * the same mobile operator address: [ExaFreeLimitException].
     */
    suspend fun searchWithoutKey(query: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val arguments = JSONObject()
                .put("query", query)
                .put("objective", query)
                .put("numResults", MAX_RESULTS)
            val payload = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "tools/call")
                .put("params", JSONObject().put("name", "web_search_exa").put("arguments", arguments))
            val request = Request.Builder()
                .url(MCP_URL)
                .addHeader("Accept", "application/json, text/event-stream")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { resp ->
                if (resp.code == HTTP_TOO_MANY) throw ExaFreeLimitException()
                if (!resp.isSuccessful) throw IOException("Exa MCP HTTP ${resp.code}")
                mcpText(resp.body?.string().orEmpty())
            }
        }
    }

    /** The text of a tools/call answer, plain JSON or one server-sent event, as the tool's JSON. */
    private fun mcpText(body: String): String {
        val json = body.lineSequence().firstOrNull { it.startsWith("data:") }?.removePrefix("data:") ?: body
        val result = JSONObject(json).optJSONObject("result") ?: JSONObject() // a JSON-RPC error: no text below
        if (result.optJSONObject("_meta")?.optBoolean("ai.exa/rateLimited") == true) throw ExaFreeLimitException()
        val content = result.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length())
            .mapNotNull { content.optJSONObject(it)?.optString("text") }
            .joinToString("\n").trim()
        if (result.optBoolean("isError") || text.isEmpty()) throw IOException("Exa MCP: no text in the answer")
        return JSONObject().put("results", text.take(MAX_RESULTS * TEXT_LIMIT)).toString()
    }

    companion object {
        private const val SEARCH_URL = "https://api.exa.ai/search"
        private const val MCP_URL = "https://mcp.exa.ai/mcp"
        private const val HTTP_TOO_MANY = 429
        internal const val MAX_RESULTS = 5
        private const val TEXT_LIMIT = 1500

        /** The web_search tool's JSON: up to [MAX_RESULTS] {title, url, text} entries, text cut to
         *  [TEXT_LIMIT]; [urlKey] and [textKey] name the engine's own fields. Shared with ZaiSearchClient. */
        internal fun resultsJson(results: JSONArray, urlKey: String, textKey: String): String {
            val out = JSONArray()
            for (i in 0 until minOf(results.length(), MAX_RESULTS)) {
                val r = results.getJSONObject(i)
                out.put(JSONObject().apply {
                    put("title", r.optString("title"))
                    put("url", r.optString(urlKey))
                    put("text", r.optString(textKey).take(TEXT_LIMIT))
                })
            }
            return JSONObject().put("results", out).toString()
        }
    }
}
