package com.bydmate.app.agent

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExaSearchClientTest {

    private fun clientFor(status: Int = 200, body: String? = null): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(status).message(if (status == 200) "OK" else "Error")
                    .body((body ?: "").toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

    // (a) parses fixture into compact JSON, truncating text to ~1500 chars.
    @Test fun search_parses_fixture_and_truncates_text() = runTest {
        val longText = "a".repeat(2000)
        val fixture = """
            {"results": [
              {"title": "Result A", "url": "https://a.example", "text": "$longText"},
              {"title": "Result B", "url": "https://b.example", "text": "short"}
            ]}
        """.trimIndent()
        val client = ExaSearchClient(clientFor(body = fixture))
        val result = client.search("key123", "query text")
        assertTrue(result.isSuccess)
        val json = JSONObject(result.getOrThrow())
        val results = json.getJSONArray("results")
        assertEquals(2, results.length())
        val r0 = results.getJSONObject(0)
        assertEquals("Result A", r0.getString("title"))
        assertEquals("https://a.example", r0.getString("url"))
        assertEquals(1500, r0.getString("text").length)
        assertEquals("short", results.getJSONObject(1).getString("text"))
    }

    // (b) HTTP 401 -> Result.failure.
    @Test fun search_http_401_is_failure() = runTest {
        val client = ExaSearchClient(clientFor(status = 401, body = "unauthorized"))
        val result = client.search("bad-key", "query")
        assertTrue(result.isFailure)
    }

    private fun sse(result: String) = "event: message\ndata: {\"result\":$result,\"jsonrpc\":\"2.0\",\"id\":1}\n\n"

    @Test fun without_key_reads_the_text_of_the_event() = runTest {
        val body = sse("""{"content":[{"type":"text","text":"Title: Kinect"},{"type":"text","text":"60 EUR"}]}""")
        val result = ExaSearchClient(clientFor(body = body)).searchWithoutKey("kinect")
        assertEquals("Title: Kinect\n60 EUR", JSONObject(result.getOrThrow()).getString("results"))
    }

    // The live answer of mcp.exa.ai on 2026-12-28: HTTP 200 with the limit in the result.
    @Test fun without_key_rate_limited_result_is_the_free_limit() = runTest {
        val body = sse("""{"_meta":{"ai.exa/rateLimited":true},"content":[{"type":"text","text":"limit"}],"isError":true}""")
        val result = ExaSearchClient(clientFor(body = body)).searchWithoutKey("q")
        assertTrue(result.exceptionOrNull() is ExaFreeLimitException)
    }

    @Test fun without_key_http_429_is_the_free_limit_and_other_errors_are_not() = runTest {
        assertTrue(ExaSearchClient(clientFor(status = 429)).searchWithoutKey("q").exceptionOrNull() is ExaFreeLimitException)
        val other = ExaSearchClient(clientFor(body = sse("""{"content":[{"text":"boom"}],"isError":true}""")))
            .searchWithoutKey("q")
        assertTrue(other.isFailure && other.exceptionOrNull() !is ExaFreeLimitException)
    }
}
