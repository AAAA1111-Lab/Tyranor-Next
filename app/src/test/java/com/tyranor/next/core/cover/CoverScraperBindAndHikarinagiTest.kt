package com.tyranor.next.core.cover

import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.displayTitle
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.testing.AuthAndCoverTestStubsRule
import com.tyranor.next.testing.InMemoryPreferencesContext
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Gap 3 回归：
 * 1. bindCoverCandidate 对跨来源 ref 只补缺不覆写（例如 NextMoe 候选附带 vndbId 不得覆盖已绑 VNDB ID，
 *    选来源自身条目时更新该来源 ID，二级多封面选择保留父候选 nextmoeId）；
 * 2. HikarinagiCoverSource 对 401（置位 needsReauth + HIKARINAGI_AUTH_EXPIRED）与 429（HIKARINAGI_RETRY，不置位 needsReauth）的处理。
 */
class CoverScraperBindAndHikarinagiTest {

    @get:Rule
    val stubsRule = AuthAndCoverTestStubsRule(installInMemoryCipher = true)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: InMemoryPreferencesContext

    @Before
    fun setUp() {
        val rootDir = tempFolder.newFolder("cover-bind-test")
        GameDossiers.seedRetainedCoversForTest(emptySet())
        context = InMemoryPreferencesContext(filesDirProvider = { rootDir })
        CoverImageCache.testDownloadResult = { "file:///cached/bound_cover.jpg" }
        // 使用内存游戏库，各手选用例显式注册目标条目。
        GameLibraryFacade.skipPersistForTest = true
        GameLibraryFacade.seedGamesForTest(emptyList())
    }

