package com.bydmate.app.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class MicLookTest {
    private val looks = mutableListOf<MicLook>()
    private val tracker = MicLookTracker { looks.add(it) }

    @Test fun `green only while a phrase would really be taken`() {
        tracker.reset()
        tracker.update { live = true }
        tracker.update { decoding = true }
        tracker.update { decoding = false; routing = true }
        tracker.update { gated = true }
        tracker.update { routing = false }
        tracker.update { gated = false }
        assertEquals(listOf(MicLook.PREPARING, MicLook.LISTENING, MicLook.BUSY, MicLook.LISTENING), looks)
    }

    @Test fun `a silent microphone outranks everything and recovers`() {
        tracker.reset()
        tracker.update { routing = true; live = false; silent = true }
        tracker.update { live = true; silent = false; routing = false }
        assertEquals(listOf(MicLook.PREPARING, MicLook.SILENT, MicLook.LISTENING), looks)
    }

    @Test fun `a new session starts as preparing and always reports it`() {
        tracker.reset()
        tracker.reset()
        assertEquals(listOf(MicLook.PREPARING, MicLook.PREPARING), looks)
    }
}
