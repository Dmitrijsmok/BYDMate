package com.bydmate.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bydmate.app.R
import com.bydmate.app.agent.LlmConnectionResolver
import com.bydmate.app.ui.theme.AccentGreen
import com.bydmate.app.ui.theme.AccentOrange
import com.bydmate.app.ui.theme.CardSurfaceElevated
import com.bydmate.app.ui.theme.TextMuted
import com.bydmate.app.ui.theme.TextPrimary
import com.bydmate.app.voice.AsrSource
import com.bydmate.app.voice.TtsVoiceCatalog
import com.bydmate.app.voice.online.GeminiTtsBackend
import com.bydmate.app.voice.online.TtsRouter

private const val GOOGLE = "Google"
private const val OPENROUTER_VOICE = "gemini"
private const val MINIMAX_VOICE = "minimax"

@Composable
private fun RolesCard(verticalPadding: Dp, spacing: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = CardSurfaceElevated),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = verticalPadding),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

/** The one Google AI Studio key: recognition, the voice, the search and the agent all use it. */
@Composable
internal fun GoogleKeyCard(state: SettingsUiState, viewModel: SettingsViewModel) {
    val id = LlmConnectionResolver.ID_GEMINI
    RolesCard(verticalPadding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dot = when {
                !state.geminiTtsKeySet -> TextMuted
                state.geminiKeyRejected -> AccentOrange
                else -> AccentGreen
            }
            Box(modifier = Modifier.size(9.dp).background(dot, CircleShape))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Google Gemini", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        if (state.geminiTtsKeySet) {
            val checking = state.connTestRunning == id
            SettingActionRow(
                title = "•••• " + stringResource(R.string.settings_minimax_key_saved_placeholder),
                description = state.connTestResults[id],
                buttonLabel = stringResource(R.string.settings_app_sets_delete),
                onClick = { viewModel.setGeminiTtsKey("") },
                secondButtonLabel = stringResource(
                    if (checking) R.string.settings_conn_checking else R.string.settings_conn_check,
                ),
                onSecondClick = { viewModel.testConnection(id) },
                secondButtonEnabled = state.connTestRunning == null,
            )
        } else {
            var input by remember { mutableStateOf("") }
            SettingsTextField(
                label = stringResource(R.string.settings_conn_api_key_label),
                value = input,
                onValueChange = { input = it },
                keyboardType = KeyboardType.Password,
                secret = true,
            )
            SettingHint(stringResource(R.string.settings_gemini_key_hint))
            SettingActionButton(
                stringResource(R.string.settings_app_sets_save),
                onClick = { viewModel.setGeminiTtsKey(input) },
                style = SettingButtonStyle.Primary,
                enabled = input.isNotBlank(),
            )
        }
    }
    if (state.showGeminiModelPicker) {
        CustomModelPickerDialog(
            models = state.geminiModelList,
            loading = state.geminiModelsLoading,
            selectedId = state.geminiAgentModel,
            onSelect = { viewModel.selectGeminiAgent(it) },
            onDismiss = { viewModel.hideGeminiModelPicker() },
        )
    }
}

/** What does which part of a voice request, with the choice in place. Nothing to show before setup. */
@Composable
internal fun AiRolesCard(state: SettingsUiState, viewModel: SettingsViewModel) {
    if (state.configuredConns.isEmpty()) return
    SectionHeader(text = stringResource(R.string.settings_roles_header))
    RolesCard(verticalPadding = 0.dp) {
        AsrRole(state, viewModel)
        SettingDivider()
        SettingValueRow(
            title = stringResource(R.string.settings_role_quick_title),
            description = stringResource(R.string.settings_role_quick_desc),
            value = stringResource(R.string.settings_role_quick_value),
        )
        SettingDivider()
        AgentRole(state, viewModel)
        SettingDivider()
        SettingValueRow(
            title = stringResource(R.string.settings_search_status_title),
            description = stringResource(R.string.settings_role_search_desc),
            value = searchEngine(state) ?: stringResource(R.string.settings_role_search_free),
        )
        SettingDivider()
        VoiceRole(state, viewModel)
    }
}

@Composable
private fun AsrRole(state: SettingsUiState, viewModel: SettingsViewModel) {
    val google = "$GOOGLE · Gemini Transcribe"
    val offline = downloadedLabel(
        "GigaAM · " + stringResource(R.string.settings_asr_source_offline), state.gigaAmModelReady,
    )
    SettingMenuRow(
        title = stringResource(R.string.settings_role_asr_title),
        description = stringResource(R.string.settings_role_asr_desc),
        value = if (state.asrSource == AsrSource.GOOGLE) google else offline,
        options = buildList {
            if (state.geminiTtsKeySet) add(SettingMenuOption(google) { viewModel.setAsrSource(AsrSource.GOOGLE) })
            add(SettingMenuOption(offline) { viewModel.setAsrSource(AsrSource.OFFLINE) })
        },
    )
}

