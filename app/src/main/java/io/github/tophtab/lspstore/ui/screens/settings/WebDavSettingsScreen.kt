package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.webdav.WebDavConflictChoice
import io.github.tophtab.lspstore.data.webdav.WebDavProblem
import io.github.tophtab.lspstore.data.webdav.WebDavSyncResult
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSettingsSwitchRow
import io.github.tophtab.lspstore.ui.design.KomiSecureTextField
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun WebDavSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val settingsRepo = container.settingsRepository
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    val stored by settingsRepo.webDavSettings.collectAsStateWithLifecycle(initialValue = WebDavSettings())
    val syncState by settingsRepo.webDavSyncState.collectAsStateWithLifecycle(initialValue = WebDavSyncState())

    var serverUrl by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    val passwordState = rememberTextFieldState()
    var edited by rememberSaveable { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var intervalOpen by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(stored.serverUrl, stored.username, edited) {
        if (!edited) {
            serverUrl = stored.serverUrl
            username = stored.username
        }
    }

    LaunchedEffect(passwordState) {
        snapshotFlow { passwordState.text.isNotEmpty() }
            .collect { filled -> if (filled) edited = true }
    }

    val dirty = serverUrl.trim() != stored.serverUrl.trim() ||
        username.trim() != stored.username.trim() ||
        passwordState.text.isNotBlank()

    suspend fun syncSchedule() {
        val current = settingsRepo.webDavSettings.first()
        WebDavSyncScheduler.sync(
            context = container.appContext,
            enabled = current.autoSync && current.isConfigured,
            intervalHours = current.intervalHours,
            reset = true,
        )
    }

    fun runWebDav(block: suspend () -> Int) {
        if (running) return
        running = true
        val work = container.appScope.async {
            runCatchingCancellable { block() }
                .getOrElse { WebDavProblem.SERVER.messageRes() }
        }
        scope.launch {
            try {
                message = resources.getString(work.await())
            } finally {
                running = false
            }
        }
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.settings_webdav),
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
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiText(
                    text = stringResource(R.string.settings_webdav_connection_desc),
                    role = KomiTextRole.Body,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KomiSettingsSectionHead(stringResource(R.string.settings_webdav_connection))
                KomiSettingsGroup {
                    WebDavConnectionFields(
                        serverUrl = serverUrl,
                        username = username,
                        passwordState = passwordState,
                        passwordSaved = stored.hasPassword,
                        running = running,
                        onServerUrlChange = { edited = true; serverUrl = it },
                        onUsernameChange = { edited = true; username = it },
                        onSaveConnection = {
                            runWebDav {
                                val problem = container.webDavSyncCoordinator.configure(
                                    serverUrl,
                                    username,
                                    passwordState.text.toString(),
                                )
                                if (problem == null) {
                                    edited = false
                                    passwordState.clearText()
                                    syncSchedule()
                                    R.string.settings_webdav_saved
                                } else {
                                    problem.messageRes()
                                }
                            }
                        },
                    )
                }
                KomiSettingsGroup {
                    WebDavSyncRows(
                        stored = stored,
                        syncState = syncState,
                        dirty = dirty,
                        running = running,
                        onAutoSyncChange = { enabled ->
                            container.appScope.launch {
                                settingsRepo.setWebDavAutoSync(enabled)
                                syncSchedule()
                            }
                        },
                        onChangeInterval = { intervalOpen = true },
                        onSyncNow = {
                            if (stored.isConfigured && !dirty) {
                                runWebDav { container.webDavSyncCoordinator.sync().messageRes() }
                            }
                        },
                        onUseDevice = {
                            runWebDav {
                                container.webDavSyncCoordinator.resolveConflict(WebDavConflictChoice.USE_DEVICE).messageRes()
                            }
                        },
                        onUseCloud = {
                            runWebDav {
                                container.webDavSyncCoordinator.resolveConflict(WebDavConflictChoice.USE_CLOUD).messageRes()
                            }
                        },
                    )
                }
            }
        }
    }

    if (intervalOpen) {
        CustomIntervalDialog(
            initialHours = stored.intervalHours,
            parseHours = WebDavSyncScheduler::parseIntervalHours,
            onConfirm = { hours ->
                intervalOpen = false
                container.appScope.launch {
                    settingsRepo.setWebDavIntervalHours(hours)
                    syncSchedule()
                }
            },
            onDismiss = { intervalOpen = false },
            title = stringResource(R.string.settings_webdav_interval_title),
            description = stringResource(R.string.settings_webdav_interval_desc),
            hourLabel = stringResource(R.string.settings_webdav_interval_hours),
            invalidMessage = stringResource(R.string.settings_webdav_interval_invalid),
        )
    }
}

