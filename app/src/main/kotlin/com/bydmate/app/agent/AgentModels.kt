package com.bydmate.app.agent

/** One tool invocation requested by the model. [arguments] is the raw JSON string. */
data class AgentToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    /** Raw "extra_content" of the call: Gemini signs its calls there and refuses a history without it. */
    val extraContent: String? = null,
)

/** Chat message in OpenRouter wire vocabulary. */
sealed interface AgentMessage {
    data class System(val content: String) : AgentMessage
    data class User(val content: String) : AgentMessage
    data class Assistant(val content: String?, val toolCalls: List<AgentToolCall> = emptyList()) : AgentMessage
    data class Tool(val toolCallId: String, val content: String) : AgentMessage
}

/** One model turn: final text and/or requested tool calls. [finishReason] is the provider's
 *  stop reason (stop / length / tool_calls / …), null when it said nothing. */
data class AgentReply(
    val content: String?,
    val toolCalls: List<AgentToolCall>,
    val finishReason: String? = null,
)

/** Outcome of one tool call within an agent turn — journal/observability only: [args] as the model
 *  sent them and the [error] the tool answered, each cut to one short line. */
data class AgentToolOutcome(val name: String, val ok: Boolean, val args: String? = null, val error: String? = null) {
    /** `vehicle_control {"command":"sunroof_open"}:ok`, `split_screen {…}:err (reason)`. */
    fun line(): String =
        name + args?.let { " $it" }.orEmpty() + (if (ok) ":ok" else ":err") + error?.let { " ($it)" }.orEmpty()
}

/** Outcome of one user request to the agent. */
sealed interface AgentResult {
    data class Answer(val text: String, val tools: List<AgentToolOutcome> = emptyList()) : AgentResult
    /** Feature off or not configured — caller degrades to the pre-agent behaviour. */
    data object Disabled : AgentResult
    data class Error(val message: String, val tools: List<AgentToolOutcome> = emptyList()) : AgentResult
}
