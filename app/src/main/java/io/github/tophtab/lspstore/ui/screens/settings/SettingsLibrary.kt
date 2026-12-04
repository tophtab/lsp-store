package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead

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

@Composable
internal fun StarryToolsGroup(
    onOpenCrashDoctor: () -> Unit,
    onOpenPopular: () -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val aiReady = io.github.tophtab.lspstore.ui.LocalAppContainer.current.aiConfig.load().ready
    KomiSettingsSectionHead(stringResource(R.string.settings_starry_tools))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.doctor_title),
            subtitle = stringResource(R.string.doctor_entry_desc),
            onClick = onOpenCrashDoctor,
        )
        KomiSettingsRow(
            title = stringResource(R.string.popular_title),
            subtitle = stringResource(R.string.popular_entry_desc),
            onClick = onOpenPopular,
        )
        KomiSettingsRow(
            title = "AI 设置",
            subtitle = if (aiReady) "DeepSeek 已配置：模块页可用 AI 解释和分析" else "未配置：填 DeepSeek Key 后模块页可用 AI 解释和分析",
            onClick = onOpenAiSettings,
            last = true,
        )
    }
}
