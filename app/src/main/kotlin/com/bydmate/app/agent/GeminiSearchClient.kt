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

/**
 * Google Search through the Gemini API ("grounding"), with the Google AI Studio key the driver
 * already entered for the online voice. A free key gets it on the 2.5 models only, and Google keeps
 * those for accounts that used them before; the newer models search only on a key with billing.
 */
@Singleton
class GeminiSearchClient @Inject constructor(private val http: OkHttpClient) {

    private class ModelMissingException : IOException("Gemini HTTP 404")

    /** Facts found by Google Search as the tool's JSON; a failure when the model did not search. */
    suspend fun search(apiKey: String, query: String): Result<String> = withContext(Dispatchers.IO) {
        val first = runCatching { ask(FREE_SEARCH_MODEL, apiKey, query) }
        // Only a model this account cannot use: a spent quota must not move on to a billed model.
        if (first.exceptionOrNull() is ModelMissingException) {
            runCatching { ask(CURRENT_MODEL, apiKey, query) }
        } else {
            first
        }
    }

    private fun ask(model: String, apiKey: String, query: String): String {
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", textParts(INSTRUCTION)))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", textParts(query))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val request = Request.Builder()
            .url("$BASE_URL/$model:generateContent")
            .addHeader("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(request).execute().use { resp ->
            if (resp.code == HTTP_NOT_FOUND) throw ModelMissingException()
            if (!resp.isSuccessful) throw IOException("Gemini HTTP ${resp.code}")
            found(JSONObject(resp.body?.string().orEmpty()))
        }
    }

    private fun found(body: JSONObject): String {
        val candidate = body.optJSONArray("candidates")?.optJSONObject(0)
        val text = candidate?.optJSONObject("content")?.optJSONArray("parts").objects()
            .joinToString("") { it.optString("text") }.trim()
        // The links are long Google redirects, the titles name the sites.
        val sources = candidate?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks").objects()
            .mapNotNull { it.optJSONObject("web")?.optString("title")?.takeIf(String::isNotBlank) }.distinct()
        // Without sources the answer comes from the model's memory, which is what a search is to replace.
        if (text.isEmpty() || sources.isEmpty()) throw IOException("Gemini: answered without a search")
        return JSONObject().put("results", text.take(TEXT_LIMIT)).put("sources", JSONArray(sources)).toString()
    }

    private fun textParts(text: String) = JSONArray().put(JSONObject().put("text", text))

    private fun JSONArray?.objects(): List<JSONObject> =
        this?.let { arr -> (0 until arr.length()).mapNotNull(arr::optJSONObject) }.orEmpty()

    companion object {
        private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        internal const val FREE_SEARCH_MODEL = "gemini-2.5-flash-lite"
        internal const val CURRENT_MODEL = "gemini-3.5-flash-lite"
        private const val HTTP_NOT_FOUND = 404
        private const val TEXT_LIMIT = 4000

        /** What a model with a search of its own is asked to do with the query. */
        internal const val INSTRUCTION = "Найди в интернете актуальную информацию по запросу пользователя " +
            "и изложи факты кратко, по-русски, с датами и источниками."
    }
}
