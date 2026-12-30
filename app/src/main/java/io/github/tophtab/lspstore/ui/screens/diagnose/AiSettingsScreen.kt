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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.splitScaffoldPadding
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiSecureTextField
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSwitchRow
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.RadioButtonChecked
import io.github.tophtab.lspstore.ui.design.RadioButtonUnchecked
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

    val stored by store.configFlow.collectAsStateWithLifecycle()
    var base by rememberSaveable { mutableStateOf(stored.baseUrl) }
    var model by rememberSaveable { mutableStateOf(stored.model) }
    // The stored key is never shown; an empty field keeps it.
    val keyState = rememberTextFieldState()
    var edited by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var modelPickerOpen by rememberSaveable { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var modelsLoading by remember { mutableStateOf(false) }
    var modelsError by remember { mutableStateOf<String?>(null) }
    val formEnabled = stored.enabled && !testing

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { store.load() }
    }

    LaunchedEffect(stored.baseUrl, stored.model, edited) {
        if (!edited) {
            base = stored.baseUrl
            model = stored.model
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
        modelsError = null
        modelsLoading = true
        try {
            runCatchingCancellable { aiClient.listModels(trimmedBase, key) }
                .onSuccess { loaded ->
                    if (loaded.isEmpty()) {
                        modelsError = resources.getString(R.string.ai_no_models)
                    } else {
                        models = loaded
                    }
                }
                .onFailure { error ->
                    modelsError = error.toAiErrorMessage(container.appContext, R.string.ai_model_list_failed)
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
                enabled = stored.enabled,
            ).also(store::save)
        }
        base = config.baseUrl
        model = config.model
        keyState.clearText()
        edited = false
        return true
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScaffold(
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.ai_settings_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        val insets = innerPadding.splitScaffoldPadding()
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(insets.containerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        insets.scrollContentPadding(
                            start = 16.dp,
                            top = 8.dp,
                            end = 16.dp,
                            bottom = 28.dp,
                        ),
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiSettingsGroup {
                    KomiSettingsSwitchRow(
                        title = stringResource(R.string.ai_enable),
                        subtitle = null,
                        checked = stored.enabled,
                        onCheckedChange = { checked ->
                            container.appScope.launch(Dispatchers.IO) { store.setEnabled(checked) }
                        },
                        enabled = !testing,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        KomiTextField(
                            value = base,
                            onValueChange = { edited = true; base = it },
                            label = stringResource(R.string.ai_base_url),
                            enabled = formEnabled,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        KomiSecureTextField(
                            state = keyState,
                            label = stringResource(R.string.ai_key_hint),
                            enabled = formEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    KomiDivider(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    )
                    KomiSettingsRow(
                        title = stringResource(R.string.ai_model),
                        onClick = { modelPickerOpen = true },
                        enabled = formEnabled,
                        trailing = {
                            KomiButton(
                                onClick = { modelPickerOpen = true },
                                label = model.ifBlank { stringResource(R.string.ai_model_pick) },
                                variant = KomiButtonVariant.Text,
                                size = KomiButtonSize.Small,
                                enabled = formEnabled,
                            )
                        },
                        last = true,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    KomiButton(
                        onClick = {
                            if (formEnabled) scope.launch {
                                if (persistDraft()) {
                                    message = resources.getString(R.string.ai_saved)
                                }
                            }
                        },
                        label = stringResource(R.string.ai_save),
                        enabled = formEnabled,
                        fullWidth = true,
                        modifier = Modifier.weight(1f),
                    )
                    KomiButton(
                        onClick = {
                            if (!formEnabled) return@KomiButton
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
                        enabled = formEnabled,
                        fullWidth = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    if (modelPickerOpen) {
        ModelPickerDialog(
            currentModel = model,
            models = models,
            loading = modelsLoading,
            error = modelsError,
            onSelect = { chosen ->
                model = chosen
                edited = true
                modelPickerOpen = false
            },
            onDismiss = { modelPickerOpen = false },
        )
    }
}

@Composable
private fun ModelPickerDialog(
    currentModel: String,
    models: List<String>,
    loading: Boolean,
    error: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val trimmedQuery = query.trim()
    val listState = rememberLazyListState()
    val filtered = remember(models, trimmedQuery) {
        if (trimmedQuery.isEmpty()) models
        else models.filter { it.contains(trimmedQuery, ignoreCase = true) }
    }
    val offerCustom = trimmedQuery.isNotEmpty() && models.none { it.equals(trimmedQuery, ignoreCase = true) }

    LaunchedEffect(trimmedQuery) {
        listState.scrollToItem(0)
    }

    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_model_pick),
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KomiTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.ai_model_search),
                leadingIcon = Icons.Filled.Search,
                trailing = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.action_clear))
                        }
                    }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        when {
                            filtered.size == 1 -> onSelect(filtered.first())
                            trimmedQuery.isNotEmpty() -> onSelect(trimmedQuery)
                        }
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            when {
                loading && trimmedQuery.isEmpty() -> Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                else -> {
                    if (error != null) {
                        KomiText(
                            text = error,
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.5.sp,
                        )
                    }
                    if (filtered.isNotEmpty() || offerCustom) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        ) {
                            items(filtered, key = { "model:$it" }) { id ->
                                val selected = id == currentModel.trim()
                                KomiSettingsRow(
                                    title = id,
                                    leading = {
                                        Icon(
                                            if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
                                            contentDescription = null,
                                            tint = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = { onSelect(id) },
                                    trailing = {},
                                    last = !offerCustom && id == filtered.last(),
                                )
                            }
                            if (offerCustom) {
                                item(key = "custom") {
                                    KomiSettingsRow(
                                        title = stringResource(R.string.ai_model_use_custom, trimmedQuery),
                                        leading = {
                                            Icon(
                                                Icons.Filled.Add,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        onClick = { onSelect(trimmedQuery) },
                                        trailing = {},
                                        last = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
