package com.bydmate.app.voice

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Which recognizer hears the driver: the local GigaAM (Russian only) or Google, which also
 *  understands Latvian. Lives in the "voice" prefs like the other voice choices. */
class AsrSource @Inject constructor(@ApplicationContext private val context: Context) {
    fun isGoogle(): Boolean =
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).getString(PREF_KEY, OFFLINE) == GOOGLE

    companion object {
        const val PREF_KEY = "asr_source"
        const val OFFLINE = "offline"
        const val GOOGLE = "google"
    }
}

/** A cloud recognizer tried before the local one. */
interface OnlineRecognizer {
    /** Opens the connection ahead of the first phrase; does nothing while switched off. */
    suspend fun prewarm()

    /** The words of one phrase (16 kHz mono), or null when the local recognizer must decode it:
     *  switched off, no key, no network, refused, too slow, or no words found. */
    suspend fun recognize(samples: FloatArray): String?

    /** Why the last [recognize] gave nothing ("timeout", "empty", …); null when it was not asked. */
    val lastMiss: String? get() = null
}
