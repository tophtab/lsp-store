package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.install.AndroidUserProfile
import io.github.tophtab.lspstore.data.install.resolveInstallTargetUsers
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

@Composable
internal fun CustomIntervalDialog(
    initialHours: Int,
    parseHours: (String) -> Int?,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.settings_check_interval_custom_title),
    description: String? = stringResource(R.string.settings_check_interval_custom_desc),
    hourLabel: String = stringResource(R.string.settings_check_interval_hours_label),
    invalidMessage: String = stringResource(R.string.settings_check_interval_custom_invalid),
    maxDigits: Int = 3,
) {
    var input by rememberSaveable(initialHours) { mutableStateOf(initialHours.toString()) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    fun submit() {
        val hours = parseHours(input)
        if (hours == null) {
            invalid = true
        } else {
            onConfirm(hours)
        }
    }
    KomiDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmLabel = stringResource(R.string.action_save),
        onConfirm = ::submit,
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            description?.let {
                KomiText(
                    text = it,
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            KomiTextField(
                value = input,
                onValueChange = { value ->
                    input = value.filter(Char::isDigit).take(maxDigits)
                    invalid = false
                },
                label = hourLabel,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (invalid) {
                KomiText(
                    text = invalidMessage,
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
internal fun LibraryImportDialog(
    backup: LibraryBackup,
    onApply: (LibraryRestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.backup_import_title),
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KomiText(
                text = stringResource(
                    R.string.backup_import_summary,
                    pluralStringResource(R.plurals.backup_favourites_count, backup.favourites.size, backup.favourites.size),
                    pluralStringResource(R.plurals.backup_ignored_modules_count, backup.ignoredModules.size, backup.ignoredModules.size),
                    pluralStringResource(R.plurals.backup_skipped_versions_count, backup.skippedUpdates.size, backup.skippedUpdates.size),
                ),
                role = KomiTextRole.Body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            KomiText(
                text = stringResource(R.string.backup_import_note),
                role = KomiTextRole.Label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            KomiButton(
                onClick = { onApply(LibraryRestoreMode.MERGE) },
                label = stringResource(R.string.backup_import_merge),
                fullWidth = true,
            )
            KomiButton(
                onClick = { onApply(LibraryRestoreMode.REPLACE) },
                label = stringResource(R.string.backup_import_replace),
                variant = KomiButtonVariant.Destructive,
                fullWidth = true,
            )
        }
    }
}

@Composable
internal fun HideLauncherIconDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_hide_icon_confirm_title),
        confirmLabel = stringResource(R.string.settings_hide_icon_confirm_action),
        onConfirm = onConfirm,
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        KomiText(
            text = stringResource(R.string.settings_hide_icon_confirm_message),
            role = KomiTextRole.Body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
        )
    }
}

@Composable
internal fun InstallUsersDialog(
    availableUsers: List<AndroidUserProfile>,
    selectedUserIds: Set<Int>,
    currentUserId: Int,
    loading: Boolean,
    onConfirm: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialSelected = resolveInstallTargetUsers(selectedUserIds, currentUserId)
    var selected by rememberSaveable(initialSelected) { mutableStateOf(initialSelected) }
    var invalid by rememberSaveable { mutableStateOf(false) }

    // Ensure every currently selected ID and the calling user appear in the list even if detection fell back.
    val profiles = buildList {
        val byId = availableUsers.associateBy { it.id }
        val allIds = (byId.keys + selected + currentUserId).sorted()
        for (id in allIds) {
            add(byId[id] ?: AndroidUserProfile(id = id, name = "", running = id == currentUserId))
        }
    }

    fun toggle(id: Int) {
        invalid = false
        selected = if (id in selected) selected - id else (selected + id).sorted()
    }

    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_install_users),
        confirmLabel = stringResource(R.string.action_save),
        onConfirm = {
            if (selected.isEmpty()) {
                invalid = true
            } else {
                onConfirm(selected.toSet())
            }
        },
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KomiText(
                text = stringResource(R.string.settings_install_users_desc),
                role = KomiTextRole.Body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            if (loading && availableUsers.isEmpty()) {
                KomiText(
                    text = stringResource(R.string.settings_install_users_loading),
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                profiles.forEach { profile ->
                    val checked = profile.id in selected
                    val displayName = profile.name.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.settings_install_user_fallback, profile.id)
                    val label = if (profile.id == currentUserId) {
                        stringResource(R.string.settings_install_user_entry_current, displayName, profile.id)
                    } else {
                        stringResource(R.string.settings_install_user_entry, displayName, profile.id)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { toggle(profile.id) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { toggle(profile.id) },
                        )
                        KomiText(
                            text = label,
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
            if (invalid) {
                KomiText(
                    text = stringResource(R.string.settings_install_users_empty),
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                )
            }
        }
    }
}
