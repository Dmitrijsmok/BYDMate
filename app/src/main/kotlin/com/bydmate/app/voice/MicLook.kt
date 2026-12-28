package com.bydmate.app.voice

/** What the microphone icon tells the driver. Only [LISTENING] means "speak, you are heard". */
enum class MicLook {
    /** The engine or the microphone is still opening. */
    PREPARING,
    LISTENING,
    /** A phrase is being recognized or answered, or the agent is speaking: a new one is not taken. */
    BUSY,
    /** Android delivers only silence: another app holds the microphone. */
    SILENT,
}

/**
 * The facts of one voice session behind [MicLook]. They change on the capture thread, in the
 * session and in the routing job, so every change goes through [update], which reports the look
 * only when it became a different one. The report runs under the lock: looks arrive in order.
 */
internal class MicLookTracker(private val onChange: (MicLook) -> Unit) {
    class Facts {
        var live = false
        var silent = false
        var gated = false
        var decoding = false
        var routing = false

        fun look(): MicLook = when {
            silent -> MicLook.SILENT
            !live -> MicLook.PREPARING
            gated || decoding || routing -> MicLook.BUSY
            else -> MicLook.LISTENING
        }
    }

    private var facts = Facts()
    private var shown: MicLook? = null

    /** A new session: nothing is known about its microphone yet. */
    fun reset() = synchronized(this) {
        facts = Facts()
        // Always reported: an automation answer may have shown the icon in a look of its own.
        shown = null
        report()
    }

    fun update(change: Facts.() -> Unit) = synchronized(this) {
        facts.change()
        report()
    }

    private fun report() {
        val look = facts.look()
        if (look == shown) return
        shown = look
        runCatching { onChange(look) }
    }
}
