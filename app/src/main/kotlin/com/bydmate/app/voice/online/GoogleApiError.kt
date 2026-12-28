package com.bydmate.app.voice.online

import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Reads Google's error answers: which of them refuse every request, and why. */
internal object GoogleApiError {
    private const val MAX_ERROR_CHARS = 500
    private val QUOTA_HTTP = setOf(402, 429)
    private val KEY_HTTP = setOf(401, 403)
    private val QUOTA_CODES =
        setOf("quota_exceeded", "rate_limit_exceeded", "too_many_requests", "resource_exhausted", "payment_required")
    private val KEY_CODES = setOf("authentication", "unauthenticated", "permission_denied")

    fun of(what: String, resp: Response): IOException {
        val text = runCatching { resp.body?.string() }.getOrNull().orEmpty().trim()
        // Google's gateway wraps the error object in an array, the API itself does not.
        val error = runCatching { if (text.startsWith("[")) JSONArray(text).getJSONObject(0) else JSONObject(text) }
            .getOrNull()?.optJSONObject("error") ?: JSONObject()
        return of(what, resp.code, error)
    }

    /** [httpCode] is null for an error that arrived inside a stream. */
    fun of(what: String, httpCode: Int?, error: JSONObject): IOException {
        val status = error.optString("status").ifEmpty { error.optString("code") }
        val message = "$what error ${httpCode ?: "in stream"} $status: ${error.optString("message").take(MAX_ERROR_CHARS)}"
        val kind = when {
            httpCode in QUOTA_HTTP || status.lowercase() in QUOTA_CODES -> OnlineTtsFailureKind.QUOTA
            // An invalid key comes back as HTTP 400 INVALID_ARGUMENT, told apart only by its reason.
            httpCode in KEY_HTTP || status.lowercase() in KEY_CODES || "API_KEY_INVALID" in error.toString() ->
                OnlineTtsFailureKind.KEY_REJECTED
            else -> return IOException(message)
        }
        return OnlineTtsRefusedException(kind, message)
    }
}
