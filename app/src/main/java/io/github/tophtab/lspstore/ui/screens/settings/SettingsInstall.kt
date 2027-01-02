package io.github.tophtab.lspstore.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.ShizukuStatus
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRRORS
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_AUTO
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_CUSTOM
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DEFAULT
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DIRECT
import io.github.tophtab.lspstore.data.remote.customMirrorHostLabel
import io.github.tophtab.lspstore.data.remote.resolveEffectiveDownloadMirrorId
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.InstallMode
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
import kotlin.math.abs

@Composable
internal fun DownloadsAndInstallSettingsGroup(
    state: SettingsUiState,
    onOpenDownloadMirrors: () -> Unit,
    onPickLocation: () -> Unit,
    onResetLocation: () -> Unit,
    onMaxDownloadsChange: (Int) -> Unit,
    onRetentionChange: (Int) -> Unit,
    onInstallModeChange: (InstallMode) -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_install_downloads))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.download_mirror_title),
            subtitle = downloadMirrorLabel(state.downloadMirror, state.customDownloadMirror),
            onClick = onOpenDownloadMirrors,
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_download_location),
            subtitle =
                if (state.downloadLocation.isBlank()) {
                    stringResource(R.string.settings_download_location_default)
                } else {
                    stringResource(
                        R.string.settings_download_location_picked,
                        state.downloadLocationLabel ?: state.downloadLocation,
                    )
                },
            onClick = onPickLocation,
            trailing =
                if (state.downloadLocation.isNotBlank()) {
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
                    segments =
                        (1..DownloadSlots.MAX_LIMIT).map {
                            KomiSegment(it.toString())
                        },
                    selectedIndex =
                        (state.maxConcurrentDownloads - 1)
                            .coerceIn(0, DownloadSlots.MAX_LIMIT - 1),
                    onSelect = { onMaxDownloadsChange(it + 1) },
                )
            },
        )
        KomiSettingsRow(
            title = stringResource(R.string.settings_download_retention),
            trailing = {
                KomiCompactSegmented(
                    segments =
                        DownloadRetention.WEEK_OPTIONS.map { weeks ->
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
        KomiSettingsRow(
            title = stringResource(R.string.settings_install_mode),
            subtitle =
                when (state.installMode) {
                    InstallMode.SYSTEM -> {
                        stringResource(R.string.settings_install_mode_system_desc)
                    }

                    InstallMode.SHIZUKU -> {
                        when (state.shizukuStatus) {
                            ShizukuStatus.NOT_RUNNING -> stringResource(R.string.settings_shizuku_not_running_msg)
                            ShizukuStatus.PERMISSION_REQUIRED -> stringResource(R.string.settings_shizuku_denied_msg)
                            ShizukuStatus.AVAILABLE, null -> stringResource(R.string.settings_install_mode_shizuku_desc)
                        }
                    }

                    InstallMode.ROOT -> {
                        when (state.rootAvailable) {
                            true -> stringResource(R.string.settings_root_detected)
                            false -> stringResource(R.string.settings_root_unavailable)
                            null -> stringResource(R.string.settings_root_desc)
                        }
                    }
                },
            trailing = {
                KomiCompactSegmented(
                    segments =
                        InstallMode.entries.map { mode ->
                            KomiSegment(stringResource(mode.labelRes()))
                        },
                    selectedIndex = InstallMode.entries.indexOf(state.installMode),
                    onSelect = { index ->
                        InstallMode.entries.getOrNull(index)?.let(onInstallModeChange)
                    },
                )
            },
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
    val customIndex =
        if (customSelected) {
            UpdateScheduler.INTERVAL_OPTIONS.indices.minBy { index ->
                abs(UpdateScheduler.INTERVAL_OPTIONS[index] - state.checkIntervalHours)
            }
        } else {
            -1
        }
    val intervalSegments =
        UpdateScheduler.INTERVAL_OPTIONS.mapIndexed { index, hours ->
            if (index == customIndex) {
                KomiSegment(stringResource(R.string.settings_interval_hours, state.checkIntervalHours))
            } else {
                KomiSegment(stringResource(R.string.settings_interval_days, hours / 24))
            }
        }

    KomiSettingsSectionHead(stringResource(R.string.settings_updates_section))
    KomiSettingsGroup {
        KomiSettingsRow(
            title = stringResource(R.string.settings_update_mode),
            subtitle = stringResource(R.string.settings_update_mode_desc),
            trailing = {
                KomiCompactSegmented(
                    segments =
                        UpdateMode.entries.map { mode ->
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
                subtitle = stringResource(R.string.settings_check_interval_long_press),
                trailing = {
                    KomiCompactSegmented(
                        segments = intervalSegments,
                        selectedIndex = if (customSelected) customIndex else presetIndex,
                        onSelect = { index ->
                            UpdateScheduler.INTERVAL_OPTIONS
                                .getOrNull(index)
                                ?.let(onIntervalChange)
                        },
                        onLongSelect = { index ->
                            val initial =
                                state.checkIntervalHours.takeIf { index == customIndex }
                                    ?: UpdateScheduler.INTERVAL_OPTIONS.getOrElse(index) { state.checkIntervalHours }
                            onCustomInterval(initial)
                        },
                        onLongClickLabel = stringResource(R.string.settings_check_interval_customize),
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
            trailing = {
                KomiCompactSegmented(
                    segments =
                        ExploreMode.entries.map { mode ->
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
                        segments =
                            ExploreCooldown.OPTIONS.map { days ->
                                KomiSegment(stringResource(R.string.settings_interval_days, days))
                            },
                        selectedIndex = ExploreCooldown.OPTIONS.indexOf(exploreCooldownDays),
                        onSelect = { index ->
                            ExploreCooldown.OPTIONS
                                .getOrNull(index)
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
private fun downloadMirrorLabel(
    selectedId: String,
    customTemplate: String,
): String =
    when (val effectiveId = resolveEffectiveDownloadMirrorId(selectedId, customTemplate)) {
        DOWNLOAD_MIRROR_DEFAULT -> {
            stringResource(R.string.download_mirror_default)
        }

        DOWNLOAD_MIRROR_DIRECT -> {
            stringResource(R.string.download_mirror_direct)
        }

        DOWNLOAD_MIRROR_AUTO -> {
            stringResource(R.string.download_mirror_auto)
        }

        DOWNLOAD_MIRROR_CUSTOM -> {
            customMirrorHostLabel(customTemplate)
                ?: stringResource(R.string.download_mirror_custom)
        }

        else -> {
            DOWNLOAD_MIRRORS.firstOrNull { it.id == effectiveId }?.name
                ?: stringResource(R.string.download_mirror_default)
        }
    }

private fun InstallMode.labelRes(): Int =
    when (this) {
        InstallMode.SYSTEM -> R.string.settings_install_mode_system
        InstallMode.SHIZUKU -> R.string.settings_install_mode_shizuku
        InstallMode.ROOT -> R.string.settings_install_mode_root
    }

private fun UpdateMode.labelRes(): Int =
    when (this) {
        UpdateMode.OFF -> R.string.settings_update_mode_off
        UpdateMode.NOTIFY -> R.string.settings_update_mode_notify
        UpdateMode.AUTO_ROOT -> R.string.settings_update_mode_auto
    }

private fun ExploreMode.labelRes(): Int =
    when (this) {
        ExploreMode.OFF -> R.string.settings_explore_mode_off
        ExploreMode.REPLACE_REPO -> R.string.settings_explore_mode_replace
        ExploreMode.ADD_TAB -> R.string.settings_explore_mode_add
    }
