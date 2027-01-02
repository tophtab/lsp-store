package io.github.tophtab.lspstore.data.translation

import java.util.Locale

/**
 * Local, network-free language detection for the auto-translate decision.
 *
 * Mirrors komi's `ReadmeLocalizationHelper`: the first 1000 characters decide,
 * non-Latin scripts are recognised by their code-point share with a 15%
 * threshold, Latin text by English stopwords. [detect] returns `null` when the
 * sample identifies nothing, and callers treat that as "translate it": an
 * unknown language is never assumed to be the target language.
 */
internal object ContentLanguage {
    private const val SAMPLE_CHARS = 1000

    /**
     * Enough HTML for roughly [SAMPLE_CHARS] characters of text. The README
     * arrives as HTML, and literal tags would otherwise count as Latin text.
     */
    private const val HTML_SAMPLE_CHARS = 6_000

    private const val SCRIPT_SHARE = 0.15
    private const val MIN_ENGLISH_INDICATORS = 4

    private val tags = Regex("<[^>]*>")

    private val englishIndicatorRegex =
        Regex(
            "\\b(?:the|and|for|with|this|that|from|are|was|have|has|will|you|can|use|install)\\b",
            RegexOption.IGNORE_CASE,
        )

    /** Base language code (`zh`, `ja`, `en`, ...) of [text], or null when unknown. */
    fun detect(text: String): String? {
        val sample = text.take(SAMPLE_CHARS)
        if (sample.isBlank()) return null

        val threshold = sample.length * SCRIPT_SHARE
        var han = 0
        var kana = 0
        var hangul = 0
        var arabic = 0
        var cyrillic = 0
        for (ch in sample) {
            when (ch) {
                in '\u4e00'..'\u9fff' -> han++
                in '\u3040'..'\u309f', in '\u30a0'..'\u30ff' -> kana++
                in '\uac00'..'\ud7af' -> hangul++
                in '\u0600'..'\u06ff' -> arabic++
                in 'а'..'я', in 'А'..'Я', 'ё', 'Ё' -> cyrillic++
            }
        }

        return when {
            // Check Kana before Han so kanji-heavy Japanese READMEs are not misclassified as zh.
            kana > threshold || (kana >= 2 && han + kana > threshold && kana * 20 >= han + kana) -> "ja"

            han > threshold -> "zh"

            hangul > threshold -> "ko"

            arabic > threshold -> "ar"

            cyrillic > threshold -> "ru"

            hasEnoughEnglishIndicators(sample) -> "en"

            else -> null
        }
    }

    private fun hasEnoughEnglishIndicators(sample: String): Boolean {
        val seen = HashSet<String>(MIN_ENGLISH_INDICATORS * 2)
        for (match in englishIndicatorRegex.findAll(sample)) {
            if (seen.add(match.value.lowercase(Locale.ROOT)) && seen.size >= MIN_ENGLISH_INDICATORS) {
                return true
            }
        }
        return false
    }

    /** True when [text] is already in [language]; unknown content never matches. */
    fun isLanguage(
        text: String,
        language: String,
    ): Boolean = detect(text)?.equals(language, ignoreCase = true) == true

    /**
     * True when at least one block is clearly not in [language]. Blank blocks
     * are ignored, so a page whose remaining blocks all match stays untranslated;
     * unknown text counts as needing translation.
     */
    fun needsTranslation(
        language: String,
        vararg texts: String?,
    ): Boolean = texts.any { text -> !text.isNullOrBlank() && !isLanguage(text, language) }

    /** Plain text of [html] for detection: tags are dropped, entities are left alone. */
    fun fromHtml(html: String): String = html.take(HTML_SAMPLE_CHARS).replace(tags, " ")
}
