package com.bydmate.app.voice.online

import android.util.Log
import com.bydmate.app.data.repository.SettingsRepository
import com.bydmate.app.voice.TtsGender
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class GeminiTtsBackendTest {

    private lateinit var server: MockWebServer
    private lateinit var backend: GeminiTtsBackend
    private val settings = mockk<SettingsRepository>()
    private var now = 0L

    @Before fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        server = MockWebServer().apply { start() }
        useKey("studio-key")
        backend = GeminiTtsBackend(OkHttpClient(), settings, server.url("/").toString().trimEnd('/')) { now }
    }

    @After fun tearDown() {
        server.shutdown()
        unmockkStatic(Log::class)
    }

    private fun useKey(key: String) {
        coEvery { settings.getString(SettingsRepository.KEY_GEMINI_TTS_KEY, "") } returns key
    }

    private fun pcm(vararg samples: Int): ByteArray =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .apply { samples.forEach { putShort(it.toShort()) } }.array()

    private fun wav(data: ByteArray): ByteArray =
        ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(24_000).putInt(48_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data.size).put(data).array()

    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun audioDelta(bytes: ByteArray) = event(
        "step.delta",
        JSONObject().put("index", 1).put("delta", JSONObject().put("type", "audio").put("data", base64(bytes))),
    )

    private fun event(type: String, body: JSONObject = JSONObject()) =
        "event: $type\ndata: ${body.put("event_type", type)}\n\n"

    private val completed = event("interaction.completed") + "event: done\ndata: [DONE]\n\n"

    private fun sse(body: String) =
        MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

    private fun streamed(text: String = "Привет."): List<Float> = runBlocking {
        val out = mutableListOf<Float>()
        backend.synthesizeStream(text, TtsGender.MALE) { out += it.toList() }
        out
    }

    private fun refusal(): OnlineTtsRefusedException =
        runCatching { streamed() }.exceptionOrNull() as OnlineTtsRefusedException

    @Test
    fun `stream request carries the key in a header and the documented body`() {
        server.enqueue(sse(audioDelta(pcm(1)) + completed))
        streamed()
        val request = server.takeRequest()
        assertEquals("/v1beta/interactions", request.path)
        assertEquals("studio-key", request.getHeader("x-goog-api-key"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("gemini-3.8-flash-tts", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("audio/l16", body.getJSONObject("response_format").getString("mime_type"))
        assertEquals(
            "Привет.",
            body.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"),
        )
        assertEquals(
            "Charon",
            body.getJSONObject("generation_config").getJSONArray("speech_config").getJSONObject(0).getString("voice"),
        )
    }

    @Test
    fun `stream delivers audio deltas in order, joining a sample split between two events`() {
        val bytes = pcm(16_384, -16_384, 8_192)
        val thought = event("step.delta", JSONObject().put("delta", JSONObject().put("type", "text").put("text", "x")))
        server.enqueue(
            sse(
                event("step.start") + thought + audioDelta(bytes.copyOfRange(0, 3)) +
                    audioDelta(bytes.copyOfRange(3, 6)) + completed,
            ),
        )
        assertEquals(listOf(0.5f, -0.5f, 0.25f), streamed())
    }

    @Test
    fun `a stream cut before completion fails`() {
        server.enqueue(sse(audioDelta(pcm(1))))
        assertTrue(runCatching { streamed() }.exceptionOrNull() is IOException)
    }

    @Test
    fun `a stream without audio fails`() {
        server.enqueue(sse(completed))
        assertTrue(runCatching { streamed() }.exceptionOrNull() is IOException)
    }

    @Test
    fun `whole synthesis decodes the WAV of the model output`() {
        val audio = JSONObject().put("type", "audio").put("data", base64(wav(pcm(16_384, -16_384))))
        val step = JSONObject().put("type", "model_output").put("content", JSONArray().put(audio))
        server.enqueue(MockResponse().setBody(JSONObject().put("steps", JSONArray().put(step)).toString()))
        val result = runBlocking { backend.synthesize("Привет.", TtsGender.FEMALE) }
        assertEquals(24_000, result.sampleRate)
        assertArrayEquals(floatArrayOf(0.5f, -0.5f), result.samples, 1e-4f)
        assertFalse(JSONObject(server.takeRequest().body.readUtf8()).has("stream"))
    }

    // The gateway's real answer to a wrong key, recorded 2026-12-24.
    @Test
    fun `an invalid key is recognised in the gateway's array-wrapped 400`() {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """[{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.",
                    "status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID","domain":"googleapis.com"}]}}]""",
            ),
        )
        assertEquals(OnlineTtsFailureKind.KEY_REJECTED, refusal().kind)
    }

    @Test
    fun `an ordinary 400 is not blamed on the key`() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"invalid_request","message":"bad"}}"""))
        val error = runCatching { streamed() }.exceptionOrNull()
        assertTrue(error is IOException && error !is OnlineTtsRefusedException)
    }

    @Test
    fun `an exhausted quota pauses requests, then they resume`() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"quota_exceeded","message":"daily"}}"""))
        assertEquals(OnlineTtsFailureKind.QUOTA, refusal().kind)
        assertEquals(OnlineTtsFailureKind.QUOTA, refusal().kind)
        assertEquals(1, server.requestCount)

        now = GeminiTtsBackend.REFUSAL_PAUSE_MS
        server.enqueue(sse(audioDelta(pcm(16_384)) + completed))
        assertEquals(listOf(0.5f), streamed())
    }

    @Test
    fun `a new key is tried at once after a rejected one`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"authentication","message":"no"}}"""))
        assertEquals(OnlineTtsFailureKind.KEY_REJECTED, refusal().kind)
        useKey("other-key")
        server.enqueue(sse(audioDelta(pcm(16_384)) + completed))
        assertEquals(listOf(0.5f), streamed())
    }

    @Test
    fun `an error event inside the stream is classified`() {
        val error = JSONObject().put("error", JSONObject().put("code", "rate_limit_exceeded").put("message", "slow down"))
        server.enqueue(sse(event("error", error)))
        assertEquals(OnlineTtsFailureKind.QUOTA, refusal().kind)
    }

    @Test
    fun `without a key nothing is sent`() {
        useKey(" ")
        assertFalse(runBlocking { backend.configured() })
        assertTrue(runCatching { streamed() }.isFailure)
        assertEquals(0, server.requestCount)
    }
}
