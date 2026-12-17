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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val store = container.aiConfig
    val aiClient = container.aiClient
    val initial = remember { store.load() }
    var base by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var model by rememberSaveable { mutableStateOf(initial.model) }
    // The stored key is never shown; an empty field keeps it.
    var key by rememberSaveable { mutableStateOf("") }
    var status by remember {
        mutableStateOf<AiStatus>(if (initial.ready) AiStatus.Configured(initial.maskedKey) else AiStatus.Unconfigured)
    }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val statusText = when (val current = status) {
        AiStatus.Unconfigured -> stringResource(R.string.ai_status_unconfigured)
        is AiStatus.Configured -> stringResource(R.string.ai_status_configured, current.masked)
        is AiStatus.Saved -> stringResource(R.string.ai_status_saved, current.masked)
        AiStatus.SavedNoKey -> stringResource(R.string.ai_status_saved_no_key)
        AiStatus.Testing -> stringResource(R.string.ai_testing)
        is AiStatus.TestOk -> stringResource(R.string.ai_test_ok, current.ms)
        is AiStatus.Error -> current.message ?: stringResource(R.string.ai_test_failed)
    }

    fun save(): AiConfigStore.Config {
        val current = store.load()
        val config = AiConfigStore.Config(
            baseUrl = base.ifBlank { AiConfigStore.DEFAULT_BASE },
            model = model.ifBlank { AiConfigStore.DEFAULT_MODEL },
            key = key.ifBlank { current.key },
        )
        store.save(config)
        key = ""
        status = if (config.ready) AiStatus.Saved(config.maskedKey) else AiStatus.SavedNoKey
        return config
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
                OutlinedTextField(
                    value = base,
                    onValueChange = { base = it },
                    label = { Text(stringResource(R.string.ai_base_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text(stringResource(R.string.ai_model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.ai_key_hint)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KomiButton(onClick = { save() }, label = stringResource(R.string.ai_save))
                    KomiButton(
                        onClick = {
                            save()
                            scope.launch {
                                testing = true
                                status = AiStatus.Testing
                                try {
                                    val started = System.currentTimeMillis()
                                    aiClient.chat("你是测试助手。", "只回复两个字：能用", maxTokens = 10)
                                    status = AiStatus.TestOk(System.currentTimeMillis() - started)
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (e: Exception) {
                                    status = AiStatus.Error(e.message)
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
