package io.github.tophtab.lspstore.domain.model

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
enum class TranslationProvider {
    GOOGLE,
    LIBRE_TRANSLATE,
    DEEPL,
    MICROSOFT,
}

@Serializable
data class TranslationSettings(
    val provider: TranslationProvider = TranslationProvider.GOOGLE,
    /**
     * Translate a module description automatically when its page opens. The
     * target is always the app language, so there is no target setting.
     */
    val autoTranslate: Boolean = false,
    val deeplKey: String = "",
    val libreUrl: String = "",
    val libreKey: String = "",
    val microsoftKey: String = "",
    val microsoftRegion: String = "",
) {
    /** Blank falls back to the built-in HTTPS default; custom URLs must use HTTPS. */
    val hasValidLibreUrl: Boolean
        get() = libreUrl.isBlank() || libreUrl.trim().toHttpUrlOrNull()?.isHttps == true

    val isConfigured: Boolean
        get() =
            when (provider) {
                TranslationProvider.GOOGLE -> true
                TranslationProvider.LIBRE_TRANSLATE -> hasValidLibreUrl
                TranslationProvider.DEEPL -> deeplKey.isNotBlank()
                TranslationProvider.MICROSOFT -> microsoftKey.isNotBlank()
            }
}
