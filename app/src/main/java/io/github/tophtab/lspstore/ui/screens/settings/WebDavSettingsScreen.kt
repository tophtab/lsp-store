package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.webdav.WebDavConflictChoice
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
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
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import java.text.DateFormat
import java.util.Date

@Composable
fun WebDavSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val state by viewModel.state.collectAsStateWithLifecycle()
    var intervalOpen by rememberSaveable { mutableStateOf(false) }
    var intervalInput by rememberSaveable { mutableStateOf("") }
    var intervalInvalid by rememberSaveable { mutableStateOf(false) }

    fun openInterval() {
        intervalInput = state.webDavIntervalHours.toString()
        intervalInvalid = false
        intervalOpen = true
    }

    fun submitInterval() {
        val hours = WebDavSyncScheduler.parseIntervalHours(intervalInput)
        if (hours == null) {
            intervalInvalid = true
            return
        }
        intervalOpen = false
        viewModel.setWebDavIntervalHours(hours)
    }

    ToastMessageEffect(
        message = state.message,
        onConsumed = viewModel::clearMessage,
    )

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
        KomiConstrainedContent(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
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
                        state = state,
                        onServerUrlChange = viewModel::updateWebDavServerUrl,
                        onUsernameChange = viewModel::updateWebDavUsername,
                        onPasswordChange = viewModel::updateWebDavPassword,
                        onSaveConnection = viewModel::saveWebDavConnection,
                    )
                }
                KomiSettingsGroup {
                    WebDavSyncRows(
                        state = state,
                        onAutoSyncChange = viewModel::setWebDavAutoSync,
                        onChangeInterval = ::openInterval,
                        onSyncNow = viewModel::syncWebDavNow,
                        onUseDevice = {
                            viewModel.resolveWebDavConflict(WebDavConflictChoice.USE_DEVICE)
                        },
                        onUseCloud = {
                            viewModel.resolveWebDavConflict(WebDavConflictChoice.USE_CLOUD)
                        },
                    )
                }
            }
        }
    }

    if (intervalOpen) {
        CustomIntervalDialog(
            input = intervalInput,
            invalid = intervalInvalid,
            onInputChange = { value ->
                intervalInput = value.filter(Char::isDigit).take(3)
                intervalInvalid = false
            },
            onConfirm = ::submitInterval,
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
    state: SettingsUiState,
    onServerUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSaveConnection: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KomiTextField(
            value = state.webDavServerUrl,
            onValueChange = onServerUrlChange,
            enabled = !state.webDavRunning,
            label = stringResource(R.string.settings_webdav_server),
            placeholder = stringResource(R.string.settings_webdav_server_hint),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        KomiTextField(
            value = state.webDavUsername,
            onValueChange = onUsernameChange,
            enabled = !state.webDavRunning,
            label = stringResource(R.string.settings_webdav_username),
            modifier = Modifier.fillMaxWidth(),
        )
        KomiTextField(
            value = state.webDavPassword,
            onValueChange = onPasswordChange,
            enabled = !state.webDavRunning,
            label = stringResource(R.string.settings_webdav_password),
            // A saved ciphertext stays until a new password is typed.
            placeholder = if (state.webDavPasswordSaved) {
                stringResource(R.string.settings_webdav_password_saved)
            } else {
                null
            },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        KomiButton(
            onClick = onSaveConnection,
            label = stringResource(R.string.settings_webdav_save),
            enabled = !state.webDavRunning,
            fullWidth = true,
        )
    }
}

@Composable
private fun WebDavSyncRows(
    state: SettingsUiState,
    onAutoSyncChange: (Boolean) -> Unit,
    onChangeInterval: () -> Unit,
    onSyncNow: () -> Unit,
    onUseDevice: () -> Unit,
    onUseCloud: () -> Unit,
) {
    val running = state.webDavRunning
    val canSyncNow = !running && state.webDavConfigured && !state.webDavDirty
    val configuration = LocalConfiguration.current
    val formattedLastSuccess = remember(state.webDavLastSuccessAt, configuration) {
        if (state.webDavLastSuccessAt > 0L) formatWebDavTime(state.webDavLastSuccessAt) else ""
    }
    val status = when {
        state.webDavConflict -> stringResource(R.string.settings_webdav_conflict_message)
        state.webDavLastError.isNotBlank() ->
            stringResource(webDavErrorMessageRes(state.webDavLastError))
        state.webDavLastSuccessAt > 0L ->
            stringResource(R.string.settings_webdav_last_success, formattedLastSuccess)
        else -> stringResource(R.string.settings_webdav_never)
    }

    KomiSettingsSwitchRow(
        title = stringResource(R.string.settings_webdav_auto),
        subtitle = stringResource(R.string.settings_webdav_auto_desc),
        checked = state.webDavAutoSync,
        onCheckedChange = onAutoSyncChange,
        enabled = !running,
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_interval),
        subtitle = stringResource(R.string.settings_webdav_interval_desc),
        trailing = {
            KomiButton(
                onClick = onChangeInterval,
                label = stringResource(
                    R.string.settings_webdav_interval_value,
                    state.webDavIntervalHours,
                ),
                variant = KomiButtonVariant.Text,
                size = KomiButtonSize.Small,
                enabled = !running,
            )
        },
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_sync_now),
        subtitle = when {
            !state.webDavConfigured -> stringResource(R.string.settings_webdav_not_configured)
            state.webDavDirty -> stringResource(R.string.settings_webdav_save_first)
            else -> stringResource(R.string.settings_webdav_sync_now_desc)
        },
        onClick = if (canSyncNow) onSyncNow else null,
        enabled = canSyncNow,
        trailing = if (running) {
            {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
        } else {
            null
        },
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_webdav_status),
        subtitle = status,
        last = !state.webDavConflict,
    )
    if (state.webDavConflict) {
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
