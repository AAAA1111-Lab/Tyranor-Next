package com.tyranor.next.core.game.dossier

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.EnginePrefs
import com.core.engine.GameDataKeyAliases
import com.tyranor.next.core.cover.VndbCoverService
import com.tyranor.next.core.cover.persistentCoverDir
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.cleanupDeletedGame
import com.tyranor.next.core.game.guide.LocalGuideCandidate
import com.tyranor.next.core.game.guide.LocalGuideImport
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.guide.localGuideFile
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleEdit
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotesStore
import com.tyranor.next.core.game.playtime.GamePlaytimeDatabase
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.playtime.PlaytimeCheckpointStore
import com.tyranor.next.core.game.playtime.PlaytimeDayEntity
import com.tyranor.next.core.game.playtime.PlaytimeRecordEntity
import com.tyranor.next.core.game.playtime.PlaytimeRecordSnapshot
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.storage.GameDataKeys
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameEntity
import com.tyranor.next.core.game.storage.GameLibraryDatabase
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.GameLibraryRepository
import com.tyranor.next.core.game.storage.rows
import com.tyranor.next.core.settings.AppStorageNames
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 游戏档案端到端回归：真实 Room、SharedPreferences 与文件系统。会清空应用数据库和档案目录，
 * 只在隔离包 `com.tyranor.next.dossiertest` 中运行，并需要「所有文件访问」。
 */
