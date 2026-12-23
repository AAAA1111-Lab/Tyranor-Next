package com.tyranor.next.core.game.model

/** NextMoe sometimes returns several translations in one localized.value, even in work details. */
internal object NextMoeTitles {
    private val separator = Regex("[|｜\\r\\n]+")
    private val spacedSlash = Regex("\\s+[/／]\\s+")
    private val han = Regex("\\p{IsHan}")
    private val kana = Regex("[\\p{IsHiragana}\\p{IsKatakana}]")

    /** The first item is also the automatic choice. Keep normal punctuation in titles. */
    fun options(language: GameTitleLanguage, raw: String, siblings: Collection<String>): List<String> {
        val chinese = language == GameTitleLanguage.SIMPLIFIED || language == GameTitleLanguage.TRADITIONAL
        val parts = separator.split(raw).flatMap { part ->
            val text = part.trim()
            if (!chinese) return@flatMap listOf(text)
            if (spacedSlash.containsMatchIn(text)) return@flatMap spacedSlash.split(text).map(String::trim)
            // A list comma can be a real part of the title. Only split if another language
            // independently identifies an alternative (e.g. Ever17's traditional title).
            val comma = text.split('、').map(String::trim)
            if (comma.size > 1 && comma.any { it in siblings }) return@flatMap comma
            // Some near-identical script variants have no spaces around the slash. Avoid
            // splitting Fate/stay night, episode numbers, or a multi-part work's title.
            val variants = text.split('/', '／').map(String::trim)
            if (variants.size == 2 && variants.all(han::containsMatchIn) &&
                (variants.any { it in siblings } || variants[0].commonSuffixWith(variants[1]).length >= 2)
            ) variants else listOf(text)
        }.filter(String::isNotBlank).distinct()
        if (!chinese || parts.size <= 1) return parts
        // e.g. CLANNAD | 克兰纳德. Prefer a Chinese label over the Latin alias.
        return parts.sortedByDescending { han.containsMatchIn(it) && !kana.containsMatchIn(it) }
    }

    fun prioritize(options: List<String>, preferred: String?): List<String> {
        if (preferred == null || preferred == options.firstOrNull() || preferred !in options) return options
        return listOf(preferred) + (options - preferred)
    }
}
