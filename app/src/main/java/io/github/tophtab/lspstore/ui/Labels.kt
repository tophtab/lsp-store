package io.github.tophtab.lspstore.ui

import androidx.annotation.StringRes
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationProvider

@StringRes
fun ThemeMode.labelRes(): Int =
    when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }

@StringRes
fun ThemePalette.labelRes(): Int =
    when (this) {
        ThemePalette.TEAL -> R.string.palette_teal
        ThemePalette.COBALT -> R.string.palette_cobalt
        ThemePalette.MONOCHROME -> R.string.palette_monochrome
        ThemePalette.STARRY -> R.string.settings_starry_theme
    }

@StringRes
fun TranslationProvider.labelRes(): Int =
    when (this) {
        TranslationProvider.GOOGLE -> R.string.translation_google
        TranslationProvider.LIBRE_TRANSLATE -> R.string.translation_libre
        TranslationProvider.DEEPL -> R.string.translation_deepl
        TranslationProvider.MICROSOFT -> R.string.translation_microsoft
    }