/** Display names of the configured connections; [LlmConnectionResolver.ID_GEMINI] included. */
@Composable
private fun connLabels(state: SettingsUiState): Map<String, String> {
    val custom = state.customName.ifBlank { stringResource(R.string.settings_conn_custom_title) }
    return state.configuredConns.associateWith { id ->
        when (id) {
            LlmConnectionResolver.ID_OPENROUTER ->
                "OpenRouter · ${state.openRouterModelName.ifBlank { state.openRouterModel }}"
            LlmConnectionResolver.ID_ZAI -> "z.ai · ${LlmConnectionResolver.ZAI_MODEL}"
            LlmConnectionResolver.ID_CUSTOM -> "$custom · ${state.customModel.substringAfterLast('/')}"
            else -> "$GOOGLE · ${geminiModelLabel(state.geminiAgentModel)}"
        }
    }
}

@Composable
private fun AgentRole(state: SettingsUiState, viewModel: SettingsViewModel) {
    val off = stringResource(R.string.settings_role_off)
    val otherModel = stringResource(R.string.settings_role_other_google_model)
    val labels = connLabels(state)

    fun option(label: String, select: () -> Unit) = SettingMenuOption(label) {
        select()
        if (!state.agentEnabled) viewModel.setAgentEnabled(true)
    }
    SettingMenuRow(
        title = stringResource(R.string.settings_agent_section_header),
        description = stringResource(R.string.settings_role_agent_desc),
        value = if (state.agentEnabled) labels[state.activeConn].orEmpty() else off,
        options = buildList {
            if (state.geminiTtsKeySet) {
                (GEMINI_AGENT_MODELS + state.geminiAgentModel).distinct().forEach { model ->
                    add(option("$GOOGLE · ${geminiModelLabel(model)}") { viewModel.selectGeminiAgent(model) })
                }
                add(SettingMenuOption(otherModel) { viewModel.loadGeminiModels() })
            }
            (labels - LlmConnectionResolver.ID_GEMINI).forEach { (id, label) ->
                add(option(label) { viewModel.selectPrimaryConn(id) })
            }
            add(SettingMenuOption(off) { viewModel.setAgentEnabled(false) })
        },
    )
}

@Composable
private fun VoiceRole(state: SettingsUiState, viewModel: SettingsViewModel) {
    val off = stringResource(R.string.settings_role_off)
    val local = TtsVoiceCatalog.ALL.firstOrNull { it.id == state.ttsVoice }?.let { stringResource(it.labelRes) }.orEmpty()
    val voices = buildMap {
        if (state.geminiTtsKeySet) put(GeminiTtsBackend.ID, "$GOOGLE · ${geminiModelLabel(GeminiTtsBackend.MODEL)}")
        if (state.openRouterConfigured) put(OPENROUTER_VOICE, "OpenRouter · Gemini")
        if (state.minimaxKeySet) put(MINIMAX_VOICE, "MiniMax")
        put(
            TtsRouter.OFFLINE,
            downloadedLabel(
                stringResource(R.string.settings_role_offline_voice, local), state.ttsVoice in state.ttsReadyVoices,
            ),
        )
    }
    SettingMenuRow(
        title = stringResource(R.string.settings_role_voice_title),
        description = stringResource(R.string.settings_role_voice_desc),
        value = if (state.ttsEnabled) voices[state.ttsSource] ?: voices.getValue(TtsRouter.OFFLINE) else off,
        options = voices.map { (id, label) ->
            SettingMenuOption(label) {
                viewModel.setTtsSource(id)
                if (!state.ttsEnabled) viewModel.setTtsEnabled(true)
            }
        } + SettingMenuOption(off) { viewModel.setTtsEnabled(false) },
    )
}

@Composable
private fun downloadedLabel(label: String, ready: Boolean): String =
    if (ready) label else stringResource(R.string.settings_role_not_downloaded, label)

/** One row that folds the connections most drivers never need. */
@Composable
internal fun OtherConnectionsSection(content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    RolesCard(verticalPadding = 0.dp) {
        SettingActionRow(
            title = stringResource(R.string.settings_other_connections_title),
            description = stringResource(R.string.settings_other_connections_desc),
            buttonLabel = if (expanded) {
                stringResource(R.string.settings_other_connections_hide) + "  \u25B4"
            } else {
                stringResource(R.string.settings_other_connections_show) + "  \u25BE"
            },
            onClick = { expanded = !expanded },
        )
    }
    if (expanded) content()
}

/** The connection that takes over when the agent's own does not answer. */
@Composable
internal fun FallbackModelCard(state: SettingsUiState, viewModel: SettingsViewModel) {
    RolesCard(verticalPadding = 12.dp, spacing = 8.dp) {
        ConnDropdown(
            label = stringResource(R.string.settings_model_fallback),
            options = connLabels(state).toList(),
            selectedId = state.fallbackConn,
            allowNone = true,
            onSelect = { viewModel.selectFallbackConn(it) },
        )
        SettingHint(stringResource(R.string.settings_models_hint))
    }
}
