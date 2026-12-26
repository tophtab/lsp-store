package io.github.tophtab.lspstore.ui.screens.diagnose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiSecureTextField
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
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
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var modelPickerOpen by rememberSaveable { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var modelsLoading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { store.load() }
        if (!edited) {
            base = loaded.baseUrl
            model = loaded.model
        }
    }

    LaunchedEffect(keyState) {
        snapshotFlow { keyState.text.isNotEmpty() }
            .collect { filled -> if (filled) edited = true }
    }

    LaunchedEffect(modelPickerOpen) {
        if (!modelPickerOpen) return@LaunchedEffect
        val trimmedBase = base.trim()
        if (trimmedBase.isEmpty()) {
            modelPickerOpen = false
            message = resources.getString(R.string.ai_base_url_required)
            return@LaunchedEffect
        }
        val key = keyState.text.toString().trim().ifBlank {
            withContext(Dispatchers.IO) { store.load().key }
        }
        if (key.isBlank()) {
            modelPickerOpen = false
            message = resources.getString(R.string.ai_key_required)
            return@LaunchedEffect
        }
        models = emptyList()
        modelsLoading = true
        try {
            runCatchingCancellable { aiClient.listModels(trimmedBase, key) }
                .onSuccess { loaded ->
                    if (loaded.isEmpty()) {
                        modelPickerOpen = false
                        message = resources.getString(R.string.ai_no_models)
                    } else {
                        models = loaded
                    }
                }
                .onFailure { error ->
                    modelPickerOpen = false
                    message = error.toAiErrorMessage(container.appContext, R.string.ai_model_list_failed)
                }
        } finally {
            modelsLoading = false
        }
    }

    suspend fun persistDraft(): Boolean {
        val trimmedBase = base.trim()
        if (trimmedBase.isEmpty()) {
            message = resources.getString(R.string.ai_base_url_required)
            return false
        }
        val current = withContext(Dispatchers.IO) { store.load() }
        val key = keyState.text.toString().trim().ifBlank { current.key }
        if (key.isBlank()) {
            message = resources.getString(R.string.ai_key_required)
            return false
        }
        val config = withContext(Dispatchers.IO) {
            AiConfigStore.Config(
                baseUrl = trimmedBase,
                model = model,
                key = key,
            ).also(store::save)
        }
        base = config.baseUrl
        model = config.model
        keyState.clearText()
        edited = false
        return true
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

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
                KomiSettingsGroup {
                    KomiSettingsRow(
                        title = stringResource(R.string.ai_model),
                        subtitle = model,
                        onClick = { modelPickerOpen = true },
                        enabled = !testing,
                        last = true,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KomiButton(
                        onClick = {
                            if (!testing) scope.launch {
                                if (persistDraft()) {
                                    message = resources.getString(R.string.ai_saved)
                                }
                            }
                        },
                        label = stringResource(R.string.ai_save),
                        enabled = !testing,
                    )
                    KomiButton(
                        onClick = {
                            if (testing) return@KomiButton
                            testing = true
                            scope.launch {
                                try {
                                    if (!persistDraft()) return@launch
                                    val started = System.currentTimeMillis()
                                    runCatchingCancellable {
                                        aiClient.chat("You are a connectivity check. Reply with OK.", "ping", maxTokens = 8)
                                    }.onSuccess {
                                        message = resources.getString(R.string.ai_test_ok, System.currentTimeMillis() - started)
                                    }.onFailure { error ->
                                        message = error.toAiErrorMessage(container.appContext, R.string.ai_test_failed)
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

    if (modelPickerOpen) {
        KomiDialog(
            onDismissRequest = { modelPickerOpen = false },
            title = stringResource(R.string.ai_model_pick),
            dismissLabel = if (modelsLoading) null else stringResource(R.string.action_cancel),
            onDismiss = { modelPickerOpen = false },
        ) {
            if (modelsLoading) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(models) { id ->
                        KomiSettingsRow(
                            title = id,
                            onClick = {
                                model = id
                                edited = true
                                modelPickerOpen = false
                            },
                            last = id == models.last(),
                        )
                    }
                }
            }
        }
    }
}
