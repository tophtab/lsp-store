package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSettingsExpandableRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSettingsSwitchRow
import io.github.tophtab.lspstore.ui.design.KomiTextField

@Composable
internal fun StorageSettingsGroup(
    state: SettingsUiState,
    onClearDownloads: () -> Unit,
    onClearIndexCache: () -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_storage))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(
                R.string.settings_downloaded,
                formatByteSize(state.downloadsSize, emptyValue = "0 MB"),
            ),
            subtitle = stringResource(R.string.settings_clear_apks),
            trailing = {
                KomiButton(
                    onClick = onClearDownloads,
                    label = stringResource(R.string.action_clear),
                    variant = KomiButtonVariant.Text,
                    size = KomiButtonSize.Small,
                )
            },
        )
        KomiSettingsRow(
            title = stringResource(R.string.diagnostics_index_cache) + ": " +
                formatByteSize(state.indexCacheSize, emptyValue = "0 MB"),
            subtitle = stringResource(R.string.settings_clear_index),
            trailing = {
                KomiButton(
                    onClick = onClearIndexCache,
                    label = stringResource(R.string.action_clear),
                    variant = KomiButtonVariant.Text,
                    size = KomiButtonSize.Small,
                )
            },
            last = true,
        )
    }
}

@Composable
internal fun BackupSettingsGroup(
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_backup))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.backup_export),
            subtitle = stringResource(R.string.backup_export_desc),
            onClick = onExport,
        )
        KomiSettingsRow(
            title = stringResource(R.string.backup_import),
            subtitle = stringResource(R.string.backup_import_desc),
            onClick = onImport,
            last = true,
        )
    }
}

@Composable
internal fun WebDavSettingsGroup(
    state: SettingsUiState,
    expanded: Boolean,
    onToggle: () -> Unit,
    onServerUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSaveConnection: () -> Unit,
    onAutoSyncChange: (Boolean) -> Unit,
    onChangeInterval: () -> Unit,
    onSyncNow: () -> Unit,
    onUseDevice: () -> Unit,
    onUseCloud: () -> Unit,
) {
    val running = state.webDavRunning
    val canSyncNow = !running && state.webDavConfigured && !state.webDavDirty
    val status = when {
        state.webDavConflict -> stringResource(R.string.settings_webdav_conflict_message)
        state.webDavLastError.isNotBlank() ->
            stringResource(webDavErrorMessageRes(state.webDavLastError))
        state.webDavLastSuccessAt > 0L ->
            stringResource(R.string.settings_webdav_last_success, formatWebDavTime(state.webDavLastSuccessAt))
        else -> stringResource(R.string.settings_webdav_never)
    }

    KomiSettingsSectionHead(stringResource(R.string.settings_webdav))
    KomiSettingsGroup {
        KomiSettingsExpandableRow(
            title = stringResource(R.string.settings_webdav_connection),
            subtitle = state.webDavStoredServerUrl.ifBlank {
                stringResource(R.string.settings_webdav_connection_desc)
            },
            expanded = expanded,
            onToggle = onToggle,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KomiTextField(
                    value = state.webDavServerUrl,
                    onValueChange = onServerUrlChange,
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
                    label = stringResource(R.string.settings_webdav_username),
                    modifier = Modifier.fillMaxWidth(),
                )
                KomiTextField(
                    value = state.webDavPassword,
                    onValueChange = onPasswordChange,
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
                    enabled = !running,
                    fullWidth = true,
                )
            }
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
}

private fun formatWebDavTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

@Composable
internal fun AdvancedSettingsGroup(
    onOpenMirrors: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_advanced))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.mirror_title),
            onClick = onOpenMirrors,
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_about),
            onClick = onOpenAbout,
            last = true,
        )
    }
}
