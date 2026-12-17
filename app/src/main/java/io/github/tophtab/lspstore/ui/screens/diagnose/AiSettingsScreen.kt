package io.github.tophtab.lspstore.ui.screens.diagnose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: AiSettingsViewModel = viewModel(
        factory = AiSettingsViewModel.factory(container),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val statusText = when (val current = state.status) {
        AiStatus.Unconfigured -> stringResource(R.string.ai_status_unconfigured)
        is AiStatus.Configured -> stringResource(R.string.ai_status_configured, current.masked)
        is AiStatus.Saved -> stringResource(R.string.ai_status_saved, current.masked)
        AiStatus.SavedNoKey -> stringResource(R.string.ai_status_saved_no_key)
        AiStatus.Testing -> stringResource(R.string.ai_testing)
        is AiStatus.TestOk -> stringResource(R.string.ai_test_ok, current.ms)
        is AiStatus.Error -> current.message ?: stringResource(R.string.ai_test_failed)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.ai_settings_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiText(
                    text = stringResource(R.string.ai_settings_desc),
                    role = KomiTextRole.Body,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KomiText(text = statusText, role = KomiTextRole.Label)
                KomiTextField(
                    value = state.baseUrl,
                    onValueChange = viewModel::onBaseUrlChange,
                    label = stringResource(R.string.ai_base_url),
                    modifier = Modifier.fillMaxWidth(),
                )
                KomiTextField(
                    value = state.model,
                    onValueChange = viewModel::onModelChange,
                    label = stringResource(R.string.ai_model),
                    modifier = Modifier.fillMaxWidth(),
                )
                KomiTextField(
                    value = state.apiKey,
                    onValueChange = viewModel::onApiKeyChange,
                    label = stringResource(R.string.ai_key_hint),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KomiButton(
                        onClick = viewModel::save,
                        label = stringResource(R.string.ai_save),
                        enabled = !state.testing,
                    )
                    KomiButton(
                        onClick = viewModel::saveAndTest,
                        label = stringResource(R.string.ai_save_test),
                        variant = KomiButtonVariant.Outline,
                        loading = state.testing,
                        enabled = !state.testing,
                    )
                }
            }
        }
    }
}

internal data class AiSettingsUiState(
    val baseUrl: String = AiConfigStore.DEFAULT_BASE,
    val model: String = AiConfigStore.DEFAULT_MODEL,
    /** The stored key is never displayed; leaving this blank keeps the saved key. */
    val apiKey: String = "",
    val status: AiStatus = AiStatus.Unconfigured,
    val testing: Boolean = false,
)

internal sealed interface AiStatus {
    data object Unconfigured : AiStatus
    data class Configured(val masked: String) : AiStatus
    data class Saved(val masked: String) : AiStatus
    data object SavedNoKey : AiStatus
    data object Testing : AiStatus
    data class TestOk(val ms: Long) : AiStatus
    data class Error(val message: String?) : AiStatus
}

internal class AiSettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val store = container.aiConfig
    private val aiClient = container.aiClient

    private val _state = MutableStateFlow(AiSettingsUiState())
    val state = _state.asStateFlow()

    private var edited = false

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.load() }
            _state.update { current ->
                if (edited) current
                else current.copy(
                    baseUrl = loaded.baseUrl,
                    model = loaded.model,
                    status = if (loaded.ready) AiStatus.Configured(loaded.maskedKey) else AiStatus.Unconfigured,
                )
            }
        }
    }

    fun onBaseUrlChange(value: String) {
        edited = true
        _state.update { it.copy(baseUrl = value) }
    }

    fun onModelChange(value: String) {
        edited = true
        _state.update { it.copy(model = value) }
    }

    fun onApiKeyChange(value: String) {
        edited = true
        _state.update { it.copy(apiKey = value) }
    }

    fun save() {
        if (_state.value.testing) return
        viewModelScope.launch { persistDraft() }
    }

    fun saveAndTest() {
        if (_state.value.testing) return
        _state.update { it.copy(testing = true, status = AiStatus.Testing) }
        viewModelScope.launch {
            try {
                persistDraft(updateStatus = false)
                val started = System.currentTimeMillis()
                runCatchingCancellable {
                    aiClient.chat("You are a connectivity check. Reply with OK.", "ping", maxTokens = 8)
                }.onSuccess {
                    _state.update { it.copy(status = AiStatus.TestOk(System.currentTimeMillis() - started)) }
                }.onFailure { error ->
                    val friendly = (error as? AiException)?.message?.takeIf { it.isNotBlank() }
                        ?: error.toUserMessage(container.appContext, R.string.ai_test_failed)
                    _state.update { it.copy(status = AiStatus.Error(friendly)) }
                }
            } finally {
                _state.update { it.copy(testing = false) }
            }
        }
    }

    private suspend fun persistDraft(updateStatus: Boolean = true): AiConfigStore.Config {
        val draft = _state.value
        val config = withContext(Dispatchers.IO) {
            val current = store.load()
            val next = AiConfigStore.Config(
                baseUrl = draft.baseUrl.ifBlank { AiConfigStore.DEFAULT_BASE },
                model = draft.model.ifBlank { AiConfigStore.DEFAULT_MODEL },
                key = draft.apiKey.ifBlank { current.key },
            )
            store.save(next)
            next
        }
        _state.update { current ->
            current.copy(
                apiKey = "",
                status = if (!updateStatus) current.status
                else if (config.ready) AiStatus.Saved(config.maskedKey)
                else AiStatus.SavedNoKey,
            )
        }
        return config
    }

    companion object {
        fun factory(container: AppContainer) = viewModelFactory {
            initializer { AiSettingsViewModel(container) }
        }
    }
}
