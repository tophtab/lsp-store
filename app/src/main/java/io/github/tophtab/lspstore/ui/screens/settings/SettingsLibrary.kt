package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiCompactSegmented
import io.github.tophtab.lspstore.ui.design.KomiSegment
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
    state: SettingsUiState,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onOpenWebDav: () -> Unit,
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
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_webdav),
            subtitle = state.webDavStoredServerUrl.ifBlank {
                stringResource(R.string.settings_webdav_connection_desc)
            },
            onClick = onOpenWebDav,
            last = true,
        )
    }
}

@Composable
internal fun AiSettingsGroup(onOpenAiSettings: () -> Unit) {
    val aiReady = io.github.tophtab.lspstore.ui.LocalAppContainer.current.aiConfig.load().ready
    KomiSettingsSectionHead(stringResource(R.string.ai_section))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.ai_title),
            subtitle = stringResource(if (aiReady) R.string.ai_ready else R.string.ai_not_ready),
            onClick = onOpenAiSettings,
            last = true,
        )
    }
}

@Composable
internal fun ExploreSettingsGroup(
    exploreMode: ExploreMode,
    exploreCooldownDays: Int,
    onExploreModeChange: (ExploreMode) -> Unit,
    onExploreCooldownDaysChange: (Int) -> Unit,
    onResetExploreSeen: () -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.explore_title))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.settings_explore_mode),
            subtitle = stringResource(R.string.settings_explore_mode_desc),
            trailing = {
                KomiCompactSegmented(
                    segments = ExploreMode.entries.map { mode ->
                        KomiSegment(stringResource(mode.labelRes()))
                    },
                    selectedIndex = ExploreMode.entries.indexOf(exploreMode),
                    onSelect = { index ->
                        ExploreMode.entries.getOrNull(index)?.let(onExploreModeChange)
                    },
                )
            },
            last = exploreMode == ExploreMode.OFF,
        )
        if (exploreMode != ExploreMode.OFF) {
            KomiSettingsRow(
                title = stringResource(R.string.explore_cooldown_label),
                subtitle = stringResource(R.string.explore_cooldown_desc),
                trailing = {
                    KomiCompactSegmented(
                        segments = ExploreCooldown.OPTIONS.map { days ->
                            KomiSegment(stringResource(R.string.settings_interval_days, days))
                        },
                        selectedIndex = ExploreCooldown.OPTIONS.indexOf(exploreCooldownDays),
                        onSelect = { index ->
                            ExploreCooldown.OPTIONS.getOrNull(index)
                                ?.let(onExploreCooldownDaysChange)
                        },
                    )
                },
            )
            KomiSettingsRow(
                title = stringResource(R.string.explore_reset_seen),
                subtitle = stringResource(R.string.explore_reset_seen_desc),
                trailing = {
                    KomiButton(
                        onClick = onResetExploreSeen,
                        label = stringResource(R.string.action_clear),
                        variant = KomiButtonVariant.Text,
                        size = KomiButtonSize.Small,
                    )
                },
                last = true,
            )
        }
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

private fun ExploreMode.labelRes(): Int = when (this) {
    ExploreMode.OFF -> R.string.settings_explore_mode_off
    ExploreMode.REPLACE_REPO -> R.string.settings_explore_mode_replace
    ExploreMode.ADD_TAB -> R.string.settings_explore_mode_add
}