    @Test
    fun bindCoverCandidatePreservesExistingCrossSourceIdsAndUpdatesSelectedSource() {
        val baseGame = ScanGame(
            title = "Sakura",
            uri = "content://games/sakura",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            vndbId = "v17",
            nextmoeId = "100001",
            metadataTitle = "手工绑定标题",
        )

        val nextMoeCandidate = CoverSearchCandidate(
            source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            id = "207379",
            title = "樱之诗",
            subtitle = "",
            detail = "",
            coverUrl = "https://img.nextmoe.dev/cover.webp",
            vndbId = "v999",
            nextmoeId = "207379",
            metadataTitle = "樱之诗",
        )

        assertEquals(null, CoverScraperService.bindCoverCandidate(context, baseGame, nextMoeCandidate))
        GameLibraryFacade.seedGamesForTest(listOf(baseGame))
        val boundNextMoe = CoverScraperService.bindCoverCandidate(context, baseGame, nextMoeCandidate)
        assertNotNull(boundNextMoe)
        assertEquals("v17", boundNextMoe!!.vndbId)
        assertEquals("207379", boundNextMoe.nextmoeId)

        // 若本地 vndbId 为空，跨来源关联 ref 可补缺
        val unboundVndbGame = baseGame.copy(vndbId = null)
        GameLibraryFacade.seedGamesForTest(listOf(unboundVndbGame))
        val backfilled = CoverScraperService.bindCoverCandidate(context, unboundVndbGame, nextMoeCandidate)
        assertEquals("v999", backfilled!!.vndbId)
        assertEquals("207379", backfilled.nextmoeId)

        // 手工选 VNDB 来源时，VNDB ID 更新而 nextmoeId 保留
        val vndbCandidate = CoverSearchCandidate(
            source = AppSettingsStore.COVER_SOURCE_VNDB,
            id = "v562",
            title = "Sakura no Uta",
            subtitle = "",
            detail = "",
            coverUrl = "https://t.vndb.org/cv/562.jpg",
            vndbId = "v562",
        )
        GameLibraryFacade.seedGamesForTest(listOf(boundNextMoe))
        val boundVndb = CoverScraperService.bindCoverCandidate(context, boundNextMoe, vndbCandidate)
        assertEquals("v562", boundVndb!!.vndbId)
        assertEquals("207379", boundVndb.nextmoeId)

        // 二级封面下钻返回的候选保留父候选的 work id 作为 nextmoeId
        NextMoeCoverService.testHttpRoundTrip = { _, _ ->
            HttpJsonResult(
                200,
                JSONObject().put(
                    "items",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "cover-row-99")
                            .put("url", "https://img.nextmoe.dev/portrait.webp")
                            .put("portrait_pinned", true),
                    ),
                ),
            )
        }
        AppSettingsStore.setCoverScraperSourceEnabled(context, AppSettingsStore.COVER_SOURCE_NEXTMOE, true)
        val drillDown = CoverScraperService.searchWorkCovers(context, AppSettingsStore.COVER_SOURCE_NEXTMOE, nextMoeCandidate, limit = 5)
        assertTrue(drillDown is CoverSearchResult.Success)
        val coverCandidate = (drillDown as CoverSearchResult.Success).candidates.single()
        assertEquals("207379", coverCandidate.nextmoeId)
        GameLibraryFacade.seedGamesForTest(listOf(unboundVndbGame))
        val boundDrillDown = CoverScraperService.bindCoverCandidate(context, unboundVndbGame, coverCandidate)
        assertEquals("207379", boundDrillDown!!.nextmoeId)
    }

    @Test
    fun manualNextMoeSelectionKeepsWorkTitlesThroughDrillDownAndSavedState() {
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt", vndbId = "v17")
        GameLibraryFacade.seedGamesForTest(listOf(game))
        GameLibraryFacade.seedDerivedCachesForTest(listOf(game), listOf(game))
        val source = AppSettingsStore.COVER_SOURCE_NEXTMOE
        val urls = mutableListOf<String>()
        NextMoeCoverService.testHttpRoundTrip = { url, _ ->
            urls.add(url)
            val payload = when {
                "refs=vndb" in url -> """{"items":[]}"""
                "/works/53/covers" in url -> """{"items":[{"id":"999","url":"https://example.org/alternate.jpg"}]}"""
                else -> """{"items":[{"id":"53","display_name":"サノバウィッチ","olang":"ja",
                    "refs":[{"source":"vndb","external_id":"v16044"}],
                    "localized":{"zh-Hans":{"value":"魔女的夜宴"},"en":{"value":"Sabbat of the Witch"}}}]}"""
            }
            HttpJsonResult(200, JSONObject(payload))
        }
        val search = CoverScraperService.searchCoverCandidates(context, source, game.title, vndbId = game.vndbId)
        val work = (search as CoverSearchResult.Success).candidates.single()
        val covers = CoverScraperService.searchWorkCovers(context, source, work)
        val selected = (covers as CoverSearchResult.Success).candidates.single()
        val restored = requireNotNull(decodeCoverSearchCandidate(encodeCoverSearchCandidate(selected)))
        val updated = requireNotNull(CoverScraperService.bindCoverCandidate(context, game, restored))
        assertEquals(3, urls.size)
        assertEquals("v17", updated.vndbId)
        assertEquals("53", updated.nextmoeId)
        assertEquals("Folder", updated.displayTitle(null))
        assertEquals("魔女的夜宴", updated.displayTitle(GameTitleLanguage.SIMPLIFIED))
        assertEquals("Sabbat of the Witch", updated.displayTitle(GameTitleLanguage.ENGLISH))
        assertEquals(updated.titles, GameLibraryFacade.loadGames(context).single().titles)
        assertEquals(updated.titles, GameLibraryFacade.loadQuickLaunch(context).single().titles)
        assertEquals(updated.titles, GameLibraryFacade.loadRecentGames(context).single().titles)
    }

    @Test
    fun nextMoePickerUsesSelectedCoverAndAllowsChangingTheEarlierSelection() {
        val zh = GameTitleLanguage.SIMPLIFIED
        val hant = GameTitleLanguage.TRADITIONAL
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt")
        GameLibraryFacade.seedGamesForTest(listOf(game))
        val work = NextMoeCoverService.parseWork(JSONObject("""{"id":"17","display_name":"ハミダシクリエイティブ",
            "olang":"ja","localized":{"zh-Hans":{"value":"常轨脱离Creative | 灵感满溢的甜蜜创想 | 富婆妹"},
            "zh-Hant":{"value":"常軌脫離Creative / 靈感滿溢的甜蜜創想"},"en":{"value":"Hamidashi Creative"}}}"""))
        val cover = NextMoeCoverService.mapCoverToCandidate(work, requireNotNull(NextMoeCoverService.parseCover(
            JSONObject("""{"id":"88","url":"https://example.org/alt.jpg"}"""),
        )))
        val candidate = requireNotNull(decodeCoverSearchCandidate(encodeCoverSearchCandidate(cover)))
        val choices = CoverScraperService.titleChoices(context, game, candidate)
        assertEquals(setOf(zh, hant), choices.keys)
        assertEquals(listOf("常轨脱离Creative", "灵感满溢的甜蜜创想", "富婆妹"), choices[zh])
        assertEquals(listOf("常軌脫離Creative", "靈感滿溢的甜蜜創想"), choices[hant])
        assertEquals("常轨脱离Creative", work.title)
        val chosen = mapOf(zh to "富婆妹", hant to "靈感滿溢的甜蜜創想")
        val saved = requireNotNull(CoverScraperService.bindCoverCandidate(context, game, candidate, chosen))
        assertEquals("17", saved.nextmoeId)
        assertEquals("富婆妹", saved.metadataTitle)
        assertEquals("富婆妹", saved.displayTitle(zh))
        assertEquals("靈感滿溢的甜蜜創想", saved.displayTitle(hant))
        assertEquals("Hamidashi Creative", saved.displayTitle(GameTitleLanguage.ENGLISH))
        assertEquals("Folder", saved.displayTitle(null))
        assertTrue(saved.titles.searchKey().contains("常轨脱离creative"))
        assertEquals(saved, GameLibraryFacade.loadGames(context).single())
        assertEquals(saved.titles, GameTitles.decode(saved.titles.encode()))
        assertEquals("富婆妹", CoverScraperService.titleChoices(context, saved, candidate).getValue(zh).first())
        val changed = requireNotNull(CoverScraperService.bindCoverCandidate(context, saved, candidate,
            mapOf(zh to "灵感满溢的甜蜜创想", hant to "不属于此作品的名称")))
        assertEquals("灵感满溢的甜蜜创想", changed.displayTitle(zh))
        assertEquals("靈感滿溢的甜蜜創想", changed.displayTitle(hant))
    }

    @Test
    fun nextMoeSkipsUnusableChoicesAndProtectsExistingNames() {
        val zh = GameTitleLanguage.SIMPLIFIED
        val hant = GameTitleLanguage.TRADITIONAL
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt")
        val source = AppSettingsStore.COVER_SOURCE_NEXTMOE
        val candidate = CoverSearchCandidate(source, "99", "A", "", "", coverUrl = "https://example.org/alt.jpg",
            nextmoeId = "17", names = mapOf(zh to "甲 | 乙", hant to "丙 / 丁"))
        val chosen = mapOf(zh to "乙", hant to "丁")
        GameLibraryFacade.seedGamesForTest(listOf(game))
        assertTrue(CoverScraperService.titleChoices(context, game, candidate.copy(names = mapOf(zh to "甲 | 甲"))).isEmpty())
        assertTrue(CoverScraperService.titleChoices(context, game, candidate.copy(source = AppSettingsStore.COVER_SOURCE_VNDB)).isEmpty())
        AppSettingsStore.setScrapeTitles(context, false)
        assertTrue(CoverScraperService.titleChoices(context, game, candidate).isEmpty())
        assertEquals(game.titles, CoverScraperService.bindCoverCandidate(context, game, candidate, chosen)?.titles)
        AppSettingsStore.setScrapeTitles(context, true)
        val protected = game.copy(titles = GameTitles(localized = mapOf(
            zh to GameLocalizedTitle(manual = "我的名称"),
            hant to GameLocalizedTitle(scraped = "原有譯名", source = AppSettingsStore.COVER_SOURCE_VNDB),
        )))
        assertTrue(CoverScraperService.titleChoices(context, protected, candidate).isEmpty())
        GameLibraryFacade.seedGamesForTest(listOf(protected))
        assertEquals(protected.titles, CoverScraperService.bindCoverCandidate(context, game, candidate, chosen)?.titles)
        AppSettingsStore.setOnlyMissingTitles(context, false)
        assertEquals(setOf(hant), CoverScraperService.titleChoices(context, protected, candidate).keys)
        val updated = requireNotNull(CoverScraperService.bindCoverCandidate(context, protected, candidate, chosen))
        assertEquals("我的名称", updated.displayTitle(zh))
        assertEquals("丁", updated.displayTitle(hant))
    }

    @Test
    fun lateManualSelectionCannotBindToAReaddedGameAtTheSameUri() {
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt")
        GameLibraryFacade.updateGames(context) { listOf(game) }
        val candidate = CoverSearchCandidate(AppSettingsStore.COVER_SOURCE_NEXTMOE, "88", "Witch", "", "",
            coverUrl = "https://example.org/88.jpg", nextmoeId = "53",
            names = mapOf(GameTitleLanguage.SIMPLIFIED to "魔女的夜宴"))
        CoverImageCache.testDownloadResult = {
            GameLibraryFacade.removeGame(context, game.uri)
            GameLibraryFacade.updateGames(context) { listOf(game.copy()) }
            "file:///cached/88.jpg"
        }
        assertEquals(null, CoverScraperService.bindCoverCandidate(context, game, candidate))
        assertEquals(game, GameLibraryFacade.loadGames(context).single())
    }

    @Test
    fun manualSteamSelectionLoadsNamesForTheChosenAppAndRespectsTheSwitch() {
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt",
            titles = GameTitles(language = GameTitleLanguage.ENGLISH))
        GameLibraryFacade.seedGamesForTest(listOf(game))
        val source = AppSettingsStore.COVER_SOURCE_STEAM
        val calls = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, _ ->
            calls += url
            HttpJsonResult(200, JSONObject(when {
                "storesearch" in url -> """{"items":[{"id":10,"name":"别的游戏"},{"id":11,"name":"魔女的夜宴"}]}"""
                "japanese" in url -> """{"11":{"data":{"name":"サノバウィッチ"}}}"""
                else -> """{"11":{"data":{"name":"Sabbat of the Witch"}}}"""
            }))
        }
        val results = CoverScraperService.searchCoverCandidates(context, source, "witch") as CoverSearchResult.Success
        val selected = results.candidates.last()
        AppSettingsStore.setScrapeTitles(context, false)
        val onlyCover = requireNotNull(CoverScraperService.bindCoverCandidate(context, game, selected))
        assertTrue(onlyCover.titles.localized.isEmpty())
        assertEquals(1, calls.size)
        AppSettingsStore.setScrapeTitles(context, true)
        val updated = requireNotNull(CoverScraperService.bindCoverCandidate(context, onlyCover, selected))
        assertEquals(3, calls.size)
        assertTrue(calls.drop(1).all { "appids=11&" in it })
        assertEquals("Sabbat of the Witch", updated.displayTitle(null))
        assertEquals("魔女的夜宴", updated.titles.localized[GameTitleLanguage.SIMPLIFIED]?.scraped)
        assertEquals("サノバウィッチ", updated.titles.localized[GameTitleLanguage.JAPANESE]?.scraped)
    }

    @Test
    fun manualHikarinagiSelectionPreservesManualAndExistingTitlesAndToleratesDetailFailure() {
        HikarinagiAuthStore.saveTokens(context, "valid", "refresh", System.currentTimeMillis() + 3600000L)
        val zh = GameTitleLanguage.SIMPLIFIED
        val en = GameTitleLanguage.ENGLISH
        val game = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt", titles = GameTitles(
            custom = "Personal", localized = mapOf(zh to GameLocalizedTitle(manual = "手动标题"),
                en to GameLocalizedTitle(scraped = "Existing", source = AppSettingsStore.COVER_SOURCE_VNDB)),
        ))
        GameLibraryFacade.seedGamesForTest(listOf(game))
        val source = AppSettingsStore.COVER_SOURCE_HIKARINAGI
        val calls = mutableListOf<String>()
        testHttpRoundTrip = { url, _, _, headers ->
            calls += url
            assertEquals("Bearer valid", headers["Authorization"])
            HttpJsonResult(200, JSONObject("""{"success":true,"data":{"id":42,"origin_title":"サノバウィッチ",
                "origin_lang":"ja","trans_title":"魔女的夜宴","en_title":"Sabbat of the Witch"}}"""))
        }
        val candidate = CoverSearchCandidate(source, "42", "Witch", "", "", coverUrl = "https://example.org/42.jpg", hikarinagiId = "42")
        val saved = requireNotNull(CoverScraperService.bindCoverCandidate(context, game, candidate))
        assertEquals(listOf("https://api.hikarinagi.org/v3/galgames/42"), calls)
        assertEquals("サノバウィッチ", saved.titles.localized[GameTitleLanguage.JAPANESE]?.scraped)
        assertEquals("Personal", saved.displayTitle(zh))
        assertEquals("手动标题", saved.titles.localized[zh]?.value)
        assertEquals("Existing", saved.titles.localized[en]?.scraped)
        AppSettingsStore.setOnlyMissingTitles(context, false)
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(503, null) }
        CoverImageCache.testDownloadResult = { "file:///cached/another.jpg" }
        val refreshed = requireNotNull(CoverScraperService.bindCoverCandidate(context, saved, candidate))
        assertEquals("file:///cached/another.jpg", refreshed.coverUri)
        assertEquals(saved.titles, refreshed.titles)
    }

    @Test
    fun hikarinagiSearch401MarksNeedsReauthAnd429MapsToRetry() {
        HikarinagiAuthStore.saveTokens(
            context,
            accessToken = "hkn_access_valid",
            refreshToken = "hkn_refresh",
            expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
        )

        AppSettingsStore.setCoverScraperSourceEnabled(context, AppSettingsStore.COVER_SOURCE_HIKARINAGI, true)
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(429, null) }
        val result429 = CoverScraperService.searchCoverCandidates(
            context,
            AppSettingsStore.COVER_SOURCE_HIKARINAGI,
            "Sakura",
            limit = 5,
        )
        assertEquals(CoverSearchResult.Failure(CoverErrorCode.HIKARINAGI_RETRY), result429)
        assertFalse(HikarinagiAuthStore.getStatus(context).needsReauth)

        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(401, null) }
        try {
            CoverScraperService.searchCandidatesForBinding(
                context,
                AppSettingsStore.COVER_SOURCE_HIKARINAGI,
                "Sakura",
                limit = 5,
            )
            fail("expected HIKARINAGI_AUTH_EXPIRED on 401")
        } catch (e: CoverSearchException) {
            assertEquals(CoverErrorCode.HIKARINAGI_AUTH_EXPIRED, e.error)
        }
        assertTrue(HikarinagiAuthStore.getStatus(context).needsReauth)
    }

    @Test
    fun bangumiAndVndbSearchFilterOutBlankOrJsonNullIds() {
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                200,
                JSONObject().put(
                    "data",
                    JSONArray()
                        .put(JSONObject().put("id", JSONObject.NULL).put("type", 4).put("name", "NullId"))
                        .put(JSONObject().put("id", "").put("type", 4).put("name", "EmptyId"))
                        .put(JSONObject().put("id", "   ").put("type", 4).put("name", "BlankId"))
                        .put(
                            JSONObject()
                                .put("id", 4154)
                                .put("type", 4)
                                .put("name", "CLANNAD")
                                .put("images", JSONObject().put("large", "https://bgm.example/4154.jpg")),
                        ),
                ),
            )
        }
        val bangumiCandidates = BangumiCoverService.searchCandidates("CLANNAD", limit = 10)
        assertEquals(listOf("4154"), bangumiCandidates.map { it.id })

        val vndbPayload = JSONObject().put(
            "results",
            JSONArray()
                .put(JSONObject().put("id", JSONObject.NULL).put("title", "NullId").put("image", JSONObject().put("url", "https://v.example/0.jpg")))
                .put(JSONObject().put("id", "  ").put("title", "BlankId").put("image", JSONObject().put("url", "https://v.example/1.jpg")))
                .put(
                    JSONObject()
                        .put("id", "v17")
                        .put("title", "Ever17")
                        .put("image", JSONObject().put("url", "https://v.example/17.jpg").put("thumbnail", "https://v.example/17s.jpg")),
                ),
        ).toString()
        val vndbCandidates = VndbCoverService.parseSearchResults(vndbPayload, preferLarge = false)
        assertEquals(listOf("v17"), vndbCandidates.map { it.id })
    }

    @Test
    fun persistScrapedCoverDeletesOrphanDownloadedFileWhenConcurrentCoverWon() {
        val coversDir = persistentCoverDir(context).apply { mkdirs() }
        val manualFile = File(coversDir, "manual_cover.jpg").apply { writeText("manual") }
        val orphanFile = File(coversDir, "scraped_orphan.jpg").apply { writeText("orphan") }
        val original = ScanGame(
            title = "Sakura",
            uri = "content://games/orphan",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            coverUri = null,
        )
        // 并发手动换封面已落库：当前库里 coverUri 与 original 不再一致
        val manualUpdated = original.copy(
            coverUri = manualFile.toURI().toString(),
            coverSource = AppSettingsStore.COVER_SOURCE_LOCAL,
        )
        GameLibraryFacade.skipPersistForTest = true
        GameLibraryFacade.seedGamesForTest(listOf(manualUpdated))

        val scraped = original.copy(
            coverUri = orphanFile.toURI().toString(),
            coverSource = AppSettingsStore.COVER_SOURCE_VNDB,
        )
        val (persisted, _) = CoverScrapeTaskManager.persistScrapedCover(context, original, scraped)
        org.junit.Assert.assertNull(persisted)
        assertFalse("orphan downloaded file should be deleted", orphanFile.exists())
        assertTrue("currently referenced manual cover must remain", manualFile.exists())
    }

    @Test
    fun bindCoverCandidateInLibraryUpdatesCachesNotifiesRevisionAndDeletesOldCover() {
        val coversDir = persistentCoverDir(context).apply { mkdirs() }
        val oldCover = File(coversDir, "vndb_old.jpg").apply { writeText("old-bytes") }
        val newCover = File(coversDir, "bangumi_new.jpg").apply { writeText("new-bytes") }
        val existing = ScanGame(
            title = "Sakura",
            uri = "content://games/in_lib",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            coverUri = oldCover.toURI().toString(),
            coverSource = AppSettingsStore.COVER_SOURCE_VNDB,
            openTime = 12345L,
        )
        GameLibraryFacade.seedGamesForTest(listOf(existing))
        GameLibraryFacade.seedDerivedCachesForTest(
            recent = listOf(existing),
            quickLaunch = listOf(existing),
        )
        val revisionBefore = GameLibraryFacade.libraryRevision.value
        CoverImageCache.testDownloadResult = { newCover.toURI().toString() }

        val candidate = CoverSearchCandidate(
            source = AppSettingsStore.COVER_SOURCE_BANGUMI,
            id = "4154",
            title = "CLANNAD",
            subtitle = "",
            detail = "",
            coverUrl = "https://bgm.example/4154.jpg",
            bangumiId = "4154",
            metadataTitle = "CLANNAD",
        )
        val persisted = CoverScraperService.bindCoverCandidate(context, existing, candidate)

        assertNotNull(persisted)
        assertEquals(newCover.toURI().toString(), persisted!!.coverUri)
        assertEquals(AppSettingsStore.COVER_SOURCE_BANGUMI, persisted.coverSource)
        assertEquals("4154", persisted.bangumiId)
        assertEquals(revisionBefore + 1, GameLibraryFacade.libraryRevision.value)
        assertEquals(newCover.toURI().toString(), GameLibraryFacade.loadGames(context).single().coverUri)
        assertEquals(newCover.toURI().toString(), GameLibraryFacade.loadRecentGames(context).single().coverUri)
        assertEquals(12345L, GameLibraryFacade.loadRecentGames(context).single().openTime)
        assertEquals(newCover.toURI().toString(), GameLibraryFacade.loadQuickLaunch(context).single().coverUri)
        assertFalse("replaced old cover in covers_remote must be deleted", oldCover.exists())
        assertTrue("new bound cover must remain", newCover.exists())
    }
}
