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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiException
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val store = container.aiConfig
    val aiClient = container.aiClient
    val scope = rememberCoroutineScope()

    var base by rememberSaveable { mutableStateOf(AiConfigStore.DEFAULT_BASE) }
    var model by rememberSaveable { mutableStateOf(AiConfigStore.DEFAULT_MODEL) }
    // The stored key is never shown; an empty field keeps it.
    var key by rememberSaveable { mutableStateOf("") }
    var edited by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<AiStatus>(AiStatus.Unconfigured) }
    var testing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { store.load() }
        if (!edited) {
            base = loaded.baseUrl
            model = loaded.model
            status = if (loaded.ready) AiStatus.Configured(loaded.maskedKey) else AiStatus.Unconfigured
        }
    }

    val statusText = when (val current = status) {
        AiStatus.Unconfigured -> stringResource(R.string.ai_status_unconfigured)
        is AiStatus.Configured -> stringResource(R.string.ai_status_configured, current.masked)
        is AiStatus.Saved -> stringResource(R.string.ai_status_saved, current.masked)
        AiStatus.SavedNoKey -> stringResource(R.string.ai_status_saved_no_key)
        AiStatus.Testing -> stringResource(R.string.ai_testing)
        is AiStatus.TestOk -> stringResource(R.string.ai_test_ok, current.ms)
        is AiStatus.Error -> current.message ?: stringResource(R.string.ai_test_failed)
    }

    suspend fun persistDraft(updateStatus: Boolean = true) {
        val config = withContext(Dispatchers.IO) {
            val current = store.load()
            AiConfigStore.Config(
                baseUrl = base.ifBlank { AiConfigStore.DEFAULT_BASE },
                model = model.ifBlank { AiConfigStore.DEFAULT_MODEL },
                key = key.ifBlank { current.key },
            ).also(store::save)
        }
        key = ""
        if (updateStatus) {
            status = if (config.ready) AiStatus.Saved(config.maskedKey) else AiStatus.SavedNoKey
        }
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
                    value = base,
                    onValueChange = { edited = true; base = it },
                    label = stringResource(R.string.ai_base_url),
                    modifier = Modifier.fillMaxWidth(),
                )
                KomiTextField(
                    value = model,
                    onValueChange = { edited = true; model = it },
                    label = stringResource(R.string.ai_model),
                    modifier = Modifier.fillMaxWidth(),
                )
                KomiTextField(
                    value = key,
                    onValueChange = { edited = true; key = it },
                    label = stringResource(R.string.ai_key_hint),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KomiButton(
                        onClick = { if (!testing) scope.launch { persistDraft() } },
                        label = stringResource(R.string.ai_save),
                        enabled = !testing,
                    )
                    KomiButton(
                        onClick = {
                            if (testing) return@KomiButton
                            testing = true
                            status = AiStatus.Testing
                            scope.launch {
                                try {
                                    persistDraft(updateStatus = false)
                                    val started = System.currentTimeMillis()
                                    runCatchingCancellable {
                                        aiClient.chat("You are a connectivity check. Reply with OK.", "ping", maxTokens = 8)
                                    }.onSuccess {
                                        status = AiStatus.TestOk(System.currentTimeMillis() - started)
                                    }.onFailure { error ->
                                        val friendly = (error as? AiException)?.message?.takeIf { it.isNotBlank() }
                                            ?: error.toUserMessage(container.appContext, R.string.ai_test_failed)
                                        status = AiStatus.Error(friendly)
                                    }
                                } finally {
                                    testing = false
                                }
                            }
                        },
                        label = stringResource(R.string.ai_save_test),
                        variant = KomiButtonVariant.Outline,
                        loading = testing,
                        enabled = !testing,
                    )
                }
            }
        }
    }
}

private sealed interface AiStatus {
    data object Unconfigured : AiStatus
    data class Configured(val masked: String) : AiStatus
    data class Saved(val masked: String) : AiStatus
    data object SavedNoKey : AiStatus
    data object Testing : AiStatus
    data class TestOk(val ms: Long) : AiStatus
    data class Error(val message: String?) : AiStatus
}
