package com.bydmate.app.agent

import com.bydmate.app.data.remote.LlmHttpException
import com.bydmate.app.data.remote.OpenRouterClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Google's own rules for the agent: signed tool calls, little thinking, a wrong key as HTTP 400. */
@RunWith(RobolectricTestRunner::class)
class LlmAgentBackendGeminiTest {

    private fun conn(id: String = LlmConnectionResolver.ID_GEMINI, model: String = "gemini-3.5-flash-lite") =
        LlmConnection(id, id, "https://host/v1", "k", model)

    private fun call(id: String, extra: String? = null) = AgentToolCall(id, "t", "{}", extra)

    private fun toolCalls(wire: JSONArray, message: Int): JSONArray = wire.getJSONObject(message).getJSONArray("tool_calls")

    private fun signature(call: JSONObject): String =
        call.getJSONObject("extra_content").getJSONObject("google").getString("thought_signature")

    @Test
    fun `a signature travels from the reply back into the next request`() {
        val reply = LlmAgentBackend.parseReply(
            JSONObject(
                """{"content":null,"tool_calls":[{"id":"1","type":"function",
                    "extra_content":{"google":{"thought_signature":"SIG"}},
                    "function":{"name":"t","arguments":"{}"}}]}""",
            ),
        )
        val history = listOf(AgentMessage.User("q"), AgentMessage.Assistant(null, reply.toolCalls))
        assertEquals("SIG", signature(toolCalls(LlmAgentBackend.wireFor(conn(), history), 1).getJSONObject(0)))
    }

    @Test
    fun `only the first unsigned call gets the stand-in, other providers get no signature at all`() {
        val history = listOf(AgentMessage.User("q"), AgentMessage.Assistant(null, listOf(call("1"), call("2"))))
        val calls = toolCalls(LlmAgentBackend.wireFor(conn(), history), 1)
        assertEquals("skip_thought_signature_validator", signature(calls.getJSONObject(0)))
        assertFalse(calls.getJSONObject(1).has("extra_content"))

        val signed = listOf(AgentMessage.Assistant(null, listOf(call("1", """{"google":{}}"""))))
        val custom = LlmAgentBackend.wireFor(conn(LlmConnectionResolver.ID_CUSTOM), signed)
        assertFalse(toolCalls(custom, 0).getJSONObject(0).has("extra_content"))
    }

    @Test
    fun `thinking is kept at the least level the model takes`() {
        fun effort(model: String) = LlmAgentBackend.providerExtras(conn(model = model), streaming = true)!!
            .getString("reasoning_effort")
        assertEquals("minimal", effort("gemini-3.5-flash-lite"))
        assertEquals("minimal", effort("gemini-3.8-flash"))
        assertEquals("low", effort("gemini-4-neon"))
        assertEquals("low", effort("gemini-3.1-pro-preview"))
    }

    @Test
    fun `a rejected key is named and not asked twice`() = runTest {
        val client = mockk<OpenRouterClient>()
        val resolver = mockk<LlmConnectionResolver>()
        coEvery { resolver.primary() } returns conn()
        coEvery { resolver.fallback() } returns null
        coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(LlmHttpException(400, keyRejected = true))

        val error = LlmAgentBackend(client, resolver).chat(listOf(AgentMessage.User("q")), null, null).exceptionOrNull()

        assertEquals("Ключ подключения не подходит, проверь настройки", (error as LlmError).userMessage)
        coVerify(exactly = 1) { client.chatRaw(any(), any(), any(), any(), any(), any()) }
    }
}
