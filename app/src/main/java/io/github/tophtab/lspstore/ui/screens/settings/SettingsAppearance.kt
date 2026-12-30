@file:OptIn(ExperimentalLayoutApi::class)

package io.github.tophtab.lspstore.ui.screens.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.ui.design.KomiCompactSegmented
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSettingsSwitchRow
import io.github.tophtab.lspstore.ui.labelRes
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import io.github.tophtab.lspstore.ui.theme.paletteSwatchBrush
import io.github.tophtab.lspstore.ui.theme.paletteSwatchCheckColor

private val ThemeModeOrder = listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM)

/**
 * Pure availability rules for appearance settings.
 *
 * Starry sky lives directly inside [ThemePalette] as a palette choice. While it
 * is active (and not overridden by Dynamic Color), Theme mode and AMOLED are
 * disabled because Starry is always a dark glass theme; the palette picker and
 * Dynamic Color toggle remain interactive so the user is never deadlocked.
 */
data class AppearanceCapabilities(
    val starryActive: Boolean,
    val themeModeEnabled: Boolean,
    val amoledEnabled: Boolean,
    val dynamicColorVisible: Boolean,
)

fun appearanceCapabilities(
    palette: ThemePalette,
    themeMode: ThemeMode,
    dynamicColor: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): AppearanceCapabilities {
    val dynamicSupported = sdkInt >= Build.VERSION_CODES.S
    val dynamicActive = dynamicSupported && dynamicColor
    val starryActive = !dynamicActive && palette == ThemePalette.STARRY
    return AppearanceCapabilities(
        starryActive = starryActive,
        themeModeEnabled = !starryActive,
        amoledEnabled = !starryActive && themeMode != ThemeMode.LIGHT,
        dynamicColorVisible = dynamicSupported,
    )
}

@Composable
internal fun AppearanceSettingsRows(
    themeMode: ThemeMode,
    themePalette: ThemePalette,
    amoled: Boolean,
    dynamicColor: Boolean,
    onThemeModeChange: (ThemeMode) -> Unit,
    onPaletteChange: (ThemePalette) -> Unit,
    onAmoledChange: (Boolean) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    showStarryDescription: Boolean,
    endsGroup: Boolean,
) {
    val caps =
        appearanceCapabilities(
            palette = themePalette,
            themeMode = themeMode,
            dynamicColor = dynamicColor,
        )
    val starryOverrideHint = stringResource(R.string.settings_appearance_starry_active)

    KomiSettingsRow(
        title = stringResource(R.string.settings_theme),
        subtitle = if (!caps.themeModeEnabled) starryOverrideHint else null,
        enabled = caps.themeModeEnabled,
        trailing = {
            KomiCompactSegmented(
                segments = ThemeModeOrder.map { KomiSegment(stringResource(it.labelRes())) },
                selectedIndex = ThemeModeOrder.indexOf(themeMode),
                onSelect = { onThemeModeChange(ThemeModeOrder[it]) },
                enabled = caps.themeModeEnabled,
            )
        },
    )
    KomiSettingsRow(
        title = stringResource(R.string.settings_palette),
        subtitle =
            when {
                dynamicColor && caps.dynamicColorVisible -> {
                    stringResource(R.string.settings_dynamic)
                }

                caps.starryActive && showStarryDescription -> {
                    stringResource(R.string.settings_starry_theme) + " · " +
                        stringResource(R.string.settings_starry_theme_desc)
                }

                caps.starryActive -> {
                    stringResource(R.string.settings_starry_theme)
                }

                else -> {
                    stringResource(themePalette.labelRes())
                }
            },
        trailing = {
            PaletteSwatchPicker(
                selected = if (dynamicColor && caps.dynamicColorVisible) null else themePalette,
                onSelect = onPaletteChange,
            )
        },
    )
    KomiSettingsSwitchRow(
        title = stringResource(R.string.settings_amoled),
        subtitle =
            when {
                caps.starryActive -> starryOverrideHint
                themeMode == ThemeMode.LIGHT -> stringResource(R.string.settings_amoled_light_hint)
                else -> stringResource(R.string.settings_amoled_desc)
            },
        checked = amoled,
        onCheckedChange = onAmoledChange,
        enabled = caps.amoledEnabled,
        last = endsGroup && !caps.dynamicColorVisible,
    )
    if (caps.dynamicColorVisible) {
        KomiSettingsSwitchRow(
            title = stringResource(R.string.settings_dynamic),
            subtitle = stringResource(R.string.settings_dynamic_desc),
            checked = dynamicColor,
            onCheckedChange = onDynamicColorChange,
            last = endsGroup,
        )
    }
}

@Composable
internal fun AppearanceSettingsGroup(
    state: SettingsUiState,
    onThemeModeChange: (ThemeMode) -> Unit,
    onPaletteChange: (ThemePalette) -> Unit,
    onAmoledChange: (Boolean) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onHideIconChange: (Boolean) -> Unit,
) {
    KomiSettingsSectionHead(stringResource(R.string.settings_appearance))
    KomiSettingsGroup {
        AppearanceSettingsRows(
            themeMode = state.themeMode,
            themePalette = state.themePalette,
            amoled = state.amoled,
            dynamicColor = state.dynamicColor,
            onThemeModeChange = onThemeModeChange,
            onPaletteChange = onPaletteChange,
            onAmoledChange = onAmoledChange,
            onDynamicColorChange = onDynamicColorChange,
            showStarryDescription = true,
            endsGroup = false,
        )
        KomiSettingsSwitchRow(
            title = stringResource(R.string.settings_hide_icon),
            subtitle = stringResource(R.string.settings_hide_icon_desc),
            checked = state.hideLauncherIcon,
            onCheckedChange = onHideIconChange,
            last = true,
        )
    }
}

@Composable
internal fun PaletteSwatchPicker(
    selected: ThemePalette?,
    onSelect: (ThemePalette) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalIsDarkTheme.current
    val ringColor = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow

    FlowRow(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        ThemePalette.entries.forEach { palette ->
            val isSelected = palette == selected
            val brush = paletteSwatchBrush(palette, dark = isDark)
            val label = stringResource(palette.labelRes())
            val checkColor = paletteSwatchCheckColor(palette, dark = isDark)

            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelect(palette) },
                        ).semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .then(
                                if (isSelected) {
                                    Modifier.border(2.dp, ringColor, CircleShape)
                                } else {
                                    Modifier
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(brush)
                                .border(1.dp, surfaceColor.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = checkColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
