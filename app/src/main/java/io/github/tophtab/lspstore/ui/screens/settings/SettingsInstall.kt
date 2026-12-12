package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiCompactSegmented
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSettingsSwitchRow

@Composable
internal fun DownloadsAndInstallSettingsGroup(
    state: SettingsUiState,
    onPickLocation: () -> Unit,
    onResetLocation: () -> Unit,
    onMaxDownloadsChange: (Int) -> Unit,
    onRetentionChange: (Int) -> Unit,
    onRootInstallChange: (Boolean) -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_install_downloads))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.settings_download_location),
            subtitle = if (state.downloadLocation.isBlank()) {
                stringResource(R.string.settings_download_location_default)
            } else {
                stringResource(
                    R.string.settings_download_location_picked,
                    state.downloadLocationLabel ?: state.downloadLocation,
                )
            },
            onClick = onPickLocation,
            trailing = if (state.downloadLocation.isNotBlank()) {
                {
                    KomiButton(
                        onClick = onResetLocation,
                        label = stringResource(R.string.action_reset),
                        variant = KomiButtonVariant.Text,
                        size = KomiButtonSize.Small,
                    )
                }
            } else {
                null
            },
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_max_downloads),
            trailing = {
                KomiCompactSegmented(
                    segments = (1..DownloadSlots.MAX_LIMIT).map {
                        KomiSegment(it.toString())
                    },
                    selectedIndex = (state.maxConcurrentDownloads - 1)
                        .coerceIn(0, DownloadSlots.MAX_LIMIT - 1),
                    onSelect = { onMaxDownloadsChange(it + 1) },
                )
            },
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_download_retention),
            trailing = {
                KomiCompactSegmented(
                    segments = DownloadRetention.WEEK_OPTIONS.map { weeks ->
                        KomiSegment(
                            when (weeks) {
                                DownloadRetention.FOREVER -> "∞"
                                0 -> "0"
                                else -> stringResource(R.string.settings_retention_weeks, weeks)
                            },
                        )
                    },
                    selectedIndex = DownloadRetention.WEEK_OPTIONS.indexOf(state.downloadRetentionWeeks),
                    onSelect = { onRetentionChange(DownloadRetention.WEEK_OPTIONS[it]) },
                )
            },
        )
        KomiSettingsSwitchRow(
            title = stringResource(R.string.settings_root),
            subtitle = when (state.rootAvailable) {
                true -> stringResource(R.string.settings_root_detected)
                false -> stringResource(R.string.settings_root_unavailable)
                null -> stringResource(R.string.settings_root_desc)
            },
            checked = state.rootInstall,
            onCheckedChange = onRootInstallChange,
            last = true,
        )
    }
}

@Composable
internal fun UpdateSettingsGroup(
    state: SettingsUiState,
    onModeChange: (UpdateMode) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onCustomInterval: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
) {
    val presetIndex = UpdateScheduler.INTERVAL_OPTIONS.indexOf(state.checkIntervalHours)
    val customSelected = presetIndex < 0
    val intervalSegments = buildList {
        UpdateScheduler.INTERVAL_OPTIONS.forEach {
            add(KomiSegment(stringResource(R.string.settings_interval_days, it / 24)))
        }
        add(KomiSegment(stringResource(R.string.settings_interval_custom)))
    }

    KomiSettingsSectionHead(stringResource(R.string.settings_updates_section))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.settings_update_mode),
            subtitle = stringResource(R.string.settings_update_mode_desc),
            trailing = {
                KomiCompactSegmented(
                    segments = UpdateMode.entries.map { mode ->
                        KomiSegment(stringResource(mode.labelRes()))
                    },
                    selectedIndex = UpdateMode.entries.indexOf(state.updateMode),
                    onSelect = { index ->
                        UpdateMode.entries.getOrNull(index)?.let(onModeChange)
                    },
                )
            },
            last = state.updateMode == UpdateMode.OFF,
        )
        if (state.updateMode != UpdateMode.OFF) {
            KomiSettingsRow(
                title = stringResource(R.string.settings_check_interval),
                subtitle = if (customSelected) {
                    stringResource(R.string.settings_check_interval_custom_current, state.checkIntervalHours)
                } else {
                    null
                },
                trailing = {
                    KomiCompactSegmented(
                        segments = intervalSegments,
                        selectedIndex = if (customSelected) intervalSegments.lastIndex else presetIndex,
                        onSelect = { index ->
                            UpdateScheduler.INTERVAL_OPTIONS.getOrNull(index)
                                ?.let(onIntervalChange)
                                ?: onCustomInterval(state.checkIntervalHours)
                        },
                        onLongSelect = { index ->
                            val initial = state.checkIntervalHours.takeIf { customSelected }
                                ?: UpdateScheduler.INTERVAL_OPTIONS.getOrElse(index) { state.checkIntervalHours }
                            onCustomInterval(initial)
                        },
                    )
                },
            )
            KomiSettingsSwitchRow(
                title = stringResource(R.string.settings_wifi_only),
                subtitle = stringResource(R.string.settings_wifi_only_desc),
                checked = state.wifiOnly,
                onCheckedChange = onWifiOnlyChange,
                last = true,
            )
        }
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

private fun UpdateMode.labelRes(): Int = when (this) {
    UpdateMode.OFF -> R.string.settings_update_mode_off
    UpdateMode.NOTIFY -> R.string.settings_update_mode_notify
    UpdateMode.AUTO_ROOT -> R.string.settings_update_mode_auto
}

private fun ExploreMode.labelRes(): Int = when (this) {
    ExploreMode.OFF -> R.string.settings_explore_mode_off
    ExploreMode.REPLACE_REPO -> R.string.settings_explore_mode_replace
    ExploreMode.ADD_TAB -> R.string.settings_explore_mode_add
}
