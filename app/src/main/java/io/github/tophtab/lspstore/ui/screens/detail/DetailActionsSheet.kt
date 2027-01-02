@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.components.ActionSheetRow
import io.github.tophtab.lspstore.ui.design.Block
import io.github.tophtab.lspstore.ui.design.Restore

@Composable
internal fun DetailActionsSheet(
    state: ModuleDetailUiState,
    onDismiss: () -> Unit,
    onShare: (() -> Unit)?,
    onSetModuleIgnored: (Boolean) -> Unit,
    onUninstall: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
        ) {
            if (state.hiddenByKeywords.isNotEmpty()) {
                ActionSheetRow(
                    icon = Icons.Filled.Block,
                    label =
                        stringResource(
                            R.string.detail_hidden_by_keyword,
                            state.hiddenByKeywords.joinToString(", "),
                        ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            if (onShare != null) {
                ActionSheetRow(
                    icon = Icons.Filled.Share,
                    label = stringResource(R.string.detail_share_module),
                    onClick = {
                        onDismiss()
                        onShare()
                    },
                )
            }
            ActionSheetRow(
                icon = if (state.isModuleIgnored) Icons.Filled.Restore else Icons.Filled.Block,
                label =
                    stringResource(
                        if (state.isModuleIgnored) {
                            R.string.detail_unignore_module
                        } else {
                            R.string.detail_ignore_module
                        },
                    ),
                onClick = {
                    onDismiss()
                    onSetModuleIgnored(!state.isModuleIgnored)
                },
            )
            state.installed?.let {
                ActionSheetRow(
                    icon = Icons.Filled.Delete,
                    label = stringResource(R.string.detail_uninstall),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        onDismiss()
                        onUninstall()
                    },
                )
            }
        }
    }
}
