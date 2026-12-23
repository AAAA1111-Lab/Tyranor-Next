package com.tyranor.next.core.cover

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage.*
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.testing.AuthAndCoverTestStubsRule
import com.tyranor.next.testing.InMemoryPreferencesContext
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalizedTitleResolverTest {
    @get:Rule val stubs = AuthAndCoverTestStubsRule()
    @get:Rule val folder = TemporaryFolder()
    private val game = ScanGame("サノバウィッチ", "content://games/witch", EngineType.ONS, "0.txt")
    private val bgm = AppSettingsStore.COVER_SOURCE_BANGUMI
    private val nm = AppSettingsStore.COVER_SOURCE_NEXTMOE

    private fun context(vararg sources: String) = InMemoryPreferencesContext(filesDirProvider = { folder.root }).also { ctx ->
        AppSettingsStore.setGameTitleLanguage(ctx, SIMPLIFIED)
        enableOnly(ctx, *sources)
    }

    private fun enableOnly(ctx: InMemoryPreferencesContext, vararg sources: String) {
        AppSettingsStore.setCoverScraperSourceOrder(ctx, sources.toList())
        AppSettingsStore.DEFAULT_COVER_SCRAPER_SOURCES.forEach {
            AppSettingsStore.setCoverScraperSourceEnabled(ctx, it, it in sources)
        }
    }

    private fun bangumi(chinese: String) = HttpJsonResult(200, JSONObject().put("list", JSONArray().apply {
        for ((id, name) in listOf(11 to "サノバウィッチ 2", 12 to game.title)) {
            put(JSONObject().put("type", 4).put("id", id).put("name", name).put("name_cn", chinese)
                .put("images", JSONObject().put("large", "https://example.org/$id.jpg")))
        }
    }))

    private fun work() = JSONObject("""{"id":"53","display_name":"サノバウィッチ","olang":"ja",
        "latin":"Sanoba Witch", "localized":{"en":{"value":"Sabbat of the Witch"},
        "zh-Hans":{"value":"魔女的夜宴"},"zh-Hant":{"value":"机器翻译","is_machine":true}}}""")

    @Test fun defaultLibraryScrapeCollectsNamesEvenWithExistingCoversOrLocalDisplay() = runBlocking {
        val ctx = InMemoryPreferencesContext(filesDirProvider = { folder.root })
        enableOnly(ctx, nm, bgm)
        assertNull(AppSettingsStore.gameTitleLanguage(ctx))
        val calls = mutableListOf<String>()
        testHttpRoundTrip = { _, _, _, _ -> calls += bgm; bangumi("先选名称") }
        NextMoeCoverService.testHttpRoundTrip = { _, _ ->
            calls += nm
            val hit = work().put("cover", JSONObject().put("url", "https://example.org/53.jpg"))
            HttpJsonResult(200, JSONObject().put("items", JSONArray().put(hit)))
        }
        var downloads = 0
        CoverImageCache.testDownloadResult = { downloads++; "file:///cover.jpg" }
        for (original in listOf(game, game.copy(coverUri = "file:///local.jpg", titles = GameTitles(language = ORIGINAL)))) {
            calls.clear()
            val batch = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original))
            assertEquals(listOf(nm), calls)
            assertEquals(1, batch.titleCount)
            val titles = batch.games.single().titles
            assertEquals("魔女的夜宴", titles.localized[SIMPLIFIED]?.value)
            assertEquals("Sanoba Witch", titles.localized[LATIN]?.value)
            assertEquals(game.title, titles.primary(game.title, null))
        }
        assertEquals(1, downloads)
        calls.clear()
        AppSettingsStore.setScrapeTitles(ctx, false)
        CoverScraperService.scrapeLibraryCovers(ctx, listOf(game.copy(coverUri = "file:///local.jpg")))
        assertTrue(calls.isEmpty())
    }

    @Test fun nameOnlyHonorsDisabledSourcesAndDoesNotBindOrDownload() = runBlocking {
        val ctx = context(nm)
        var calls = 0
        NextMoeCoverService.testHttpRoundTrip = { url, _ ->
            assertTrue(url.contains("include=refs,titles"))
            calls++
            HttpJsonResult(200, JSONObject().put("items", JSONArray().put(work())))
        }
        var downloads = 0
        CoverImageCache.testDownloadResult = { downloads++; null }
        val original = game.copy(coverUri = "existing", coverSource = "custom")
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.MISSING_TITLES)
        val updated = result.games.single()
        assertEquals(1, calls)
        assertEquals(0, downloads)
        assertEquals(1, result.titleCount)
        assertEquals(0, result.updatedCount)
        assertEquals(original, updated.copy(titles = original.titles))
        assertEquals(setOf(ENGLISH, JAPANESE, SIMPLIFIED, LATIN), updated.titles.localized.keys)
        CoverScraperService.scrapeLibraryCovers(ctx, listOf(updated), ScrapeMode.MISSING_TITLES)
        assertEquals(1, calls)
    }

    @Test fun continueForMissingLanguageWithoutRedownloadingOrRebinding() = runBlocking {
        val ctx = context(bgm, nm)
        val calls = mutableListOf<String>()
        testHttpRoundTrip = { _, _, _, _ -> calls += bgm; bangumi("") }
        NextMoeCoverService.testHttpRoundTrip = { _, _ ->
            calls += nm
            HttpJsonResult(200, JSONObject().put("items", JSONArray().put(work())))
        }
        val downloads = mutableListOf<String>()
        CoverImageCache.testDownloadResult = { downloads += it; "file:///cover.jpg" }
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game))
        assertEquals(listOf(bgm, nm), calls)
        assertEquals(listOf("https://example.org/12.jpg"), downloads)
        val updated = result.games.single()
        assertEquals("12", updated.bangumiId)
        assertNull(updated.nextmoeId)
        assertEquals(bgm, updated.titles.localized[JAPANESE]?.source)
        assertEquals(nm, updated.titles.localized[SIMPLIFIED]?.source)
        assertEquals(1, result.titleCount)
        assertEquals(1, result.updatedCount)
    }

    @Test fun firstEnabledTranslationWinsAndRefreshRespectsManualName() = runBlocking {
        val ctx = context(bgm, nm)
        var nmCalls = 0
        NextMoeCoverService.testHttpRoundTrip = { _, _ -> nmCalls++; HttpJsonResult(500, null) }
        testHttpRoundTrip = { _, _, _, _ -> bangumi("刮削名") }
        val edited = game.copy(titles = GameTitles(localized = mapOf(SIMPLIFIED to GameLocalizedTitle("old", "自定义"))))
        val refreshed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(edited), ScrapeMode.REFRESH_TITLES).games.single()
        assertEquals(0, nmCalls)
        assertEquals("自定义", refreshed.titles.localized[SIMPLIFIED]?.value)
        assertEquals("刮削名", refreshed.titles.localized[SIMPLIFIED]?.scraped)
        assertEquals(refreshed.titles, mergeScrapedCover(refreshed, game, edited).titles)
        assertEquals(game.titles, mergeScrapedCover(game.copy(title = "Other"), game, refreshed).titles)
        assertEquals(refreshed.titles, mergeScrapedCover(game.copy(coverUri = "custom"), game, refreshed).titles)
    }

    @Test fun vndbPrefersOfficialAndSeparatesEnglishFromLatin() {
        val values = LocalizedTitleResolver.vndb(JSONArray("""[
            {"lang":"ja","title":"サノバウィッチ","latin":"Sanoba Witch"},
            {"lang":"en","title":"Sabbat of the Witch"},
            {"lang":"zh-Hant","title":"繁體"},
            {"lang":"zh-Hans","title":"旧名"},
            {"lang":"zh-Hans","title":"魔女的夜宴","official":true}]"""))
        assertEquals(5, values.size)
        assertEquals("魔女的夜宴", values[SIMPLIFIED])
        assertEquals("Sanoba Witch", values[LATIN])
        assertEquals("Sabbat of the Witch", values[ENGLISH])
        assertTrue(LocalizedTitleResolver.steam("月姫", SIMPLIFIED, "月姫").isEmpty())
    }

    @Test fun conflictingRefAndAmbiguousSearchCannotSupplyNames() = runBlocking {
        val ctx = context(nm)
        NextMoeCoverService.testHttpRoundTrip = { url, _ ->
            val hits = JSONArray()
            if (url.contains("q=") || url.contains("ids=")) hits.put(work()
                .put("cover", JSONObject().put("url", "https://example.org/wrong.jpg"))
                .put("refs", JSONArray().put(JSONObject().put("source", "vndb").put("external_id", "v99"))))
            HttpJsonResult(200, JSONObject().put("items", hits))
        }
        CoverImageCache.testDownloadResult = { "file:///wrong.jpg" }
        val bound = game.copy(vndbId = "v17")
        val batch = CoverScraperService.scrapeLibraryCovers(ctx, listOf(bound))
        assertEquals(listOf(bound), batch.games)
        val result = CoverScraperService.scrapeLibraryCovers(ctx, batch.games, ScrapeMode.MISSING_TITLES)
        assertEquals(listOf(bound), result.games)
        val a = NextMoeCoverService.parseWork(work())
        val b = a.copy(id = "54", nextmoeId = "54")
        assertNull(LocalizedTitleResolver.match(game, listOf(a, b)))
        assertEquals(b, LocalizedTitleResolver.match(game.copy(nextmoeId = "54"), listOf(a, b)))
    }

    @Test fun nextMoeBatchMatchesAnAliasAndChoosesOneTitlePerLanguage() = runBlocking {
        val ctx = context(nm)
        val response = JSONObject("""{"items":[{"id":"86","display_name":"クラナド","olang":"ja",
            "cover":{"url":"https://example.org/86.jpg"},"localized":{
            "zh-Hans":{"value":"CLANNAD | 克兰纳德 | 团子大家族"},
            "zh-Hant":{"value":"克蘭納德 / 糰子大家族"},"en":{"value":"CLANNAD"}}}]}""")
        NextMoeCoverService.testHttpRoundTrip = { _, _ -> HttpJsonResult(200, response) }
        CoverImageCache.testDownloadResult = { "file:///86.jpg" }
        val batch = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game.copy(title = "团子大家族")))
        val result = batch.games.single()
        assertEquals(1, batch.titleCount)
        assertEquals("86", result.nextmoeId)
        assertEquals("file:///86.jpg", result.coverUri)
        assertEquals("克兰纳德", result.titles.localized[SIMPLIFIED]?.value)
        assertEquals("克蘭納德", result.titles.localized[TRADITIONAL]?.value)
        assertTrue(result.titles.aliases.containsAll(listOf("CLANNAD", "团子大家族", "糰子大家族")))
        assertNull(result.titles.localized[SIMPLIFIED]?.manual)
        assertEquals(result.titles, GameTitles.decode(result.titles.encode()))
    }

    @Test fun onlyNextMoeSplitsVariantsAndNormalTitlePunctuationStaysIntact() {
        fun title(raw: String, source: String = nm, other: String = "其他名"): String? {
            val names = TitleCollection(game, refresh = false)
            names.add(source, mapOf(SIMPLIFIED to raw, TRADITIONAL to other))
            return names.result().localized[SIMPLIFIED]?.scraped
        }
        assertEquals("时空轮回", title("时空轮回、時光的羈絆", other = "時光的羈絆"))
        assertEquals("慟哭之后...", title("慟哭之后.../恸哭之后..."))
        assertEquals("甲", title("甲｜乙"))
        assertEquals("甲 | 乙", title("甲 | 乙", bgm))
        for (name in listOf("Fate/stay night", "我喜欢的人的喜欢的人是、女装的我", "缘染此叶、化作恋红", "天籁人偶／冬空焰火／雪华纹样")) {
            assertEquals(name, title(name))
        }
    }

    @Test fun nextMoeCombinesOriginalAndLocalizedOptionsWithoutDuplicatesOrMachineTranslations() {
        val ctx = context(nm)
        for ((raw, expected) in listOf("甲 | 乙" to listOf("甲", "乙"), "乙" to listOf("甲", "乙"),
            "乙 | 丙" to listOf("甲", "乙", "丙"))) {
            val work = NextMoeCoverService.parseWork(JSONObject("""{"id":"11","olang":"zh-Hans","display_name":"甲",
                "localized":{"zh-Hans":{"value":"$raw"},"zh-Hant":{"value":"丙 | 丁","is_machine":true}}}"""))
            assertEquals(mapOf(SIMPLIFIED to expected), CoverScraperService.titleChoices(ctx, game, work))
        }
    }

    @Test fun batchProtectsOnlyUniqueLegacyAliasesAndManualSelectionWins() {
        val original = game.copy(titles = GameTitles(legacy = "团子大家族"))
        val names = mapOf(SIMPLIFIED to "克兰纳德 | 团子大家族")
        val collected = TitleCollection(original, refresh = false).apply { add(nm, names) }
        val restored = collected.result().localized.getValue(SIMPLIFIED)
        assertEquals("团子大家族", restored.value)
        assertTrue(restored.migrated)
        assertEquals(listOf("克兰纳德"), restored.alternatives)
        val manual = collected.result(preferLegacyAlias = false).localized.getValue(SIMPLIFIED)
        assertEquals("克兰纳德", manual.value)
        assertFalse(manual.migrated)
        collected.add(nm, mapOf(TRADITIONAL to "团子大家族"))
        assertTrue(collected.result().localized.values.none { it.migrated })
    }

    @Test fun selectedTitleAndCoverSurviveAnUnsuccessfulRefresh() = runBlocking {
        val ctx = context(bgm)
        val original = game.copy(coverUri = "custom", titles = GameTitles(
            language = ENGLISH, localized = mapOf(ENGLISH to GameLocalizedTitle("Old English")),
        ))
        var calls = 0
        testHttpRoundTrip = { _, _, _, _ -> calls++; HttpJsonResult(503, null) }
        val skipped = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.MISSING_TITLES)
        assertEquals(1, skipped.skippedCount)
        assertEquals(0, calls)
        val failed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(original), ScrapeMode.REFRESH_TITLES)
        assertEquals(1, calls)
        assertEquals(1, failed.failedCount)
        assertEquals(original, failed.games.single())
    }

    @Test fun steamReadsLocalizedDetailsByMatchedAppIdAndNoImageForNameOnly() = runBlocking {
        val ctx = context(AppSettingsStore.COVER_SOURCE_STEAM)
        val urls = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, _ ->
            urls += url
            HttpJsonResult(200, when {
                "storesearch" in url && "l=schinese" in url -> JSONObject("""{"items":[{"id":222,"name":"另一款游戏"}]}""")
                "storesearch" in url -> JSONObject().put("items", JSONArray().put(JSONObject().put("id", 111).put("name", game.title)))
                "l=japanese" in url -> JSONObject("""{"111":{"data":{"name":"サノバウィッチ"}}}""")
                else -> JSONObject("""{"111":{"data":{"name":"魔女的夜宴"}}}""")
            })
        }
        val updated = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game), ScrapeMode.MISSING_TITLES).games.single()
        assertEquals("魔女的夜宴", updated.titles.localized[SIMPLIFIED]?.value)
        assertEquals(4, urls.size)
        assertTrue(urls[2].contains("appids=111&l=japanese"))
        assertTrue(urls.last().contains("appids=111&l=schinese"))
        assertNull(updated.coverUri)
        // 再次补封面时译名已齐，仍应找到原来的日文作品，不能用简中搜索首条异作。
        val downloaded = mutableListOf<String>()
        CoverImageCache.testDownloadResult = { downloaded += it; "file:///winner.jpg" }
        CoverScraperService.scrapeLibraryCovers(ctx, listOf(updated))
        assertTrue(downloaded.single().contains("/apps/111/"))
        // 关闭名称获取后可以用已确认的日文名直接搜图，不再向第二个商店发相同关键词。
        AppSettingsStore.setScrapeTitles(ctx, false)
        urls.clear()
        downloaded.clear()
        val halfWidth = updated.copy(title = "ｻﾉﾊﾞｳｨｯﾁ")
        val coverOnly = CoverScraperService.scrapeLibraryCovers(ctx, listOf(halfWidth)).games.single()
        assertTrue(urls.single().contains("storesearch") && urls.single().contains("l=japanese"))
        assertTrue(downloaded.single().contains("/apps/111/"))
        assertEquals(updated.titles, coverOnly.titles)
    }

    @Test fun steamMatchesChineseLocalNamesWithAndWithoutCoverDownload() = runBlocking {
        val ctx = context(AppSettingsStore.COVER_SOURCE_STEAM)
        AppSettingsStore.setGameTitleLanguage(ctx, ENGLISH)
        val local = game.copy(title = "魔女的夜宴")
        val urls = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, _ ->
            urls += url
            HttpJsonResult(200, JSONObject(when {
                "storesearch" in url && "l=schinese" in url -> """{"items":[{"id":1,"name":"魔女的夜宴2"},{"id":2,"name":"魔女的夜宴"}]}"""
                "appids=2&l=japanese" in url -> """{"2":{"data":{"name":"サノバウィッチ"}}}"""
                "appids=2&l=english" in url -> """{"2":{"data":{"name":"Sabbat of the Witch"}}}"""
                else -> "{}"
            }))
        }
        CoverImageCache.testDownloadResult = { if ("/apps/2/" in it) "file:///witch.jpg" else null }
        for (mode in listOf(ScrapeMode.LIBRARY, ScrapeMode.MISSING_TITLES, ScrapeMode.REFRESH_TITLES)) {
            urls.clear()
            val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(local), mode).games.single()
            assertEquals(local.title, result.titles.localized[SIMPLIFIED]?.value)
            assertEquals(game.title, result.titles.localized[JAPANESE]?.value)
            assertEquals("Sabbat of the Witch", result.titles.localized[ENGLISH]?.value)
            assertEquals(if (mode == ScrapeMode.LIBRARY) "file:///witch.jpg" else null, result.coverUri)
            assertEquals(3, urls.size)
        }
        val wrong = local.copy(title = "名称无匹配")
        assertEquals(wrong, CoverScraperService.scrapeLibraryCovers(ctx, listOf(wrong), ScrapeMode.MISSING_TITLES).games.single())
    }

    @Test fun explicitSteamCompletionWithoutAPreferredLanguageRequestsOnlyMissingStoreLanguages() = runBlocking {
        val ctx = InMemoryPreferencesContext(filesDirProvider = { folder.root })
        enableOnly(ctx, AppSettingsStore.COVER_SOURCE_STEAM)
        val local = game.copy(title = "魔女的夜宴", coverUri = "file:///keep.jpg", titles = GameTitles(localized = mapOf(
            SIMPLIFIED to GameLocalizedTitle(manual = "我的译名"),
            TRADITIONAL to GameLocalizedTitle(scraped = "已有繁體名", source = nm),
            JAPANESE to GameLocalizedTitle(scraped = game.title, source = nm),
        )))
        val details = mutableListOf<String>()
        var original = game.title
        testHttpRoundTrip = { url, _, _, _ ->
            val data = if ("storesearch" in url) {
                JSONObject("""{"items":[{"id":11,"name":"魔女的夜宴"}]}""")
            } else {
                val language = url.substringAfter("&l=").substringBefore('&')
                details += language
                val name = when (language) {
                    "japanese" -> original
                    "english" -> "Sabbat of the Witch"
                    "tchinese" -> "魔女的夜宴繁體"
                    else -> "魔女的夜宴"
                }
                JSONObject("""{"11":{"data":{"name":"$name"}}}""")
            }
            HttpJsonResult(200, data)
        }
        val completed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(local), ScrapeMode.MISSING_TITLES).games.single()
        assertEquals(listOf("japanese", "english"), details)
        assertEquals("Sabbat of the Witch", completed.titles.localized[ENGLISH]?.value)
        assertEquals("已有繁體名", completed.titles.localized[TRADITIONAL]?.value)
        assertEquals("我的译名", completed.titles.localized[SIMPLIFIED]?.value)
        assertEquals(local.coverUri, completed.coverUri)
        details.clear()
        val refreshed = CoverScraperService.scrapeLibraryCovers(ctx, listOf(completed), ScrapeMode.REFRESH_TITLES).games.single()
        assertEquals(listOf("japanese", "tchinese", "english"), details)
        assertEquals("魔女的夜宴繁體", refreshed.titles.localized[TRADITIONAL]?.value)
        assertEquals("我的译名", refreshed.titles.localized[SIMPLIFIED]?.value)
        details.clear()
        CoverImageCache.testDownloadResult = { "file:///steam.jpg" }
        CoverScraperService.scrapeLibraryCovers(ctx, listOf(game.copy(title = local.title)))
        assertEquals(listOf("japanese"), details)
        details.clear()
        original = "Fallback English"
        val unavailable = CoverScraperService.scrapeLibraryCovers(ctx, listOf(local), ScrapeMode.REFRESH_TITLES)
        assertEquals(local, unavailable.games.single())
        assertEquals(listOf("japanese"), details)
    }

    @Test fun steamCanStillMatchJapaneseWhenTheChineseStoreSearchFails() = runBlocking {
        val ctx = context(AppSettingsStore.COVER_SOURCE_STEAM)
        testHttpRoundTrip = { url, _, _, _ ->
            when {
                "storesearch" in url && "l=schinese" in url -> HttpJsonResult(503, null)
                "storesearch" in url -> HttpJsonResult(200, JSONObject("""{"items":[{"id":11,"name":"サノバウィッチ"}]}"""))
                "l=japanese" in url -> HttpJsonResult(200, JSONObject("""{"11":{"data":{"name":"サノバウィッチ"}}}"""))
                else -> HttpJsonResult(200, JSONObject("""{"11":{"data":{"name":"魔女的夜宴"}}}"""))
            }
        }
        val result = CoverScraperService.scrapeLibraryCovers(ctx, listOf(game), ScrapeMode.MISSING_TITLES)
        assertEquals("魔女的夜宴", result.games.single().titles.localized[SIMPLIFIED]?.value)
    }

    @Test fun steamKeepsCoverOnlyFallbackButNeverPairsVerifiedNamesWithAnotherApp() = runBlocking {
        val ctx = InMemoryPreferencesContext(filesDirProvider = { folder.root })
        enableOnly(ctx, AppSettingsStore.COVER_SOURCE_STEAM)
        val local = game.copy(title = "魔女的夜宴")
        val downloads = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, _ -> HttpJsonResult(200, JSONObject(when {
            "storesearch" in url -> """{"items":[{"id":1,"name":"魔女的夜宴"},{"id":2,"name":"另一款游戏"}]}"""
            "appids=1&l=japanese" in url -> """{"1":{"data":{"name":"サノバウィッチ"}}}"""
            "appids=1" in url -> """{"1":{"data":{"header_image":"https://example.org/first.jpg"}}}"""
            else -> """{"2":{"data":{"name":"另一作品","header_image":"https://example.org/other.jpg"}}}"""
        })) }
        CoverImageCache.testDownloadResult = { url -> downloads += url; if (url.endsWith("other.jpg")) "file:///other.jpg" else null }
        for (includeNames in listOf(true, false)) {
            downloads.clear()
            AppSettingsStore.setScrapeTitles(ctx, includeNames)
            val updated = CoverScraperService.scrapeLibraryCovers(ctx, listOf(local)).games.single()
            assertEquals("https://example.org/first.jpg", downloads[1])
            if (includeNames) {
                assertNull(updated.coverUri)
                assertEquals(2, downloads.size)
                assertEquals(game.title, updated.titles.localized[JAPANESE]?.value)
                assertFalse("另一作品" in updated.titles.aliases)
                downloads.clear()
                val retried = CoverScraperService.scrapeLibraryCovers(ctx, listOf(updated)).games.single()
                assertNull(retried.coverUri)
                assertEquals(2, downloads.size)
            } else {
                assertEquals("file:///other.jpg", updated.coverUri)
                assertEquals(4, downloads.size)
                assertTrue(updated.titles.localized.isEmpty())
            }
        }
    }

    @Test fun hikariTranslationNeedsMoreThanHanCharacters() {
        val data = JSONObject("""{"origin_lang":"ja","origin_title":"サノバウィッチ","en_title":"Sabbat of the Witch","trans_title":"魔女的夜宴"}""")
        assertEquals(setOf(JAPANESE, ENGLISH, SIMPLIFIED), LocalizedTitleResolver.hikari(data).keys)
        assertNull(LocalizedTitleResolver.hikari(data.put("origin_title", "月姫"))[SIMPLIFIED])
    }
}
