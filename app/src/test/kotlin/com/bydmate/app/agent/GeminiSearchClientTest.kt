package com.bydmate.app.agent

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
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiSearchClientTest {
    private val requests = mutableListOf<Request>()

    private fun client(vararg answers: Pair<Int, String>) = GeminiSearchClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val (code, body) = answers[requests.size]
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
    )

    private fun models() = requests.map { it.url.pathSegments.last().substringBefore(':') }

    @Test fun `searches with the key and returns the text with its sources`() = runTest {
        val result = client(200 to GROUNDED).search("k1", "Kinect цена EUR")

        val json = JSONObject(result.getOrThrow())
        assertEquals("Около 60 EUR.", json.getString("results"))
        assertEquals("""["ebay.de","ss.lv"]""", json.getJSONArray("sources").toString())
        val request = requests.single()
        assertEquals("k1", request.header("x-goog-api-key"))
        val sent = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertTrue(sent.getJSONArray("tools").getJSONObject(0).has("google_search"))
        assertEquals("Kinect цена EUR", sent.getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test fun `an answer from memory is not a search result`() = runTest {
        val body = """{"candidates":[{"content":{"parts":[{"text":"Около 5000 рублей"}]}}]}"""
        assertTrue(client(200 to body).search("k", "q").isFailure)
    }

    @Test fun `a model closed for the account gives way to the current one`() = runTest {
        assertTrue(client(404 to "{}", 200 to GROUNDED).search("k", "q").isSuccess)
        assertEquals(listOf(GeminiSearchClient.FREE_SEARCH_MODEL, GeminiSearchClient.CURRENT_MODEL), models())
    }

    @Test fun `a spent quota does not move on to another model`() = runTest {
        assertEquals("Gemini HTTP 429", client(429 to "{}").search("k", "q").exceptionOrNull()?.message)
        assertEquals(listOf(GeminiSearchClient.FREE_SEARCH_MODEL), models())
    }

    private companion object {
        const val GROUNDED = """{"candidates":[{"content":{"parts":[{"text":"Около "},{"text":"60 EUR."}]},
            "groundingMetadata":{"webSearchQueries":["kinect"],"groundingChunks":[
            {"web":{"uri":"https://r/1","title":"ebay.de"}},{"web":{"uri":"https://r/2","title":"ss.lv"}},
            {"web":{"uri":"https://r/3","title":"ebay.de"}}]}}]}"""
    }
}
