package io.github.tophtab.lspstore.domain.model

import kotlinx.serialization.Serializable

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
    val isConfigured: Boolean
        get() = when (provider) {
            TranslationProvider.GOOGLE -> true
            TranslationProvider.LIBRE_TRANSLATE -> true
            TranslationProvider.DEEPL -> deeplKey.isNotBlank()
            TranslationProvider.MICROSOFT -> microsoftKey.isNotBlank()
        }
}