@Composable
private fun WebDavConnectionFields(
    serverUrl: String,
    username: String,
    passwordState: TextFieldState,
    passwordSaved: Boolean,
    running: Boolean,
    onServerUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onSaveConnection: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KomiTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            enabled = !running,
            label = stringResource(R.string.settings_webdav_server),
            placeholder = stringResource(R.string.settings_webdav_server_hint),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        KomiTextField(
            value = username,
            onValueChange = onUsernameChange,
            enabled = !running,
            label = stringResource(R.string.settings_webdav_username),
            modifier = Modifier.fillMaxWidth(),
        )
        KomiSecureTextField(
            state = passwordState,
            enabled = !running,
            label = stringResource(R.string.settings_webdav_password),
            placeholder = if (passwordSaved) stringResource(R.string.settings_webdav_password_saved) else null,
            modifier = Modifier.fillMaxWidth(),
        )
        KomiButton(
            onClick = onSaveConnection,
            label = stringResource(R.string.settings_webdav_save),
            enabled = !running,
            fullWidth = true,
        )
    }
}

@Composable
private fun WebDavSyncRows(
    stored: WebDavSettings,
    syncState: WebDavSyncState,
    dirty: Boolean,
    running: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    onChangeInterval: () -> Unit,
    onSyncNow: () -> Unit,
    onUseDevice: () -> Unit,
    onUseCloud: () -> Unit,
) {
    val canSyncNow = !running && stored.isConfigured && !dirty
    val configuration = LocalConfiguration.current
    val formattedLastSuccess = remember(syncState.lastSuccessAt, configuration) {
        if (syncState.lastSuccessAt > 0L) formatWebDavTime(syncState.lastSuccessAt) else ""
    }
    val status = when {
        syncState.conflictPending -> stringResource(R.string.settings_webdav_conflict_message)
        syncState.lastError.isNotBlank() -> stringResource(webDavErrorMessageRes(syncState.lastError))
        syncState.lastSuccessAt > 0L -> stringResource(R.string.settings_webdav_last_success, formattedLastSuccess)
        else -> stringResource(R.string.settings_webdav_never)
    }

    KomiSettingsSwitchRow(
        title = stringResource(R.string.settings_webdav_auto),
        subtitle = stringResource(R.string.settings_webdav_auto_desc),
        checked = stored.autoSync,
        onCheckedChange = onAutoSyncChange,
        enabled = !running,
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_interval),
        subtitle = stringResource(R.string.settings_webdav_interval_desc),
        trailing = {
            KomiButton(
                onClick = onChangeInterval,
                label = stringResource(R.string.settings_webdav_interval_value, stored.intervalHours),
                variant = KomiButtonVariant.Text,
                size = KomiButtonSize.Small,
                enabled = !running,
            )
        },
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_sync_now),
        subtitle = when {
            !stored.isConfigured -> stringResource(R.string.settings_webdav_not_configured)
            dirty -> stringResource(R.string.settings_webdav_save_first)
            else -> stringResource(R.string.settings_webdav_sync_now_desc)
        },
        onClick = if (canSyncNow) onSyncNow else null,
        enabled = canSyncNow,
        trailing = if (running) {
            { CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) }
        } else {
            null
        },
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_status),
        subtitle = status,
        last = !syncState.conflictPending,
    )
    if (syncState.conflictPending) {
        KomiSettingsRow(
            title = stringResource(R.string.settings_webdav_conflict),
            subtitle = stringResource(R.string.settings_webdav_conflict_desc),
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_webdav_use_device),
            subtitle = stringResource(R.string.settings_webdav_use_device_desc),
            onClick = if (running) null else onUseDevice,
            enabled = !running,
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_webdav_use_cloud),
            subtitle = stringResource(R.string.settings_webdav_use_cloud_desc),
            onClick = if (running) null else onUseCloud,
            enabled = !running,
            last = true,
        )
    }
}

private fun formatWebDavTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

internal fun WebDavProblem.messageRes(): Int = when (this) {
    WebDavProblem.INVALID_CONFIG -> R.string.settings_webdav_error_invalid_config
    WebDavProblem.PARENT_MISSING -> R.string.settings_webdav_error_parent
    WebDavProblem.AUTHENTICATION -> R.string.settings_webdav_error_authentication
    WebDavProblem.CREDENTIALS -> R.string.settings_webdav_error_credentials
    WebDavProblem.CONFLICT -> R.string.settings_webdav_error_conflict
    WebDavProblem.QUOTA -> R.string.settings_webdav_error_quota
    WebDavProblem.RETRYABLE -> R.string.settings_webdav_error_retryable
    WebDavProblem.MALFORMED -> R.string.settings_webdav_error_malformed
    WebDavProblem.UNSUPPORTED_VERSION -> R.string.settings_webdav_error_unsupported
    WebDavProblem.TOO_LARGE -> R.string.settings_webdav_error_too_large
    WebDavProblem.SERVER -> R.string.settings_webdav_error_server
}

internal fun webDavErrorMessageRes(name: String): Int =
    WebDavProblem.entries.firstOrNull { it.name == name }?.messageRes()
        ?: R.string.settings_webdav_error_unknown

internal fun WebDavSyncResult.messageRes(): Int = when (this) {
    WebDavSyncResult.Uploaded -> R.string.settings_webdav_uploaded
    WebDavSyncResult.Downloaded -> R.string.settings_webdav_downloaded
    WebDavSyncResult.Unchanged -> R.string.settings_webdav_unchanged
    WebDavSyncResult.Conflict -> R.string.settings_webdav_conflict_message
    is WebDavSyncResult.Error -> problem.messageRes()
}
