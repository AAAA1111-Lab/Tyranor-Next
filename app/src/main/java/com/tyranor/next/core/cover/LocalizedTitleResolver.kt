package com.tyranor.next.core.cover

import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.NextMoeTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.net.optNonBlankString
import com.tyranor.next.core.settings.AppSettingsStore
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

typealias TitleNames = Map<GameTitleLanguage, String>

internal object LocalizedTitleResolver {
    private val kana = Regex("[\\p{IsHiragana}\\p{IsKatakana}]")
    private val han = Regex("\\p{IsHan}")

    private fun language(code: String?) = when (code) {
        "zh", "zh-Hans", "zh-CN" -> GameTitleLanguage.SIMPLIFIED
        "zh-Hant", "zh-TW" -> GameTitleLanguage.TRADITIONAL
        "ja" -> GameTitleLanguage.JAPANESE
        "en" -> GameTitleLanguage.ENGLISH
        else -> null
    }

    fun vndb(titles: JSONArray?): TitleNames = buildMap {
        val priority = mutableMapOf<GameTitleLanguage, Int>()
        fun offer(lang: GameTitleLanguage, value: String?, score: Int) {
            if (value != null && score > (priority[lang] ?: -1)) {
                put(lang, value.trim())
                priority[lang] = score
            }
        }
        for (i in 0 until (titles?.length() ?: 0)) {
            val t = titles?.optJSONObject(i) ?: continue
            val lang = language(t.optNonBlankString("lang")) ?: continue
            val score = (if (t.optBoolean("official")) 2 else 0) + (if (t.optBoolean("main")) 1 else 0)
            offer(lang, t.optNonBlankString("title"), score)
            if (lang == GameTitleLanguage.JAPANESE) offer(GameTitleLanguage.LATIN, t.optNonBlankString("latin"), score)
        }
    }

    fun nextMoe(work: JSONObject): TitleNames = buildMap {
        val localized = work.optJSONObject("localized")
        for (lang in GameTitleLanguage.translations) {
            val entry = localized?.optJSONObject(lang.code) ?: continue
            if (!entry.optBoolean("is_machine")) entry.optNonBlankString("value")?.let { put(lang, it) }
        }
        val source = language(work.optNonBlankString("olang"))
        val original = work.optNonBlankString("display_name")
        if (source != null && original != null) {
            // display_name and localized may each contribute titles in the original language.
            val localizedName = get(source)
            val combined = if (localizedName == null || localizedName == original) original else {
                val originals = NextMoeTitles.options(source, original, values)
                val translated = NextMoeTitles.options(source, localizedName, values)
                (originals + translated).distinct().joinToString(" | ")
            }
            if (combined.isNotBlank()) put(source, combined)
        }
        if (source == GameTitleLanguage.JAPANESE || (source == null && kana.containsMatchIn(original.orEmpty()))) {
            work.optNonBlankString("latin")?.let { put(GameTitleLanguage.LATIN, it) }
        }
    }

    fun bangumi(name: String, chinese: String): TitleNames = buildMap {
        if (chinese.isNotBlank()) put(GameTitleLanguage.SIMPLIFIED, chinese)
        if (kana.containsMatchIn(name)) put(GameTitleLanguage.JAPANESE, name)
    }

    fun hikari(data: JSONObject): TitleNames = buildMap {
        val original = data.optNonBlankString("origin_title")
        val origin = language(data.optNonBlankString("origin_lang"))
        if (origin != null && original != null) put(origin, original)
        data.optNonBlankString("en_title")?.let { put(GameTitleLanguage.ENGLISH, it) }
        val translated = data.optNonBlankString("trans_title")
        if (translated != null && translated != original && isChineseTranslation(translated, original)) {
            put(GameTitleLanguage.SIMPLIFIED, translated)
        }
    }

    // Han alone is not proof; for unlabelled translations require a distinct Japanese original.
    private fun isChineseTranslation(text: String, original: String?) =
        kana.containsMatchIn(original.orEmpty()) && !kana.containsMatchIn(text) && han.containsMatchIn(text)

