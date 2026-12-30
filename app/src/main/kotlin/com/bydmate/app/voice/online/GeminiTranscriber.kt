package com.bydmate.app.voice.online

import android.util.Log
import com.bydmate.app.data.remote.HttpPrewarm
import com.bydmate.app.diagnostics.Trace
import com.bydmate.app.diagnostics.TraceArea
import com.bydmate.app.voice.OnlineRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Speech recognition by Google in Latvian and Russian, with the user's own Google AI Studio key
 * (the one the Gemini voice uses). One phrase per request, already cut out by the local VAD.
 * Every failure answers null, so the phrase is decoded by the local recognizer instead.
 */
class GeminiTranscriber @Suppress("LongParameterList") constructor( // DI-provided lambdas plus test seams
    http: OkHttpClient,
    private val enabled: () -> Boolean,
    private val apiKey: suspend () -> String,
    /** Called when a request failed, once per reason until a request succeeds again. */
    private val onFailure: (OnlineTtsFailureKind) -> Unit = {},
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
    private val nowMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    timeoutMs: Long = TIMEOUT_MS,
) : OnlineRecognizer {

    // The microphone queue holds about six seconds, so a phrase never waits longer than that.
    private val http = http.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()

    private class Refusal(val key: String, val untilMs: Long)
    private class Transcript(val text: String, val language: String)
    private class NoSuchModelException(message: String) : IOException(message)

    // An exhausted quota or a rejected key refuses every request: no point in asking for each phrase.
    @Volatile private var refusal: Refusal? = null
    @Volatile private var reported: OnlineTtsFailureKind? = null
    // Moves on when Google does not offer the model to this account.
    @Volatile private var modelIndex = 0

    @Volatile override var lastMiss: String? = null
        private set

    override suspend fun prewarm() {
        if (enabled() && apiKey().isNotBlank()) HttpPrewarm.fire(http, baseUrl)
    }

    override suspend fun recognize(samples: FloatArray): String? {
        val key = if (enabled()) apiKey().trim() else ""
        val paused = refusal?.let { it.key == key && nowMs() < it.untilMs } == true
        lastMiss = if (paused) "paused" else null
        if (key.isEmpty() || paused) return null
        val startedAt = nowMs()
        return try {
            val transcript = withContext(Dispatchers.IO) { request(key, payload(samples)) }
            refusal = null
            reported = null
            val text = plain(transcript.text)
            if (text.isEmpty()) lastMiss = "empty"
            trace(lastMiss ?: "ok", startedAt, transcript.language)
            text.ifEmpty { null }
        } catch (e: IOException) {
            onRequestFailed(key, e, startedAt)
            null
        }
    }

    private fun onRequestFailed(key: String, e: IOException, startedAt: Long) {
        val kind = (e as? OnlineTtsRefusedException)?.kind ?: OnlineTtsFailureKind.OTHER
        if (e is OnlineTtsRefusedException) refusal = Refusal(key, nowMs() + REFUSAL_PAUSE_MS)
        Log.w(TAG, "online recognition failed: ${e.message}")
        val miss = when {
            e is InterruptedIOException -> "timeout"
            kind == OnlineTtsFailureKind.OTHER -> "error"
            else -> kind.name.lowercase()
        }
        lastMiss = miss
        trace(miss, startedAt)
        if (reported != kind) {
            reported = kind
            onFailure(kind)
        }
    }

    /** What happened to the phrase, never its words. */
    private fun trace(result: String, startedAt: Long, language: String? = null) {
        Trace.event(TraceArea.VOICE, "asr-online", "result" to result, "ms" to nowMs() - startedAt,
            "lang" to language?.ifEmpty { null }, "model" to MODELS[modelIndex])
    }

    private suspend fun request(key: String, body: String): Transcript {
        while (true) {
            try {
                return requestModel(key, body)
            } catch (e: NoSuchModelException) {
                if (modelIndex == MODELS.lastIndex) throw e
                Log.w(TAG, "${MODELS[modelIndex]} is not offered, trying the next model")
                modelIndex++
            }
        }
    }

    private suspend fun requestModel(key: String, body: String): Transcript {
        val call = http.newCall(
            Request.Builder()
                .url("$baseUrl/v1beta/models/${MODELS[modelIndex]}:generateContent")
                .addHeader("x-goog-api-key", key)
                .post(body.toRequestBody(JSON_MEDIA))
                .build(),
        )
        return callWithCancelWatcher(call) {
            call.execute().use { resp ->
                when {
                    resp.isSuccessful -> parse(resp.body?.string().orEmpty())
                    resp.code == HTTP_NOT_FOUND -> throw NoSuchModelException("Gemini ASR: HTTP $HTTP_NOT_FOUND")
                    else -> throw GoogleApiError.of("Gemini ASR", resp)
                }
            }
        }
    }

    private fun payload(samples: FloatArray): String {
        val audio = JSONObject().put("mimeType", "audio/wav")
            .put("data", Base64.getEncoder().encodeToString(WavCodec.encodeWav(samples, SAMPLE_RATE)))
        val content = JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("inlineData", audio)))
        val config = JSONObject().put("languageCodes", JSONArray(LANGUAGES)).put("mode", "VERBATIM")
        return JSONObject()
            .put("contents", JSONArray().put(content))
            .put("generationConfig", JSONObject().put("audioTranscriptionConfig", config))
            .toString()
    }

    private fun parse(json: String): Transcript {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IOException("Gemini ASR: malformed response", e)
        }
        val array = root.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val parts = (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }
        val details = parts.mapNotNull { it.optJSONObject("audioTranscription") }
        val text = parts.joinToString(" ") { part ->
            part.optString("text").ifBlank { part.optJSONObject("audioTranscription")?.optString("text").orEmpty() }
        }
        return Transcript(text, details.firstNotNullOfOrNull { it.optString("languageCode").ifEmpty { null } }.orEmpty())
    }

    companion object {
        internal const val TIMEOUT_MS = 5_000L
        internal const val REFUSAL_PAUSE_MS = 60_000L
        internal val MODELS = listOf("gemini-transcribe-1", "gemini-3.5-transcribe")

        private const val TAG = "GeminiAsr"
        private const val SAMPLE_RATE = 16_000
        private const val NANOS_PER_MS = 1_000_000
        private const val HTTP_NOT_FOUND = 404
        private val JSON_MEDIA = "application/json".toMediaType()
        private val LANGUAGES = listOf("lv-LV", "ru-RU")

        // The local recognizer writes no punctuation and the command matchers rely on it. Only the
        // marks around words go: «22,5» and «18:30» keep theirs.
        private val PUNCTUATION = Regex("[.,!?…;:]+(?=[\\s»”\"]|$)|[«»“”„\"]")
        private val SPACES = Regex("\\s+")

        internal fun plain(text: String): String = text.replace(PUNCTUATION, "").replace(SPACES, " ").trim()
    }
}
