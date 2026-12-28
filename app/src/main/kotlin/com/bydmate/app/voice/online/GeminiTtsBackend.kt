package com.bydmate.app.voice.online

import android.util.Log
import com.bydmate.app.data.remote.HttpPrewarm
import com.bydmate.app.data.repository.SettingsRepository
import com.bydmate.app.voice.TtsGender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Base64

/**
 * Gemini TTS straight from Google (Interactions API), with the user's own Google AI Studio key,
 * whose free tier covers this model. Unlike [OpenRouterTtsBackend] it streams, so a sentence
 * starts playing before it is fully synthesized.
 */
@Suppress("TooManyFunctions") // one transport, two response shapes and their small helpers
class GeminiTtsBackend(
    private val http: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
    private val nowMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) : OnlineTtsBackend {

    override val id: String = ID
    override val limitedRequests: Boolean = true

    private class Refusal(val key: String, val error: OnlineTtsRefusedException, val untilMs: Long)

    // An exhausted quota or a rejected key refuses every request: without this pause each reply
    // would wait for two more refusals (stream, then whole sentence) before the local voice speaks.
    @Volatile private var refusal: Refusal? = null

    override suspend fun configured(): Boolean = key().isNotBlank()

    override suspend fun prewarm() {
        if (configured()) HttpPrewarm.fire(http, baseUrl)
    }

    override suspend fun voiceIdentity(gender: TtsGender): String = "$MODEL|${voiceOf(gender)}|pcm$SAMPLE_RATE"

    override suspend fun streamSampleRate(): Int = SAMPLE_RATE

    override suspend fun synthesize(text: String, gender: TtsGender): TtsPcm =
        request(text, gender, stream = false) { resp ->
            val body = resp.body?.string() ?: throw IOException("Gemini TTS: empty body")
            val bytes = wholeAudio(parse(body)) ?: throw IOException("Gemini TTS: no audio in the response")
            WavCodec.decodeWav(bytes)
        }

    override suspend fun synthesizeStream(text: String, gender: TtsGender, onChunk: (FloatArray) -> Unit) =
        request(text, gender, stream = true) { resp ->
            readAudioStream(resp.body?.source() ?: throw IOException("Gemini TTS: empty body"), onChunk)
        }

    private suspend fun key(): String =
        settingsRepository.getString(SettingsRepository.KEY_GEMINI_TTS_KEY, "").trim()

    private suspend fun <T> request(text: String, gender: TtsGender, stream: Boolean, read: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            val key = key()
            if (key.isBlank()) throw IOException("Gemini TTS: connection not configured")
            refusal?.takeIf { it.key == key && nowMs() < it.untilMs }?.let { throw it.error }
            val call = http.newCall(
                Request.Builder()
                    .url("$baseUrl/v1beta/interactions")
                    .addHeader("x-goog-api-key", key)
                    .post(payload(text, voiceOf(gender), stream).toString().toRequestBody(JSON_MEDIA))
                    .build(),
            )
            try {
                callWithCancelWatcher(call) {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw GoogleApiError.of("Gemini TTS", resp)
                        read(resp)
                    }
                }
            } catch (e: OnlineTtsRefusedException) {
                refusal = Refusal(key, e, nowMs() + REFUSAL_PAUSE_MS)
                throw e
            }
        }

    private fun payload(text: String, voice: String, stream: Boolean) = JSONObject().apply {
        put("model", MODEL)
        val content = JSONObject().put("type", "text").put("text", text)
        put(
            "input",
            JSONArray().put(JSONObject().put("type", "user_input").put("content", JSONArray().put(content))),
        )
        val format = JSONObject().put("type", "audio")
        if (stream) format.put("mime_type", "audio/l16").put("sample_rate", SAMPLE_RATE)
        put("response_format", format)
        put("generation_config", JSONObject().put("speech_config", JSONArray().put(JSONObject().put("voice", voice))))
        if (stream) put("stream", true)
    }

    /** The unary response: steps[] of type model_output, whose content[] holds the audio block. */
    private fun wholeAudio(body: JSONObject): ByteArray? {
        val contents = body.optJSONArray("steps").objects()
            .filter { it.optString("type") == "model_output" }
            .flatMap { it.optJSONArray("content").objects() }
        return contents.lastOrNull { it.optString("type") == "audio" }?.let(::audioData)
    }

    private fun readAudioStream(source: BufferedSource, onChunk: (FloatArray) -> Unit) {
        val pcm = Pcm16Chunker(SAMPLE_RATE, onChunk)
        var done = false
        while (!done) {
            val line = source.readUtf8Line() ?: break
            if (line.startsWith("data:")) done = onStreamEvent(line.removePrefix("data:").trim(), pcm)
        }
        if (pcm.carried > 0) Log.w(TAG, "stream ended with ${pcm.carried} unpaired PCM byte(s), dropped")
        if (pcm.delivered == 0) throw IOException("Gemini TTS: stream ended without audio")
        // A connection closed after some audio is a cut-off sentence, not a finished one.
        if (!done) throw IOException("Gemini TTS: stream ended before synthesis completed")
    }

    /** Handles one SSE event; true once synthesis completed. */
    private fun onStreamEvent(data: String, pcm: Pcm16Chunker): Boolean {
        if (data == "[DONE]") return true
        val event = parse(data)
        event.optJSONObject("error")?.let { throw GoogleApiError.of("Gemini TTS", httpCode = null, it) }
        when (event.optString("event_type")) {
            "interaction.completed" -> return true
            "step.delta" -> event.optJSONObject("delta")
                ?.takeIf { it.optString("type") == "audio" }
                ?.let(::audioData)
                ?.let(pcm::feed)
        }
        return false
    }

    private fun audioData(block: JSONObject): ByteArray? =
        block.optString("data").takeIf { it.isNotEmpty() }?.let {
            try {
                Base64.getDecoder().decode(it)
            } catch (e: IllegalArgumentException) {
                throw IOException("Gemini TTS: audio is not valid base64", e)
            }
        }

    private fun parse(json: String): JSONObject = try {
        JSONObject(json)
    } catch (e: JSONException) {
        throw IOException("Gemini TTS: malformed response", e)
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    companion object {
        const val ID = "gemini_studio"
        const val MODEL = "gemini-3.8-flash-tts"
        const val MALE_VOICE = "Charon"
        const val FEMALE_VOICE = "Kore"
        internal const val REFUSAL_PAUSE_MS = 60_000L

        private const val TAG = "GeminiTts"
        private const val SAMPLE_RATE = 24_000
        private const val NANOS_PER_MS = 1_000_000
        private val JSON_MEDIA = "application/json".toMediaType()

        private fun voiceOf(gender: TtsGender) = if (gender == TtsGender.MALE) MALE_VOICE else FEMALE_VOICE
    }
}
