package com.bydmate.app.voice.online

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [29])
class GeminiTranscriberTest {
    private val requests = mutableListOf<Request>()
    private val failures = mutableListOf<OnlineTtsFailureKind>()
    private var on = true
    private var key = "k1"
    private var clock = 0L

    /** A null answer is a lost connection. */
    private fun transcriber(vararg answers: Pair<Int, String>?) = GeminiTranscriber(
        http = OkHttpClient.Builder().addInterceptor { chain ->
            val answer = answers[requests.size]
            requests += chain.request()
            val (code, body) = answer ?: throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
        enabled = { on },
        apiKey = { key },
        onFailure = { failures += it },
        nowMs = { clock },
    )

    private fun models() = requests.map { it.url.pathSegments.last().substringBefore(':') }

    @Test fun `sends the phrase as wav with both languages and returns the words`() = runTest {
        val text = transcriber(200 to LATVIAN).recognize(floatArrayOf(0f, 1f, -1f))

        assertEquals("Atver logu lūdzu", text)
        val request = requests.single()
        assertEquals("k1", request.header("x-goog-api-key"))
        val sent = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("""["lv-LV","ru-RU"]""", sent.getJSONObject("generationConfig")
            .getJSONObject("audioTranscriptionConfig").getJSONArray("languageCodes").toString())
        val audio = sent.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("inlineData")
        assertEquals("audio/wav", audio.getString("mimeType"))
        val wav = WavCodec.decodeWav(Base64.getDecoder().decode(audio.getString("data")))
        assertEquals(16_000, wav.sampleRate)
        assertEquals(3, wav.samples.size)
        assertEquals(1f, wav.samples[1], 0.001f)
        assertEquals(-1f, wav.samples[2], 0.001f)
    }

    @Test fun `asks nothing while switched off or without a key`() = runTest {
        val asr = transcriber()
        on = false
        assertNull(asr.recognize(PHRASE))
        on = true
        key = " "
        assertNull(asr.recognize(PHRASE))
        assertEquals(0, requests.size)
    }

    @Test fun `a model closed for the account gives way to the next one for good`() = runTest {
        val asr = transcriber(404 to "{}", 200 to LATVIAN, 200 to LATVIAN)
        asr.recognize(PHRASE)
        asr.recognize(PHRASE)
        assertEquals(listOf(GeminiTranscriber.MODELS[0], GeminiTranscriber.MODELS[1], GeminiTranscriber.MODELS[1]), models())
    }

    @Test fun `a spent quota pauses the requests and is reported once`() = runTest {
        val asr = transcriber(429 to "{}", 429 to "{}", 200 to LATVIAN)
        assertNull(asr.recognize(PHRASE))
        assertNull(asr.recognize(PHRASE))
        assertEquals(1, requests.size)
        clock += GeminiTranscriber.REFUSAL_PAUSE_MS
        assertNull(asr.recognize(PHRASE))
        assertEquals(listOf(OnlineTtsFailureKind.QUOTA), failures)
        clock += GeminiTranscriber.REFUSAL_PAUSE_MS
        assertEquals("Atver logu lūdzu", asr.recognize(PHRASE))
    }

    @Test fun `a rejected key is told apart and a new key is tried at once`() = runTest {
        val asr = transcriber(400 to """{"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""",
            200 to LATVIAN)
        assertNull(asr.recognize(PHRASE))
        assertEquals(listOf(OnlineTtsFailureKind.KEY_REJECTED), failures)
        key = "k2"
        assertEquals("Atver logu lūdzu", asr.recognize(PHRASE))
    }

    @Test fun `a lost connection leaves one phrase to the local recognizer and does not pause`() = runTest {
        val asr = transcriber(null, 200 to LATVIAN)
        assertNull(asr.recognize(PHRASE))
        assertEquals("Atver logu lūdzu", asr.recognize(PHRASE))
        assertEquals(listOf(OnlineTtsFailureKind.OTHER), failures)
    }

    @Test fun `why a phrase was left to the local recognizer is kept until the next one`() = runTest {
        val asr = transcriber(null, 200 to """{"candidates":[{"content":{}}]}""", 200 to LATVIAN, 429 to "{}")
        assertNull(asr.lastMiss)
        val misses = (1..5).map { asr.recognize(PHRASE); asr.lastMiss }
        assertEquals(listOf("error", "empty", null, "quota", "paused"), misses)
    }

    @Test fun `an answer without words or not json leaves the phrase to the local recognizer`() = runTest {
        val asr = transcriber(200 to """{"candidates":[{"content":{}}]}""", 200 to "<html>")
        assertNull(asr.recognize(PHRASE))
        assertNull(asr.recognize(PHRASE))
    }

    @Test fun `the words may come only in the transcription details`() = runTest {
        val body = """{"candidates":[{"content":{"parts":[{"audioTranscription":{"text":"Сплит.","languageCode":"ru-RU"}}]}}]}"""
        assertEquals("Сплит", transcriber(200 to body).recognize(PHRASE))
    }

    @Test fun `punctuation around words goes, inside numbers stays`() {
        assertEquals("Включи Яндекс Музыку", GeminiTranscriber.plain("Включи «Яндекс Музыку»."))
        assertEquals("климат на 22,5 в 18:30", GeminiTranscriber.plain("климат на 22,5, в 18:30?"))
    }

    private companion object {
        val PHRASE = FloatArray(16)
        const val LATVIAN = """{"candidates":[{"content":{"parts":[{"text":"Atver logu, lūdzu!",
            "audioTranscription":{"text":"Atver logu, lūdzu!","languageCode":"lv-LV"}}]}}]}"""
    }
}
