package io.github.tophtab.lspstore.ui.screens.diagnose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiSecureTextField
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.toAiErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val resources = LocalResources.current
    val store = container.aiConfig
    val aiClient = container.aiClient
    val scope = rememberCoroutineScope()

    var base by rememberSaveable { mutableStateOf(AiConfigStore.DEFAULT_BASE) }
    var model by rememberSaveable { mutableStateOf(AiConfigStore.DEFAULT_MODEL) }
    // The stored key is never shown; an empty field keeps it.
    val keyState = rememberTextFieldState()
    var edited by rememberSaveable { mutableStateOf(false) }
    val unconfiguredText = stringResource(R.string.ai_status_unconfigured)
    var statusText by rememberSaveable { mutableStateOf(unconfiguredText) }
    var testing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { store.load() }
        if (!edited) {
            base = loaded.baseUrl
            model = loaded.model
            statusText = if (loaded.ready) {
                resources.getString(R.string.ai_status_configured, loaded.maskedKey)
            } else {
                resources.getString(R.string.ai_status_unconfigured)
            }
        }
    }

    LaunchedEffect(keyState) {
        snapshotFlow { keyState.text.isNotEmpty() }
            .collect { filled -> if (filled) edited = true }
    }

    suspend fun persistDraft(updateStatus: Boolean = true) {
        val config = withContext(Dispatchers.IO) {
            val current = store.load()
            AiConfigStore.Config(
                baseUrl = base.ifBlank { AiConfigStore.DEFAULT_BASE },
                model = model.ifBlank { AiConfigStore.DEFAULT_MODEL },
                key = keyState.text.toString().ifBlank { current.key },
            ).also(store::save)
        }
        base = config.baseUrl
        model = config.model
        keyState.clearText()
        edited = false
        if (updateStatus) {
            statusText = if (config.ready) {
                resources.getString(R.string.ai_status_saved, config.maskedKey)
            } else {
                resources.getString(R.string.ai_status_saved_no_key)
            }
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
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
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
                KomiSecureTextField(
                    state = keyState,
                    label = stringResource(R.string.ai_key_hint),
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
                            statusText = resources.getString(R.string.ai_testing)
                            scope.launch {
                                try {
                                    persistDraft(updateStatus = false)
                                    val started = System.currentTimeMillis()
                                    runCatchingCancellable {
                                        aiClient.chat("You are a connectivity check. Reply with OK.", "ping", maxTokens = 8)
                                    }.onSuccess {
                                        statusText = resources.getString(R.string.ai_test_ok, System.currentTimeMillis() - started)
                                    }.onFailure { error ->
                                        statusText = error.toAiErrorMessage(container.appContext, R.string.ai_test_failed)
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