    fun steam(text: String, lang: GameTitleLanguage, original: String?): TitleNames {
        val valid = when (lang) {
            GameTitleLanguage.JAPANESE -> kana.containsMatchIn(text)
            GameTitleLanguage.TRADITIONAL, GameTitleLanguage.SIMPLIFIED -> isChineseTranslation(text, original)
            GameTitleLanguage.ENGLISH -> text != original && text.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                !kana.containsMatchIn(text) && !han.containsMatchIn(text) && kana.containsMatchIn(original.orEmpty())
            else -> false
        }
        return if (valid) mapOf(lang to text) else emptyMap()
    }

    internal fun matchKey(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase()

    /** Never assign a title just because a remote search ranked a game first. */
    fun match(game: ScanGame, candidates: List<CoverSearchCandidate>): CoverSearchCandidate? {
        val source = candidates.firstOrNull()?.source ?: return null
        val bound = when (source) {
            AppSettingsStore.COVER_SOURCE_VNDB -> game.vndbId
            AppSettingsStore.COVER_SOURCE_BANGUMI -> game.bangumiId
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> game.hikarinagiId
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> game.nextmoeId
            else -> null
        }
        if (!bound.isNullOrBlank()) return candidates.singleOrNull { it.id == bound }
        if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE && !game.vndbId.isNullOrBlank()) {
            candidates.singleOrNull { it.vndbId == game.vndbId }?.let { return it }
        }
        val wanted = matchKey(cleanTitle(game.title))
        if (wanted.isEmpty()) return null
        return candidates.singleOrNull { item ->
            matchKey(item.title) == wanted || item.names.any { (lang, raw) ->
                matchKey(raw) == wanted || (source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
                    NextMoeTitles.options(lang, raw, item.names.values).any { matchKey(it) == wanted })
            } ||
                (source != AppSettingsStore.COVER_SOURCE_HIKARINAGI && matchKey(item.subtitle) == wanted)
        }
    }
}

/** The first enabled source to supply each language wins, even on refresh. */
internal class TitleCollection(private val game: ScanGame, private val refresh: Boolean) {
    private val found = mutableMapOf<GameTitleLanguage, GameLocalizedTitle>()
    val hasResult: Boolean get() = found.isNotEmpty()

    fun needs(lang: GameTitleLanguage): Boolean = lang !in found &&
        (refresh || game.titles.localized[lang]?.value == null)

    /** Only an explicit selection can switch between existing variants in missing-only mode. */
    fun nextMoeChoices(candidate: CoverSearchCandidate): Map<GameTitleLanguage, List<String>> = buildMap {
        if (candidate.source != AppSettingsStore.COVER_SOURCE_NEXTMOE) return@buildMap
        for ((lang, raw) in candidate.names) {
            val old = game.titles.localized[lang]
            if (old?.manual != null) continue
            val options = NextMoeTitles.options(lang, raw, candidate.names.values)
            if (options.size < 2) continue
            val sameWork = game.nextmoeId == null || game.nextmoeId == candidate.nextmoeId
            val previous = old?.scraped?.takeIf { sameWork && old.source == candidate.source && it in options }
            if (needs(lang) || previous != null) put(lang, NextMoeTitles.prioritize(options, previous))
        }
    }

    fun add(source: String, names: TitleNames, choices: TitleNames = emptyMap()) {
        for ((lang, name) in names) {
            if (!needs(lang) && lang !in choices) continue
            if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE) {
                val options = NextMoeTitles.options(lang, name, names.values)
                val old = game.titles.localized[lang]
                val previous = old?.scraped?.takeIf { old.source == source && old.alternatives.isNotEmpty() }
                val ordered = NextMoeTitles.prioritize(options, choices[lang] ?: previous)
                found[lang] = GameLocalizedTitle(
                    scraped = ordered.firstOrNull() ?: continue, source = source, alternatives = ordered.drop(1),
                )
            } else if (name.isNotBlank()) {
                found[lang] = GameLocalizedTitle(scraped = name.trim(), source = source)
            }
        }
    }

    fun result(preferLegacyAlias: Boolean = true) = game.titles.withScraped(found, preferLegacyAlias)
}