@RunWith(AndroidJUnit4::class)
class GameDossierDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keepsFixture =
        InstrumentationRegistry.getArguments().getString("dossier_ui_fixture") == "true"
    private val root = File(Environment.getExternalStorageDirectory(), "Download/tyn-dossier-test")

    @Before
    fun setUp() {
        assumeTrue(context.packageName == "com.tyranor.next.dossiertest")
        assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager())
        reset()
    }

    @After
    fun tearDown() {
        if (context.packageName == "com.tyranor.next.dossiertest" && !keepsFixture) reset()
    }

    private fun reset() = runBlocking {
        GameLibraryRepository.cancelPendingMirrorAndAwaitWritesForTest()
        GameLibraryDatabase.get(context).openHelper.writableDatabase.run {
            for (table in listOf("quick_launch", "games", "scan_roots", "game_overrides", "game_dossiers")) execSQL("DELETE FROM $table")
        }
        GamePlaytimeRepository.totals(context).keys.forEach { GamePlaytimeRepository.delete(context, it) }
        GameNotesStore.savedKeys(context).forEach { GameNotesStore.delete(context, it) }
        context.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(AppStorageNames.GAME_SCANNER_PREFS, Context.MODE_PRIVATE).edit().clear()
            .putBoolean("storage_migration_v1_done", true).commit()
        context.getSharedPreferences(GameDataKeyAliases.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        GameDataKeys.resetForTest()
        GameLibraryFacade.resetCachesForTest()
        for (base in listOfNotNull(context.filesDir, context.getExternalFilesDir(null))) {
            File(base, DossierSaveVault.ROOT).deleteRecursively()
            File(base, "save").deleteRecursively()
            File(base, "krkr_saves").deleteRecursively()
            File(base, "cmvs/users").deleteRecursively()
        }
        File(context.filesDir, "game_guides").deleteRecursively()
        root.deleteRecursively()
        Unit
    }

    private fun game(name: String, engine: EngineType = EngineType.ONS): ScanGame {
        val directory = File(root, name).apply { mkdirs() }
        File(directory, "arc.nsa").writeText("game-data")
        return ScanGame(name.substringAfterLast('/'), directory.absolutePath, engine, "arc.nsa")
    }

    private suspend fun add(vararg games: ScanGame) {
        GameLibraryFacade.registerGames(context) { it + games }
        GameLibraryRepository.awaitPendingWrites()
    }

    private suspend fun remove(game: ScanGame) {
        GameLibraryFacade.removeGame(context, game.uri)
        cleanupDeletedGame(context, game)
    }

    private suspend fun play(key: String, id: String, millis: Long) {
        val database = GamePlaytimeDatabase.get(context)
        database.records().upsert(listOf(PlaytimeRecordEntity(id, "s-$id", key, millis, 1_000L, 1_000L, 1_000L + millis)))
        database.days().upsert(listOf(PlaytimeDayEntity(id, key, 1L, millis)))
    }

    private suspend fun writeNotes(uri: String, text: String) {
        GameNotesStore.submitText(context, uri, text)
        notesOf(uri)
    }

    private suspend fun notesOf(uri: String) = GameNotesStore.current(context, GameDataKeys.of(context, uri).notes).text

    private suspend fun guideOf(uri: String) = LocalGuideStore.observe(context, uri).first().guide?.fileName

    private suspend fun importGuide(game: ScanGame, name: String) {
        val file = File(game.uri, name).apply { writeText("攻略 $name") }
        val result = LocalGuideStore.import(context, game.uri, LocalGuideCandidate(name, file.length(), file.absolutePath))
        assertTrue(result is LocalGuideImport.Success)
    }

    private fun font(uri: String) = PerGameSettingsStore.getStr(context, uri, PerGameSettingsStore.F_DEFAULT_FONT)

    private suspend fun playtime(uri: String) = GamePlaytimeRepository.observe(context, uri).first().totalMillis

    private fun saves(game: ScanGame) = checkNotNull(GameSaveManager(context).appManagedSaveDirectory(game))

    private fun writeSave(game: ScanGame, text: String) =
        File(saves(game), "save1.dat").apply { parentFile!!.mkdirs(); writeText(text) }

    private suspend fun linkedTo(uri: String) = GameDossiers.list(context).single { it.linked && it.game.uri == uri }

    private fun current(uri: String) = GameLibraryFacade.loadGames(context).single { it.uri == uri }

    private fun <T> DossierResult<T>.value(): T = when (this) {
        is DossierResult.Success -> value
        is DossierResult.Failure -> throw AssertionError("unexpected $error")
    }

    private fun DossierResult<*>.error() = (this as DossierResult.Failure).error

    /** 一款积累了全部应用管理数据的游戏。 */
    private suspend fun playedGame(name: String): ScanGame {
        val cover = File(persistentCoverDir(context).apply { mkdirs() }, "dossier-$name.jpg".replace('/', '_'))
            .apply { writeText("cover") }
        val game = game(name).copy(
            title = "自定义名称", coverUri = Uri.fromFile(cover).toString(), coverSource = "custom", vndbId = "v1",
            launchFile = "0.txt", openTime = 5_000L,
        )
        add(game)
        play(game.uri, "r-$name", 60_000L)
        PerGameSettingsStore.setStr(context, game.uri, PerGameSettingsStore.F_DEFAULT_FONT, "font-a")
        writeNotes(game.uri, "心得")
        writeSave(game, "saved")
        return game
    }

    /** 仅在 `-e dossier_ui_fixture true` 时运行，留下一组数据供界面检查：离线、已关联、路径失效与存在冲突的游戏。 */
    @Test
    fun seedUiFixture() = runBlocking {
        assumeTrue(keepsFixture)
        val old = playedGame("seed/旧目录")
        remove(old)
        val broken = playedGame("seed/被移走的游戏").let { it.copy(title = "被移走的游戏", vndbId = "v3") }
        GameLibraryFacade.updateGames(context) { games -> games.map { if (it.uri == broken.uri) broken else it } }
        File(broken.uri).deleteRecursively()
        val live = playedGame("seed/新目录").copy(title = "新位置的游戏", vndbId = "v2", launchFile = "1.txt")
        GameLibraryFacade.updateGames(context) { games -> games.map { if (it.uri == live.uri) live else it } }
        writeNotes(live.uri, "新的心得")
        add(game("seed/另一款游戏"))
        GameLibraryRepository.awaitPendingWrites()
        GameLibraryRepository.flushPrefsMirrorForTest(context)
    }

    @Test
    fun upgradedLibraryGetsStableIdsAndRecoversOrphanedPlaytime() = runBlocking {
        val existing = game("existing")
        // 模拟从 v6 升级：库里有游戏，档案表为空；另有一款早已移除的游戏留下了时长。
        GameLibraryDatabase.get(context).gameLibraryDao().upsertGames(listOf(GameEntity.from(existing, 1L, 1L)))
        play("/storage/emulated/0/games/早已移除", "orphan", 30_000L)
        GameLibraryRepository.resetMigrationForTest(false)
        GameLibraryFacade.resetCachesForTest()
        GameLibraryRepository.ensureMigrated(context)
        GameDossiers.adoptOrphans(context)

        val dossiers = GameDossiers.list(context)
        val linked = dossiers.single { it.linked }
        assertEquals(existing.uri, linked.game.uri)
        val orphan = dossiers.single { !it.linked }
        assertEquals("早已移除", orphan.game.title)
        assertEquals(30_000L, orphan.playtimeMillis)

        // 再次启动不会重复建档，id 也不变。
        GameLibraryRepository.resetMigrationForTest(false)
        GameLibraryRepository.ensureMigrated(context)
        GameDossiers.adoptOrphans(context)
        assertEquals(dossiers.map { it.id }.toSet(), GameDossiers.list(context).map { it.id }.toSet())

        // 恢复备份：数据库不在备份内，只剩镜像。
        GameLibraryRepository.flushPrefsMirrorForTest(context)
        GameLibraryDatabase.get(context).openHelper.writableDatabase.run {
            execSQL("DELETE FROM games")
            execSQL("DELETE FROM game_dossiers")
        }
        GameLibraryRepository.resetMigrationForTest(false)
        GameLibraryFacade.resetCachesForTest()
        assertEquals(dossiers.map { it.id }.toSet(), GameDossiers.list(context).map { it.id }.toSet())
        assertEquals(linked.id, linkedTo(existing.uri).id)
    }

    @Test
    fun failedCoverWriteKeepsTheFileReferencedByAQueuedRename() = runBlocking {
        val game = game("race/Cover")
        add(game)
        GameDossiers.refreshRetainedCovers(context)
        val db = GameLibraryDatabase.get(context)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER reject_cover BEFORE UPDATE OF cover_uri ON games " +
            "WHEN NEW.cover_uri IS NOT NULL AND NEW.custom_title IS NULL BEGIN SELECT RAISE(ABORT, 'reject cover'); END")
        val release = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<Unit>()
        GameLibraryRepository.post(context) {
            blocked.complete(Unit)
            release.await()
        }
        val bytes = byteArrayOf(1, 2, 3, 4)
        var file: File? = null
        try {
            withTimeout(10_000L) { blocked.await() }
            val save = async(Dispatchers.IO) {
                VndbCoverService.saveCustomCoverFromStream(context, game, "png", { ByteArrayInputStream(bytes) })
            }
            withTimeout(10_000L) {
                while (GameLibraryFacade.findCachedGame(game.uri)?.coverUri == null) delay(10)
            }
            val uri = requireNotNull(current(game.uri).coverUri)
            val target = File(requireNotNull(Uri.parse(uri).path))
            file = target
            GameLibraryFacade.editGameTitles(context, game.uri, GameTitleEdit(null, "Renamed", emptyMap()))
            release.complete(Unit)
            assertNull(withTimeout(10_000L) { save.await() })
            GameLibraryRepository.awaitPendingWrites()
            val persisted = db.gameLibraryDao().libraryWithTitles().single().toModel()
            assertEquals("Renamed", persisted.titles.custom)
            assertEquals(uri, persisted.coverUri)
            assertTrue(target.readBytes().contentEquals(bytes))

            // 离库后引用只在档案里，不能依赖异步刷新的封面缓存判断。
            GameLibraryFacade.removeGame(context, game.uri)
            GameLibraryRepository.awaitPendingWrites()
            assertNull(db.gameLibraryDao().getGameByUri(game.uri))
            assertEquals(uri, db.gameDossierDao().detached().single { it.lastUri == game.uri }.coverUri)
            GameLibraryFacade.evictUnusedCover(context, uri) { error("Offline dossier still owns this cover") }
        } finally {
            release.complete(Unit)
            sql.execSQL("DROP TRIGGER IF EXISTS reject_cover")
            file?.delete()
        }
    }

    @Test
    fun rollbackReimportKeepsNewManualNamesAndParksConflictingOfflineProfile() = runBlocking {
        val old = game("rollback/Game").copy(titles = GameTitles(custom = "离线名称"))
        add(old)
        val id = linkedTo(old.uri).id
        remove(old)
        GameLibraryRepository.flushPrefsMirrorForTest(context)

        // 模拟回退至仅有名称的测试版，重新扫描同一路径并写入新的手动译名。
        val edited = old.copy(titles = GameTitles(localized = mapOf(
            GameTitleLanguage.ENGLISH to GameLocalizedTitle("First", "New edit", "vndb"),
        )))
        val db = GameLibraryDatabase.get(context)
        db.openHelper.writableDatabase.execSQL("DELETE FROM game_dossiers")
        db.gameLibraryDao().upsertGames(listOf(GameEntity.from(edited, 1, 2)))
        db.gameLibraryDao().insertTitles(edited.titles.rows(edited.uri))
        GameLibraryRepository.resetMigrationForTest(false)
        GameLibraryFacade.resetCachesForTest()
        GameLibraryRepository.ensureMigrated(context)

        assertEquals(id, linkedTo(edited.uri).id)
        assertEquals(edited.titles, current(edited.uri).titles)
        assertEquals(setOf(edited.uri), GameLibraryRepository.searchGameUrisConsistent(context, "New edit"))
        assertEquals(old.titles, GameDossiers.list(context).single { !it.linked }.game.titles)
    }

    @Test
    fun multilingualProfileSurvivesRemovalReattachmentRelinkAndUnlink() = runBlocking {
        val names = GameTitles(
            custom = "自定义", language = GameTitleLanguage.ENGLISH, legacy = "升级前",
            localized = mapOf(
                GameTitleLanguage.ENGLISH to GameLocalizedTitle("First", "Mine", "nextmoe", alternatives = listOf("Alias")),
                GameTitleLanguage.JAPANESE to GameLocalizedTitle("原題", source = "vndb"),
            ),
        )
        val original = game("old/Game").copy(titles = names, openTime = 123L)
        add(original)
        val id = linkedTo(original.uri).id
        remove(original)
        assertEquals(names, GameDossiers.details(context, id).value().dossier.game.titles)
        GameLibraryFacade.loadRecentGames(context)
        add(original.copy(titles = GameTitles.Empty, openTime = 0L))
        assertEquals(names, GameLibraryFacade.loadRecentGames(context).single().titles)
        assertEquals(names, GameLibraryRepository.loadGames(context).single().titles)
        remove(original)

        val moved = game("new/Game").copy(titles = GameTitles(custom = "另一份"))
        add(moved)
        val other = linkedTo(moved.uri).id
        val generation = GameLibraryFacade.bindingRevision(moved.uri).entryGeneration
        val preview = GameDossiers.preview(context, id, moved.uri).value()
        assertEquals(setOf(DossierField.PROFILE), preview.conflicts)
        GameDossiers.link(context, id, moved.uri, mapOf(DossierField.PROFILE to DossierSide.DOSSIER), other).value()
        assertEquals(moved.titles, GameDossiers.details(context, other).value().dossier.game.titles)
        assertEquals(names, current(moved.uri).titles)
        assertEquals(names, GameLibraryRepository.loadGames(context).single().titles)
        assertEquals(setOf(moved.uri), GameLibraryRepository.searchGameUrisConsistent(context, "Alias"))
        assertNull(GameLibraryFacade.commitCoverUpdate(context, moved.uri, generation) { it.copy(coverUri = "stale") }.game)
        GameLibraryFacade.editGameTitles(context, moved.uri, GameTitleEdit(null, "排队中的改名", emptyMap()), generation)
        assertEquals(names, current(moved.uri).titles)
        val relinked = GameLibraryFacade.bindingRevision(moved.uri).entryGeneration
        GameDossiers.unlink(context, id).value()
        assertNotEquals(relinked, GameLibraryFacade.bindingRevision(moved.uri).entryGeneration)
        assertEquals(GameTitles.Empty, GameLibraryRepository.loadGames(context).single().titles)
        assertTrue(GameLibraryRepository.searchGameUrisConsistent(context, "Alias").isEmpty())
        assertEquals(names, GameDossiers.details(context, id).value().dossier.game.titles)
    }

    @Test
    fun removedGameKeepsItsDossierAndMovedCopyCanTakeEverythingBack() = runBlocking {
        val old = playedGame("old/Game")
        val id = linkedTo(old.uri).id
        val gameFile = File(old.uri, "arc.nsa")
        remove(old)

        val detached = GameDossiers.details(context, id).value()
        assertFalse(detached.dossier.linked)
        assertEquals("自定义名称", detached.dossier.game.title)
        assertEquals(60_000L, detached.history.totalMillis)
        assertEquals(1, detached.settingCount)
        assertEquals("心得", detached.notes.text)
        assertEquals(1, detached.saveCount)
        assertFalse(saves(old).exists())
        assertEquals("game-data", gameFile.readText())

        val moved = game("renamed/New Name")
        add(moved)
        assertNotEquals(id, linkedTo(moved.uri).id)
        assertEquals(0L, linkedTo(moved.uri).playtimeMillis)
        assertNull(current(moved.uri).coverUri)

        val preview = GameDossiers.preview(context, id, moved.uri).value()
        assertTrue(preview.conflicts.isEmpty())
        assertEquals(
            setOf(DossierField.PROFILE, DossierField.SETTINGS, DossierField.NOTES, DossierField.SAVES), preview.restores,
        )
        GameDossiers.link(context, id, moved.uri, emptyMap()).value()

        val linked = linkedTo(moved.uri)
        assertEquals(id, linked.id)
        assertEquals(60_000L, linked.playtimeMillis)
        assertFalse(linked.incomplete)
        val restored = current(moved.uri)
        assertEquals("自定义名称", restored.title)
        assertEquals("v1", restored.vndbId)
        assertEquals("0.txt", restored.launchFile)
        assertEquals(old.coverUri, restored.coverUri)
        assertEquals(5_000L, restored.openTime)
        assertEquals("font-a", PerGameSettingsStore.getStr(context, moved.uri, PerGameSettingsStore.F_DEFAULT_FONT))
        assertEquals("心得", GameNotesStore.observe(context, moved.uri).first().text)
        assertEquals("saved", File(saves(moved), "save1.dat").readText())
        // 新条目自带的空档案没有保留价值，不留在列表里。
        assertEquals(listOf(id), GameDossiers.list(context).map { it.id })
        // 重新加载后仍然一致，说明资料已经落库而不只在缓存里。
        GameLibraryFacade.resetCachesForTest()
        assertEquals(restored, current(moved.uri))
        assertEquals(DossierError.IN_USE, GameDossiers.link(context, id, moved.uri, emptyMap()).error())
        assertEquals(60_000L, linkedTo(moved.uri).playtimeMillis)
        // 数据仍按原路径存放，但属于换了位置的这份档案；原路径上再放一款游戏读不到它。
        add(game("old/Game"))
        assertNull(font(old.uri))
        assertEquals("", notesOf(old.uri))
        assertEquals(0L, playtime(old.uri))
        assertEquals("font-a", font(moved.uri))
        assertEquals("心得", notesOf(moved.uri))
        assertEquals(60_000L, playtime(moved.uri))
    }

    /** 这两种引擎的存档在内部 files 目录，应用进程经符号链接 `/data/user/0` 访问；其余用例只覆盖外部存储。 */
    @Test
    fun internalSavesFollowTheDossierThroughRemovalAndRelink() = runBlocking {
        for (engine in listOf(EngineType.KIRIKIRI, EngineType.CMVS)) {
            val old = game("internal/$engine", engine)
            add(old)
            PerGameSettingsStore.setBool(context, old.uri, PerGameSettingsStore.F_SCOPED_SAVE_DIR, true)
            val id = linkedTo(old.uri).id
            writeSave(old, "saved-$engine")
            // 中断导入留下的同级备份也要一起收走、一起放回。
            val sibling = File(saves(old).path + ".import_backup_retained/old.dat")
                .apply { parentFile!!.mkdirs(); writeText("backup") }
            remove(old)
            // CMVS 定位存档时会重建空目录，只核对没有文件留下。
            assertFalse(DossierSaveVault.holdsFiles(saves(old)))
            assertFalse(sibling.exists())
            assertEquals(engine.name, DossierData(context).saves.vault.saves(id).single().engine)

            val moved = game("internal/$engine-moved", engine)
            add(moved)
            GameDossiers.link(context, id, moved.uri, emptyMap()).value()
            assertFalse(linkedTo(moved.uri).incomplete)
            assertEquals("saved-$engine", File(saves(moved), "save1.dat").readText())
            assertEquals("backup", File(saves(moved).path + ".import_backup_retained/old.dat").readText())
            assertTrue(DossierData(context).saves.vault.saves(id).isEmpty())
        }
    }

    @Test
    fun reimportingTheSamePathRestoresTheDossierAutomatically() = runBlocking {
        val original = playedGame("same/Game")
        val id = linkedTo(original.uri).id
        remove(original)
        add(game("same/Game"))
        // 存档在后台放回；直接等同一流程完成。
        GameDossiers.onLibraryReady(context)
        repeat(50) { if (File(saves(original), "save1.dat").exists()) return@repeat else Thread.sleep(100) }

        assertEquals(id, linkedTo(original.uri).id)
        assertEquals("自定义名称", current(original.uri).title)
        assertEquals("0.txt", current(original.uri).launchFile)
        assertEquals("font-a", PerGameSettingsStore.getStr(context, original.uri, PerGameSettingsStore.F_DEFAULT_FONT))
        assertEquals("saved", File(saves(original), "save1.dat").readText())
    }

    @Test
    fun conflictsNeedAChoiceAndTheLosingSideSurvives() = runBlocking {
        val old = playedGame("first/Alpha")
        val id = linkedTo(old.uri).id
        remove(old)
        val live = playedGame("second/Beta").let { it.copy(title = "当前名称", vndbId = "v2", launchFile = "1.txt") }
        GameLibraryFacade.updateGames(context) { games -> games.map { if (it.uri == live.uri) live else it } }
        PerGameSettingsStore.setStr(context, live.uri, PerGameSettingsStore.F_DEFAULT_FONT, "font-b")
        writeNotes(live.uri, "新的心得")
        writeSave(live, "current")

        val conflicts = GameDossiers.preview(context, id, live.uri).value().conflicts
        assertEquals(setOf(DossierField.PROFILE, DossierField.SETTINGS, DossierField.NOTES, DossierField.SAVES), conflicts)
        assertEquals(DossierError.UNRESOLVED_CONFLICT, GameDossiers.link(context, id, live.uri, emptyMap()).error())
        assertEquals("当前名称", current(live.uri).title)
        assertEquals("current", File(saves(live), "save1.dat").readText())

        GameDossiers.link(
            context, id, live.uri,
            mapOf(
                DossierField.PROFILE to DossierSide.DOSSIER, DossierField.SETTINGS to DossierSide.GAME,
                DossierField.NOTES to DossierSide.GAME, DossierField.SAVES to DossierSide.DOSSIER,
            ),
        ).value()

        assertEquals("自定义名称", current(live.uri).title)
        assertEquals("v1", current(live.uri).vndbId)
        assertEquals("1.txt", current(live.uri).launchFile)
        assertEquals("font-b", PerGameSettingsStore.getStr(context, live.uri, PerGameSettingsStore.F_DEFAULT_FONT))
        assertEquals("新的心得", notesOf(live.uri))
        assertEquals("saved", File(saves(live), "save1.dat").readText())
        // 两边各玩 60 秒：合并一次，不多不少。
        assertEquals(120_000L, linkedTo(live.uri).playtimeMillis)

        val replaced = GameDossiers.list(context).single { !it.linked }
        assertTrue(replaced.replaced)
        assertEquals("当前名称", replaced.game.title)
        assertEquals("0.txt", replaced.game.launchFile)
        assertEquals(0L, replaced.playtimeMillis)
        val details = GameDossiers.details(context, replaced.id).value()
        assertEquals("心得", details.notes.text)
        assertEquals(1, details.settingCount)
        assertEquals("current", DossierData(context).saves.vault.saves(replaced.id).single().data.resolve("save1.dat").readText())
    }

    @Test
    fun unlinkingAWrongMatchReturnsEverythingToTheDossier() = runBlocking {
        val game = playedGame("wrong/Match")
        val id = linkedTo(game.uri).id
        GameDossiers.unlink(context, id).value()

        val fresh = linkedTo(game.uri)
        assertNotEquals(id, fresh.id)
        assertEquals(0L, fresh.playtimeMillis)
        assertEquals("Match", current(game.uri).title)
        assertNull(current(game.uri).vndbId)
        assertNull(current(game.uri).launchFile)
        assertFalse(PerGameSettingsStore.hasOverride(context, game.uri))
        assertFalse(File(saves(game), "save1.dat").exists())
        val details = GameDossiers.details(context, id).value()
        assertEquals(60_000L, details.history.totalMillis)
        assertEquals(1, details.saveCount)

        // 同一路径重新进库也不会自动接回被解除的档案。
        remove(current(game.uri))
        add(game("wrong/Match"))
        assertNotEquals(id, linkedTo(game.uri).id)

        GameDossiers.link(context, id, game.uri, emptyMap()).value()
        assertEquals(id, linkedTo(game.uri).id)
        assertEquals("saved", File(saves(game), "save1.dat").readText())
        assertEquals(60_000L, linkedTo(game.uri).playtimeMillis)
    }

    /** 旧版本的数据都以路径为键：升级后原样读到，不改写任何文件，重复启动结果不变。 */
    @Test
    fun upgradeFromAnOlderVersionReadsExistingDataUntouched() = runBlocking {
        val game = game("upgrade/Game")
        GameLibraryDatabase.get(context).gameLibraryDao().upsertGames(listOf(GameEntity.from(game, 1L, 1L)))
        play(game.uri, "legacy", 45_000L)
        PerGameSettingsStore.setStr(context, game.uri, PerGameSettingsStore.F_DEFAULT_FONT, "font-old")
        writeNotes(game.uri, "旧心得")
        importGuide(game, "old.txt")
        GameLibraryRepository.awaitPendingWrites()
        fun files() = listOf("game_notes", "game_guides").flatMap { File(context.filesDir, it).listFiles().orEmpty().toList() }
            .associate { it.name to (it.readText() to it.lastModified()) }
        fun overrides() = context.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, Context.MODE_PRIVATE).all
        val filesBefore = files()
        val overridesBefore = overrides()
        assertEquals(0, GameLibraryDatabase.get(context).gameDossierDao().count())

        repeat(2) {
            GameLibraryRepository.resetMigrationForTest(false)
            GameDataKeys.resetForTest()
            GameLibraryFacade.resetCachesForTest()
            GameLibraryRepository.ensureMigrated(context)
            GameDossiers.adoptOrphans(context)
            val only = GameDossiers.list(context).single()
            assertTrue(only.linked)
            assertEquals(45_000L, only.playtimeMillis)
            assertEquals(45_000L, playtime(game.uri))
            assertEquals("font-old", font(game.uri))
            assertEquals("旧心得", notesOf(game.uri))
            assertEquals("old.txt", guideOf(game.uri))
        }
        assertEquals(filesBefore, files())
        assertEquals(overridesBefore, overrides())
        assertTrue(context.getSharedPreferences(GameDataKeyAliases.PREFS, Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun anotherEngineAtTheSamePathStartsCleanAndCanBeDeletedIndependently() = runBlocking {
        val old = playedGame("swap/Game")
        importGuide(old, "first.txt")
        val oldId = linkedTo(old.uri).id
        remove(old)
        val new = game("swap/Game", EngineType.KIRIKIRI)
        add(new)
        val newId = linkedTo(new.uri).id
        assertNotEquals(oldId, newId)
        assertNull(font(new.uri))
        assertEquals("", notesOf(new.uri))
        assertNull(guideOf(new.uri))
        assertEquals(0L, playtime(new.uri))
        // 引擎子进程按对照表读取，同样看不到旧设置。
        assertNotEquals(new.uri, GameDataKeyAliases.settingsKey(context, new.uri))

        PerGameSettingsStore.setStr(context, new.uri, PerGameSettingsStore.F_DEFAULT_FONT, "font-new")
        writeNotes(new.uri, "新游戏")
        importGuide(new, "second.txt")
        play(GameDataKeys.of(context, new.uri).playtime, "new-record", 7_000L)
        val details = GameDossiers.details(context, oldId).value()
        assertEquals("心得", details.notes.text)
        assertEquals("first.txt", details.guide?.fileName)
        assertEquals(60_000L, details.history.totalMillis)
        assertEquals(1, details.settingCount)

        // 新游戏刚移出库时迟到的写入仍归它自己，不会落进以路径为键的旧档案。
        remove(new)
        writeNotes(new.uri, "移除后补写")
        assertEquals("移除后补写", GameDossiers.details(context, newId).value().notes.text)
        assertEquals("心得", GameDossiers.details(context, oldId).value().notes.text)
        add(new)
        assertEquals(newId, linkedTo(new.uri).id)
        writeNotes(new.uri, "新游戏")

        GameDossiers.delete(context, oldId).value()
        assertEquals("font-new", font(new.uri))
        assertEquals("新游戏", notesOf(new.uri))
        assertEquals("second.txt", guideOf(new.uri))
        assertEquals(7_000L, playtime(new.uri))
        assertEquals(listOf(newId), GameDossiers.list(context).map { it.id })
    }

    @Test
    fun brokenPathCanBeRelinkedButReachableGameKeepsItsDossier() = runBlocking {
        val old = playedGame("before/Folder")
        val id = linkedTo(old.uri).id
        // 建档之后又改过的资料也要带走，而不是建档时的快照。
        GameLibraryFacade.updateGames(context) { games ->
            games.map { if (it.uri == old.uri) it.copy(title = "后来改的名称", launchFile = "2.txt") else it }
        }
        val other = game("somewhere/Else")
        add(other)
        assertTrue(GameDossiers.candidates(context, other.uri).isEmpty())
        assertEquals(DossierError.IN_USE, GameDossiers.link(context, id, other.uri, emptyMap()).error())

        assertTrue(File(old.uri).renameTo(File(root, "before/Renamed")))
        val renamed = game("before/Renamed")
        add(renamed)
        val candidate = GameDossiers.candidates(context, renamed.uri).single()
        assertTrue(candidate.pathMissing)
        assertEquals("后来改的名称", GameDossiers.preview(context, id, renamed.uri).value().dossierTitle)
        GameDossiers.link(context, id, renamed.uri, emptyMap()).value()

        assertTrue(GameLibraryFacade.loadGames(context).none { it.uri == old.uri })
        assertEquals(id, linkedTo(renamed.uri).id)
        assertEquals("后来改的名称", current(renamed.uri).title)
        assertEquals("2.txt", current(renamed.uri).launchFile)
        assertEquals("saved", File(saves(renamed), "save1.dat").readText())
        assertEquals("game-data", File(renamed.uri, "arc.nsa").readText())
    }

    @Test
    fun detachedDossierExportsAndDeletesOnlyAppManagedData() = runBlocking {
        val game = playedGame("gone/Export")
        val inGameSave = File(game.uri, "save/own.dat").apply { parentFile!!.mkdirs(); writeText("mine") }
        val id = linkedTo(game.uri).id
        assertEquals(DossierError.IN_USE, GameDossiers.delete(context, id).error())
        remove(game)

        val zip = File(context.cacheDir, "dossier-export.zip")
        GameDossiers.export(context, id, Uri.fromFile(zip)).value()
        ZipFile(zip).use { file ->
            fun text(name: String) = file.getInputStream(checkNotNull(file.getEntry(name))).use { it.readBytes().decodeToString() }
            assertEquals(id, JSONObject(text("dossier.json")).getString("id"))
            assertEquals(60_000L, JSONObject(text("dossier.json")).getLong("playtime_ms"))
            assertEquals("saved", text("saves/1-ONS/data/save1.dat"))
            assertEquals("cover", text("cover.jpg"))
            assertNotNull(file.getEntry("settings.json"))
            assertNotNull(file.getEntry("notes.json"))
        }
        zip.delete()

        GameDossiers.delete(context, id).value()
        assertTrue(GameDossiers.list(context).isEmpty())
        assertTrue(GamePlaytimeRepository.totals(context).isEmpty())
        assertTrue(GameNotesStore.savedKeys(context).isEmpty())
        assertNull(managedCoverFile(context, game.coverUri))
        assertEquals("mine", inGameSave.readText())
        assertEquals("game-data", File(game.uri, "arc.nsa").readText())
    }

    /** 攻略副本删不掉时保留档案，排除故障后可以再删。 */
    @Test
    fun deletionKeepsTheDossierWhileTheGuideCannotBeRemoved() = runBlocking {
        val game = playedGame("stuck/Guide")
        importGuide(game, "guide.txt")
        val id = linkedTo(game.uri).id
        remove(game)
        // 元数据换成非空目录：攻略读不出来，删除也会失败。
        val meta = localGuideFile(context.filesDir, game.uri, "json")
        assertTrue(meta.delete())
        File(meta, "block").apply { parentFile!!.mkdirs(); writeText("x") }

        assertEquals(DossierError.STORAGE, GameDossiers.delete(context, id).error())
        assertEquals(listOf(id), GameDossiers.list(context).map { it.id })

        assertTrue(meta.deleteRecursively())
        GameDossiers.delete(context, id).value()
        assertTrue(GameDossiers.list(context).isEmpty())
    }

    /** 别的路径上没收完的存档与这款同名文件夹的游戏共用目录时，启动前要先收走。 */
    @Test
    fun launchSettlesAPendingCollectionFromAnotherPathSharingTheDirectory() = runBlocking {
        val live = game("here/Same")
        add(live)
        writeSave(live, "left-behind")
        val gone = game("there/Same")
        val row = GameDossierEntity.create("gone", gone, now = 1L, boundUri = null, detachedAt = 1L)
        GameLibraryDatabase.get(context).gameDossierDao().upsert(
            listOf(row.copy(pendingMoves = DossierMove.encode(DossierMove.parkSaves(gone.uri, "gone", gone)))),
        )

        assertTrue(GameDossiers.settleSaves(context, live))
        assertTrue(GameLibraryDatabase.get(context).gameDossierDao().pending().isEmpty())
        assertEquals("left-behind", DossierData(context).saves.vault.saves("gone").single().data.resolve("save1.dat").readText())
        // 当前游戏还在用这个目录，只复制、不移走。
        assertEquals("left-behind", File(saves(live), "save1.dat").readText())
    }

    /** 登记流程读过档案快照之后，删除要等条目发布完才能放弃自动接回，不能清掉它即将使用的数据。 */
    @Test
    fun deletionWaitsForARegistrationThatAlreadyReadTheDossier() = runBlocking {
        val game = playedGame("race/Game")
        val id = linkedTo(game.uri).id
        // 重扫找不到游戏时只转为离线。
        GameLibraryFacade.removeGame(context, game.uri)
        GameLibraryRepository.awaitPendingWrites()

        lateinit var deletion: Deferred<DossierResult<Unit>>
        val rebinding = AtomicReference<Thread>()
        fun waitingAtGate() = rebinding.get()?.let {
            it.state == Thread.State.BLOCKED &&
                it.stackTrace.firstOrNull()?.className?.endsWith(".GameLibraryWriteGate") == true
        } == true
        GameLibraryFacade.beforeRegistrationGateForTest = { rebinding.set(Thread.currentThread()) }
        try {
            GameLibraryFacade.registerGames(context) { current ->
                deletion = async(Dispatchers.IO) { GameDossiers.delete(context, id) }
                // 等到删除确实停在登记锁上；没有锁时它会直接做完。
                val deadline = System.nanoTime() + 30_000_000_000L
                while (!deletion.isCompleted && !waitingAtGate()) {
                    assertTrue("deletion never reached the gate", System.nanoTime() < deadline)
                    Thread.sleep(10)
                }
                assertFalse(deletion.isCompleted)
                current + game
            }
        } finally {
            GameLibraryFacade.beforeRegistrationGateForTest = null
        }

        assertEquals(DossierError.CHANGED, deletion.await().error())
        GameLibraryRepository.awaitPendingWrites()
        assertEquals(id, linkedTo(game.uri).id)
        assertEquals("font-a", font(game.uri))
        assertEquals("心得", notesOf(game.uri))
        assertEquals(60_000L, playtime(game.uri))
    }

    @Test
    fun deletedPlaytimeDoesNotComeBackFromAnOpenCheckpoint() = runBlocking {
        val game = playedGame("crashed/Game")
        val id = linkedTo(game.uri).id
        // 宿主异常退出会留下未关闭的检查点。
        PlaytimeCheckpointStore(context.noBackupFilesDir).write(
            PlaytimeRecordSnapshot(
                recordId = "crashed-session", sessionId = "crashed-session", gameUri = game.uri,
                durationMillis = 5_000L, sessionOrderMillis = 1_000L, closed = false, processId = 1,
            ),
        )
        remove(game)
        GameDossiers.delete(context, id).value()
        GamePlaytimeRepository.refresh(context)
        assertTrue(GamePlaytimeRepository.totals(context).isEmpty())
        GameDossiers.adoptOrphans(context)
        assertTrue(GameDossiers.list(context).isEmpty())
    }

    @Test
    fun deletingOneDossierKeepsSavesSharedWithAnotherDetachedOne() = runBlocking {
        val first = playedGame("one/Same")
        val second = playedGame("two/Same")
        val firstId = linkedTo(first.uri).id
        val secondId = linkedTo(second.uri).id
        // 重扫找不到游戏时只转为离线，存档留在原位置。
        GameLibraryFacade.removeGame(context, first.uri)
        GameLibraryFacade.removeGame(context, second.uri)
        GameLibraryRepository.awaitPendingWrites()

        GameDossiers.delete(context, firstId).value()
        assertEquals("saved", File(saves(second), "save1.dat").readText())
        assertEquals(1, GameDossiers.details(context, secondId).value().saveCount)
        GameDossiers.delete(context, secondId).value()
        assertFalse(DossierSaveVault.holdsFiles(saves(second)))
    }

    @Test
    fun settingsResetToDefaultsDoNotBlockLinking() = runBlocking {
        val old = playedGame("reset/Old")
        val id = linkedTo(old.uri).id
        remove(old)
        val live = game("reset/New")
        add(live)
        PerGameSettingsStore.setStr(context, live.uri, PerGameSettingsStore.F_DEFAULT_FONT, "font-b")
        PerGameSettingsStore.setStr(context, live.uri, PerGameSettingsStore.F_DEFAULT_FONT, null)
        GameDossiers.link(context, id, live.uri, emptyMap()).value()
        assertEquals("font-a", PerGameSettingsStore.getStr(context, live.uri, PerGameSettingsStore.F_DEFAULT_FONT))
        assertFalse(linkedTo(live.uri).incomplete)
    }
}
