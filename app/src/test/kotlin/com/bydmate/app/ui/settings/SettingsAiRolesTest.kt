package com.bydmate.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsAiRolesTest {

    private val nvidia = SettingsUiState(
        primaryConn = "custom", customBaseUrl = "https://integrate.api.nvidia.com/v1", customApiKey = "k", customModel = "m",
    )

    @Test fun `model names read the way Google writes them`() {
        assertEquals("Gemini 3.5 Flash-Lite", geminiModelLabel("gemini-3.5-flash-lite"))
        assertEquals("Gemini 3.8 Flash TTS", geminiModelLabel("gemini-3.8-flash-tts"))
    }

    @Test fun `only chat models are offered to the agent`() {
        val ids = listOf(
            "models/gemini-3.5-flash-lite", "models/gemini-3.8-flash", "models/gemini-3.8-flash-tts",
            "models/gemini-embedding-1", "models/gemma-4", "models/gemini-transcribe-1", "models/gemini-3.8-flash",
        )
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"), geminiChatModels(ids))
    }

    @Test fun `the search row names the engine that really answers`() {
        assertNull(searchEngine(nvidia))
        assertEquals("Google Search", searchEngine(nvidia.copy(geminiTtsKeySet = true)))
        assertEquals("z.ai", searchEngine(SettingsUiState(primaryConn = "zai", zaiApiKey = "z", geminiTtsKeySet = true)))
        assertEquals("Exa", searchEngine(nvidia.copy(exaApiKey = "e", geminiTtsKeySet = true)))
    }

    @Test fun `the active connection is the one the agent uses`() {
        assertEquals("custom", nvidia.copy(geminiTtsKeySet = true).activeConn)
        assertEquals("gemini", SettingsUiState(geminiTtsKeySet = true).activeConn)
        assertEquals("custom", nvidia.copy(primaryConn = "gemini").activeConn)
        assertNull(SettingsUiState().activeConn)
    }
}
