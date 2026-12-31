package com.bydmate.app.ui.settings

import com.bydmate.app.agent.LlmConnectionResolver

/** Agent models offered at once; the rest is behind "another model", from Google's own list. */
internal val GEMINI_AGENT_MODELS = listOf(LlmConnectionResolver.GEMINI_MODEL, "gemini-3.8-flash")

private val NOT_FOR_CHAT = listOf("tts", "image", "embedding", "live", "audio", "transcribe", "robotics", "computer-use")

/** The models of Google's list that can be the agent, newest first. */
internal fun geminiChatModels(ids: List<String>): List<String> =
    ids.map { it.removePrefix("models/") }
        .filter { id -> id.startsWith("gemini") && NOT_FOR_CHAT.none { it in id } }
        .distinct()
        .sortedDescending()

/** "gemini-3.5-flash-lite" -> "Gemini 3.5 Flash-Lite", the way Google writes it. */
internal fun geminiModelLabel(id: String): String =
    id.split('-').joinToString(" ") { if (it == "tts") "TTS" else it.replaceFirstChar(Char::uppercase) }
        .replace("Flash Lite", "Flash-Lite")

/** What the agent's web search really goes through, in the order AgentTools.webSearch tries it. */
internal fun searchEngine(state: SettingsUiState): String? = when {
    state.exaApiKey.isNotBlank() -> "Exa"
    state.activeConn == LlmConnectionResolver.ID_OPENROUTER -> "OpenRouter"
    state.activeConn == LlmConnectionResolver.ID_ZAI -> "z.ai"
    state.geminiTtsKeySet -> "Google Search"
    else -> null
}
