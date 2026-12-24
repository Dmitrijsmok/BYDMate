package com.bydmate.app.voice.online

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import java.io.IOException

/** A blocked read never observes coroutine cancellation by itself: the sibling watcher
 *  cancels [call] on barge-in or a router timeout, unblocking [block] (same pattern for the
 *  streaming and the whole-sentence transports). UNDISPATCHED: the watcher enters its
 *  try before [block] starts blocking, so a cancellation that lands before the watcher would
 *  have been dispatched still runs its finally. */
internal suspend fun <T> callWithCancelWatcher(call: Call, block: () -> T): T = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        block()
    } catch (e: IOException) {
        // call.cancel() from the watcher's finally surfaces here as a plain IOException; if
        // that's because this coroutine was cancelled, ensureActive() rethrows the real
        // CancellationException so callers see a cancellation, not an ordinary synth failure.
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        watcher.cancel()
    }
}

/** Decodes PCM16 chunk by chunk; a sample straddling two events keeps its first byte here
 *  until the next one arrives. */
internal class Pcm16Chunker(private val sampleRate: Int, private val onChunk: (FloatArray) -> Unit) {
    private var carry = ByteArray(0)
    var delivered = 0
        private set
    val carried: Int get() = carry.size

    fun feed(bytes: ByteArray) {
        val all = carry + bytes
        val even = all.size - all.size % 2
        carry = all.copyOfRange(even, all.size)
        if (even == 0) return
        onChunk(WavCodec.decodePcm16(all.copyOf(even), sampleRate).samples)
        delivered++
    }
}
