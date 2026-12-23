package com.tyranor.next.core.game.storage

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.core.cover.CoverScrapeTaskManager
import com.tyranor.next.core.cover.NextMoeCoverService
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.dossier.DossierBackupCodec
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleEdit
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.game.scan.GameRootMatcher
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.settings.AppStorageNames
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机/模拟器 SQLite 实库迁移验证：
 * 覆盖 v2 至 v8（含两种并行的 v7 测试库）迁移至 v9，验证 Room schema 校验通过、索引建立、
 * `getRecentGames` / `getQuickLaunchGames` / `updateCover` 读写正常。
 */
@RunWith(AndroidJUnit4::class)
class GameLibraryDatabaseDeviceMigrationTest {

    private fun seedTitleV6(ctx: Context, dbName: String) {
        seedRawDatabase(
            ctx, dbName, 6, "897c37ef83c1cf83c989f4c0dd5f70d5",
            ", runtime_module_package TEXT, bangumi_id TEXT, hikarinagi_id TEXT, nextmoe_id TEXT",
            "CREATE INDEX index_games_runtime_module_package ON games(runtime_module_package)",
            "INSERT INTO games(uri,title,engine,launch_target,last_opened_at,discovered_at,updated_at,sort_title,sort_tag) " +
                "VALUES ('/games/Original','旧版标题','ONS','0.txt',100,1,1,'旧版标题','')",
            "/games/Original",
        )
    }

    @Test
    fun v6TitleRemainsRecoverableWithoutForcingCustomNameOrLanguage() {
        val dbName = registerDb("test_title_migration_v6_to_v9.db")
        val ctx = targetContext()
        seedTitleV6(ctx, dbName)
        openMigratedDb(ctx, dbName) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val game = dao.libraryWithTitles().single().toModel()
                assertEquals("旧版标题", game.titles.legacy)
                assertNull(game.titles.custom)
                assertNull(game.titles.language)
                assertTrue(game.titles.localized.isEmpty())
                dao.insertTitles(listOf(GameLocalizedTitleEntity(game.uri, "en", "Title", "My title", "vndb", false)))
                assertEquals("My title", dao.quickWithTitles().single().names.single().manual)
                assertEquals("Title", dao.recentWithTitles(1).single().names.single().scraped)
                dao.deleteGamesByUris(listOf(game.uri))
                db.openHelper.readableDatabase.query("SELECT * FROM game_localized_titles").use { assertEquals(0, it.count) }
            }
        }
    }

    @Test
    fun titleOnlyV7RetainsEditedAndScrapedValuesAndQuickLaunch() {
        val ctx = targetContext()
        val name = registerDb("test_title_only_v7_to_v9.db")
        seedTitleV6(ctx, name)
        upgradeRaw(ctx, name, 7) { db ->
            // R10 的 v7 没有档案表。使用当时的 DDL，不借用待测的迁移实现。
            db.execSQL("UPDATE room_master_table SET identity_hash = '0ebfc4b7d98a6e04a691b4553b58b6aa'")
            for (column in listOf("custom_title", "title_language", "legacy_title", "title_alias_keys")) {
                db.execSQL("ALTER TABLE games ADD COLUMN $column TEXT")
            }
            db.execSQL("UPDATE games SET custom_title='自定', title_language='en', title_alias_keys='alternate'")
            db.execSQL(
                "CREATE TABLE game_localized_titles (game_uri TEXT NOT NULL, language TEXT NOT NULL, " +
                    "scraped_title TEXT, manual_title TEXT, source TEXT, migrated INTEGER NOT NULL, " +
                    "PRIMARY KEY(game_uri, language), FOREIGN KEY(game_uri) REFERENCES games(uri) ON DELETE CASCADE)",
            )
            db.execSQL("INSERT INTO game_localized_titles VALUES('/games/Original','en','First\nAlternate','Mine','nextmoe',0)")
        }
        openConfiguredDbAsSingleton(ctx, name) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val titles = dao.quickWithTitles().single().toModel().titles
                assertEquals("自定", titles.custom)
                assertEquals(GameTitleLanguage.ENGLISH, titles.language)
                assertNull(titles.legacy)
                assertEquals(
                    GameLocalizedTitle("First", "Mine", "nextmoe", alternatives = listOf("Alternate")),
                    titles.localized[GameTitleLanguage.ENGLISH],
                )
                assertEquals(listOf("/games/Original"), dao.searchGameUris("alternate", "alternate"))
                assertEquals(0, db.gameDossierDao().count())
            }
        }
    }

    @Test
    fun offlineTitleBackupSurvivesV8RewritingTheSharedDossierMirror() {
        val app = targetContext()
        val prefsName = "test_dossier_title_rollback"
        val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val names = GameTitles(custom = "收藏", language = GameTitleLanguage.ENGLISH, localized = mapOf(
            GameTitleLanguage.ENGLISH to GameLocalizedTitle("One", "Mine", "nextmoe", alternatives = listOf("Two")),
        ))
        val game = ScanGame("Old", "/gone", EngineType.ONS, "0.txt", titles = names)
        val row = GameDossierEntity.create("offline", game, 1L, boundUri = null, detachedAt = 2L)
        val returned = GameDossierEntity.create(
            "returned", game.copy(title = "旧版标题", uri = "/games/Original"), 1L, boundUri = null, detachedAt = 2L,
        )
        try {
            openConfiguredDbAsSingleton(ctx, registerDb("test_before_v8_rollback.db")) { db ->
                runBlocking {
                    db.gameDossierDao().upsert(listOf(row, returned))
                    GameLibraryRepository.flushPrefsMirrorForTest(ctx)
                }
            }
            // 旧版保留档案 id，但重写 game 时只能输出前 16 列。
            val mirror = JSONArray(prefs.getString("game_dossiers", null)!!)
            for (i in 0 until mirror.length()) {
                val item = mirror.getJSONObject(i)
                item.put("game", item.getString("game").substringBeforeLast('\u0001'))
            }
            prefs.edit().putString("game_dossiers", mirror.toString()).commit()
            assertTrue(DossierBackupCodec.decode(mirror.toString()).all { it.toModel().titles.localized.isEmpty() })
            assertEquals(names, DossierBackupCodec.decode(
                mirror.toString(), GameLibraryRepository.dossierTitleBackup(ctx),
            ).single { it.dossierId == "offline" }.toModel().titles)

            val name = registerDb("test_after_v8_rollback.db")
            seedTitleV6(ctx, name)
            upgradeRaw(ctx, name, 8) { db ->
                GameLibraryDatabase.MIGRATION_6_7.migrate(db)
                GameLibraryDatabase.MIGRATION_7_8.migrate(db)
                for (id in listOf("offline", "unrelated", "returned")) {
                    db.execSQL(
                        "INSERT INTO game_dossiers (dossier_id, last_uri, playtime_key, settings_key, notes_key, guide_key, " +
                            "title, engine, launch_target, last_opened_at, created_at, updated_at) " +
                            "VALUES (?, '/gone', ?, ?, ?, ?, 'Old', 'ONS', '0.txt', 0, 1, 2)",
                        arrayOf(id, id, id, id, id),
                    )
                }
                db.execSQL("UPDATE game_dossiers SET bound_uri='/games/Original', last_uri='/games/Original', " +
                    "title='旧版标题' WHERE dossier_id='returned'")
            }
            openConfiguredDbAsSingleton(ctx, name) { db ->
                runBlocking {
                    val rows = db.gameDossierDao().all().associateBy { it.dossierId }
                    assertEquals(names, rows.getValue("offline").toModel().titles)
                    assertEquals(GameTitles(legacy = "Old"), rows.getValue("unrelated").toModel().titles)
                    assertEquals(names, db.gameLibraryDao().quickWithTitles().single().toModel().titles)
                    assertEquals(listOf("/games/Original"), db.gameLibraryDao().searchGameUris("Two", "two"))
                }
            }
        } finally {
            app.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun v8KeepsDetachedDossierAndItsIndependentDataKeys() {
        val ctx = targetContext()
        val name = registerDb("test_dossier_v8_to_v9.db")
        seedTitleV6(ctx, name)
        upgradeRaw(ctx, name, 8) { db ->
            GameLibraryDatabase.MIGRATION_6_7.migrate(db)
            GameLibraryDatabase.MIGRATION_7_8.migrate(db)
            db.execSQL(
                "INSERT INTO game_dossiers (dossier_id, last_uri, reattach_uri, playtime_key, settings_key, notes_key, " +
                    "guide_key, title, engine, launch_target, last_opened_at, created_at, updated_at) " +
                    "VALUES ('old','/gone','/gone','time','settings','notes','guide','旧档案','ONS','0.txt',0,1,2)",
            )
        }
        openConfiguredDbAsSingleton(ctx, name) { db ->
            runBlocking {
                val row = db.gameDossierDao().all().single()
                assertEquals("old", row.dossierId)
                assertEquals("/gone", row.reattachUri)
                assertEquals(GameKeys("time", "settings", "notes", "guide"), row.keys)
                assertEquals("旧档案", row.toModel().title)
                assertEquals(GameTitles(legacy = "旧档案"), row.toModel().titles)
                assertEquals("旧版标题", db.gameLibraryDao().libraryWithTitles().single().toModel().titles.legacy)
            }
        }
    }

    private val createdDbs = mutableListOf<String>()

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() {
        val ctx = targetContext()
        createdDbs.forEach { ctx.deleteDatabase(it) }
        createdDbs.clear()
    }

    @Test
    fun migrateV2ToV6PreservesExistingGamesRecentQuickLaunchAndAllowsBindingColumns() {
        val dbName = registerDb("test_game_library_migration_v2_to_v6.db")
        val context = targetContext()
        seedRawDatabase(
            context = context,
            dbName = dbName,
            version = 2,
            identityHash = "4e0b9494daafa4a8dbbe26bbfc4a60e7",
            extraGameColumnsSql = "",
            extraGameIndexSql = null,
            gameInsertSql = "INSERT INTO `games` (`uri`, `root_uri`, `title`, `engine`, `launch_target`, " +
                "`launch_file`, `cover_uri`, `cover_source`, `vndb_id`, `metadata_title`, " +
                "`external_module_alias`, `detected_renpy_version`, `last_opened_at`, " +
                "`discovered_at`, `updated_at`, `sort_title`, `sort_tag`) VALUES (" +
                "'content://games/v2_item', 'content://roots/1', 'Ever17', 'KIRIKIRI', " +
                "'data.xp3', NULL, NULL, NULL, 'v17', 'Ever17', NULL, NULL, 1000, 100, 200, 'ever17', '')",
            quickLaunchUri = "content://games/v2_item",
        )

        openMigratedDb(context, dbName) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val migrated = dao.getAllGames().single()
                assertEquals("content://games/v2_item", migrated.uri)
                assertEquals("v17", migrated.vndbId)
                assertNull(migrated.runtimeModulePackage)
                assertNull(migrated.bangumiId)
                assertNull(migrated.hikarinagiId)
                assertNull(migrated.nextmoeId)
                assertEquals(listOf("content://games/v2_item"), dao.getRecentGames(10).map { it.uri })
                assertEquals(listOf("content://games/v2_item"), dao.getQuickLaunchGames().map { it.uri })

                dao.updateCover(
                    uri = migrated.uri,
                    coverUri = null,
                    coverSource = null,
                    vndbId = "v17",
                    bangumiId = "4154",
                    hikarinagiId = "hkn-17",
                    nextmoeId = "207379",
                    metadataTitle = "Ever17",
                    updatedAt = 300L,
                )
                val updated = dao.getAllGames().single()
                assertEquals("4154", updated.bangumiId)
                assertEquals("hkn-17", updated.hikarinagiId)
                assertEquals("207379", updated.nextmoeId)
            }
        }
    }

    @Test
    fun migrateV3ToV6PreservesRuntimeModulePackageAndIndex() {
        val dbName = registerDb("test_game_library_migration_v3_to_v6.db")
        val context = targetContext()
        seedRawDatabase(
            context = context,
            dbName = dbName,
            version = 3,
            identityHash = "2bf5b4663d5a60f9d7d3fe2c3922a7a8",
            extraGameColumnsSql = ", `runtime_module_package` TEXT",
            extraGameIndexSql = "CREATE INDEX IF NOT EXISTS `index_games_runtime_module_package` ON `games` (`runtime_module_package`)",
            gameInsertSql = "INSERT INTO `games` (`uri`, `root_uri`, `title`, `engine`, `launch_target`, " +
                "`launch_file`, `cover_uri`, `cover_source`, `vndb_id`, `metadata_title`, " +
                "`external_module_alias`, `detected_renpy_version`, `runtime_module_package`, `last_opened_at`, " +
                "`discovered_at`, `updated_at`, `sort_title`, `sort_tag`) VALUES (" +
                "'content://games/v3_item', 'content://roots/1', 'PluginGame', 'RUNTIME_MODULE', " +
                "'DIR', NULL, NULL, NULL, 'v33', 'PluginGame', NULL, NULL, 'com.example.plugin', 2000, 100, 200, 'plugingame', '')",
            quickLaunchUri = "content://games/v3_item",
        )

        openMigratedDb(context, dbName) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val migrated = dao.getAllGames().single()
                assertEquals("com.example.plugin", migrated.runtimeModulePackage)
                assertEquals("v33", migrated.vndbId)
                assertNull(migrated.bangumiId)
                assertNull(migrated.hikarinagiId)
                assertNull(migrated.nextmoeId)
                assertEquals(listOf("content://games/v3_item"), dao.getRecentGames(10).map { it.uri })
                assertEquals(listOf("content://games/v3_item"), dao.getQuickLaunchGames().map { it.uri })
            }
            assertTrue(readGamesIndices(db).contains("index_games_runtime_module_package"))
        }
    }

    @Test
    fun migrateV4ToV6PreservesBangumiIdAndAddsHikarinagiAndNextMoe() {
        val dbName = registerDb("test_game_library_migration_v4_to_v6.db")
        val context = targetContext()
        seedRawDatabase(
            context = context,
            dbName = dbName,
            version = 4,
            identityHash = "76f2231337d640afdb301e00f6074c32",
            extraGameColumnsSql = ", `bangumi_id` TEXT, `runtime_module_package` TEXT",
            extraGameIndexSql = "CREATE INDEX IF NOT EXISTS `index_games_runtime_module_package` ON `games` (`runtime_module_package`)",
            gameInsertSql = "INSERT INTO `games` (`uri`, `root_uri`, `title`, `engine`, `launch_target`, " +
                "`launch_file`, `cover_uri`, `cover_source`, `vndb_id`, `bangumi_id`, `metadata_title`, " +
                "`external_module_alias`, `detected_renpy_version`, `runtime_module_package`, `last_opened_at`, " +
                "`discovered_at`, `updated_at`, `sort_title`, `sort_tag`) VALUES (" +
                "'content://games/v4_item', 'content://roots/1', 'CLANNAD', 'KIRIKIRI', " +
                "'data.xp3', NULL, NULL, NULL, 'v4', '4154', 'CLANNAD', NULL, NULL, NULL, 3000, 100, 200, 'clannad', '')",
            quickLaunchUri = "content://games/v4_item",
        )

        openMigratedDb(context, dbName) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val migrated = dao.getAllGames().single()
                assertEquals("4154", migrated.bangumiId)
                assertEquals("v4", migrated.vndbId)
                assertNull(migrated.hikarinagiId)
                assertNull(migrated.nextmoeId)
                assertEquals(listOf("content://games/v4_item"), dao.getRecentGames(10).map { it.uri })
                assertEquals(listOf("content://games/v4_item"), dao.getQuickLaunchGames().map { it.uri })
            }
        }
    }

    @Test
    fun migrateV5ToV6PreservesHikarinagiIdAndAddsNextMoe() {
        val dbName = registerDb("test_game_library_migration_v5_to_v6.db")
        val context = targetContext()
        seedRawDatabase(
            context = context,
            dbName = dbName,
            version = 5,
            identityHash = "27886b6e1425d8734b192b361b75780a",
            extraGameColumnsSql = ", `bangumi_id` TEXT, `hikarinagi_id` TEXT, `runtime_module_package` TEXT",
            extraGameIndexSql = "CREATE INDEX IF NOT EXISTS `index_games_runtime_module_package` ON `games` (`runtime_module_package`)",
            gameInsertSql = "INSERT INTO `games` (`uri`, `root_uri`, `title`, `engine`, `launch_target`, " +
                "`launch_file`, `cover_uri`, `cover_source`, `vndb_id`, `bangumi_id`, `hikarinagi_id`, `metadata_title`, " +
                "`external_module_alias`, `detected_renpy_version`, `runtime_module_package`, `last_opened_at`, " +
                "`discovered_at`, `updated_at`, `sort_title`, `sort_tag`) VALUES (" +
                "'content://games/v5_item', 'content://roots/1', 'Sakura', 'ARTEMIS', " +
                "'root.pfs', NULL, NULL, NULL, 'v562', '22459', 'hkn-562', 'Sakura', NULL, NULL, NULL, 4000, 100, 200, 'sakura', '')",
            quickLaunchUri = "content://games/v5_item",
        )

        openMigratedDb(context, dbName) { db ->
            runBlocking {
                val dao = db.gameLibraryDao()
                val migrated = dao.getAllGames().single()
                assertEquals("22459", migrated.bangumiId)
                assertEquals("hkn-562", migrated.hikarinagiId)
                assertNull(migrated.nextmoeId)
                assertEquals(listOf("content://games/v5_item"), dao.getRecentGames(10).map { it.uri })
                assertEquals(listOf("content://games/v5_item"), dao.getQuickLaunchGames().map { it.uri })
            }
        }
    }

    @Test
    fun migrateV1DestructiveAndDowngradeV99ToV6RecoverViaProductionEnsureMigrated() {
        val context = targetContext()
        runBlocking { GameLibraryRepository.flushPrefsMirrorForTest(context) }
        val prefs = context.getSharedPreferences(AppStorageNames.GAME_SCANNER_PREFS, Context.MODE_PRIVATE)
        val prevRoots = prefs.getString("scan_roots", null)
        val prevGames = prefs.getString("scan_games", null)
        val prevRecent = prefs.getString("recent_games", null)
        val prevQuick = prefs.getString("quick_launch", null)
        val prevFlag = prefs.getBoolean("storage_migration_v1_done", false)
        val prevMigrationDone = GameLibraryRepository.isMigrationDoneForTest()

        val sampleGame = ScanGame(
            title = "MirrorGame",
            uri = "file:///roots/main/mirror_game",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            coverUri = "file:///covers/mirror.webp",
            coverSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            vndbId = "v100",
            bangumiId = "200",
            hikarinagiId = "hkn-300",
            nextmoeId = "400",
            metadataTitle = "MirrorMeta",
            externalModuleAlias = "alias_m",
            detectedRenpyVersion = "8.5.3",
            runtimeModulePackage = "com.example.rt",
            launchFile = "boot.xp3",
            openTime = 5000L,
        )
        val mirrorGames = GameRecordCodec.serialize(listOf(sampleGame))
        val mirrorRecent = GameRecordCodec.serialize(listOf(sampleGame))
        val mirrorQuick = GameRecordCodec.serialize(listOf(sampleGame))

        try {
            // 1) v1 → v6 破坏性升级：走生产 GameLibraryRepository.ensureMigrated 入口完成首次迁移并置位标记
            val v1DbName = registerDb("test_game_library_v1_to_v6.db")
            object : SQLiteOpenHelper(context, v1DbName, null, 1) {
                override fun onCreate(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `legacy_v1` (`id` INTEGER PRIMARY KEY)")
                }
                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }.writableDatabase.close()

            prefs.edit()
                .putString("scan_roots", "file:///roots/main")
                .putString("scan_games", mirrorGames)
                .putString("recent_games", mirrorRecent)
                .putString("quick_launch", mirrorQuick)
                .putBoolean("storage_migration_v1_done", false)
                .commit()

            openConfiguredDbAsSingleton(context, v1DbName) { db ->
                GameLibraryRepository.resetMigrationForTest(false)
                runBlocking {
                    GameLibraryRepository.ensureMigrated(context)
                    assertTrue(prefs.getBoolean("storage_migration_v1_done", false))
                    assertTrue(GameLibraryRepository.isMigrationDoneForTest())
                    val dao = db.gameLibraryDao()
                    val entity = dao.getAllGames().single()
                    assertEquals("file:///roots/main", entity.rootUri)
                    assertEquals(sampleGame, entity.toModel())
                    assertEquals(listOf(sampleGame), dao.getRecentGames(10).map { it.toModel() })
                    assertEquals(listOf(sampleGame), dao.getQuickLaunchGames().map { it.toModel() })
                }
            }

            // 2) 降级（v99 → v6）破坏性重建 + 「已置位但库为空」自愈：
            //    storage_migration_v1_done 已为 true 且 DB countGames() == 0 时，ensureMigrated 须触发 repairNeeded 幂等重导入
            val downgradeDbName = registerDb("test_game_library_v99_to_v6.db")
            object : SQLiteOpenHelper(context, downgradeDbName, null, 99) {
                override fun onCreate(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `future_table` (`id` INTEGER PRIMARY KEY)")
                }
                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }.writableDatabase.close()

            prefs.edit().putBoolean("storage_migration_v1_done", true).commit()
            openConfiguredDbAsSingleton(context, downgradeDbName) { db ->
                GameLibraryRepository.resetMigrationForTest(false)
                runBlocking {
                    val dao = db.gameLibraryDao()
                    assertEquals(0, dao.countGames())
                    GameLibraryRepository.ensureMigrated(context)
                    val entity = dao.getAllGames().single()
                    assertEquals("file:///roots/main", entity.rootUri)
                    assertEquals(sampleGame, entity.toModel())
                    assertEquals(listOf(sampleGame), dao.getRecentGames(10).map { it.toModel() })
                    assertEquals(listOf(sampleGame), dao.getQuickLaunchGames().map { it.toModel() })

                    // 再次触发 ensureMigrated 仍幂等无重复
                    GameLibraryRepository.resetMigrationForTest(false)
                    GameLibraryRepository.ensureMigrated(context)
                    assertEquals(1, dao.countGames())
                }
            }
        } finally {
            prefs.edit().apply {
                if (prevRoots == null) remove("scan_roots") else putString("scan_roots", prevRoots)
                if (prevGames == null) remove("scan_games") else putString("scan_games", prevGames)
                if (prevRecent == null) remove("recent_games") else putString("recent_games", prevRecent)
                if (prevQuick == null) remove("quick_launch") else putString("quick_launch", prevQuick)
                putBoolean("storage_migration_v1_done", prevFlag)
            }.commit()
            GameLibraryRepository.resetMigrationForTest(prevMigrationDone)
            GameLibraryFacade.resetCachesForTest()
        }
    }

    @Test
    fun batchContinuesAfterOneFailedTitleTransactionAndCountsOnlyCommittedRows() {
        val app = targetContext()
        val testPrefs = mutableSetOf<String>()
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("batch_titles_test_$name".also { testPrefs.add(it) }, mode)
        }
        val migrated = GameLibraryRepository.isMigrationDoneForTest()
        val skip = GameLibraryFacade.skipPersistForTest
        val games = (1..3).map { ScanGame("Game$it", "/test/$it", EngineType.ONS, "0.txt",
            coverUri = "file:///cover$it.jpg", nextmoeId = it.toString()) }
        try {
            openConfiguredDbAsSingleton(ctx, registerDb("test_batch_title_rollback.db")) { db ->
                GameLibraryFacade.skipPersistForTest = false
                GameLibraryRepository.resetMigrationForTest(true)
                GameLibraryFacade.resetCachesForTest()
                runBlocking { db.gameLibraryDao().upsertGames(games.map { GameEntity.from(it, 1, 1) }) }
                db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_second BEFORE INSERT ON game_localized_titles " +
                    "WHEN NEW.game_uri = '/test/2' BEGIN SELECT RAISE(ABORT, 'test rollback'); END")
                AppSettingsStore.DEFAULT_COVER_SCRAPER_SOURCES.forEach { source ->
                    AppSettingsStore.setCoverScraperSourceEnabled(ctx, source, source == AppSettingsStore.COVER_SOURCE_NEXTMOE)
                }
                NextMoeCoverService.testHttpRoundTrip = { url, _ ->
                    val id = url.substringAfter("ids=").substringBefore('&')
                    HttpJsonResult(200, JSONObject("""{"items":[{"id":"$id","localized":{"en":{"value":"Translated $id"}}}]}"""))
                }
                assertTrue(CoverScrapeTaskManager.start(ctx, games))
                val finished = runBlocking { withTimeout(10_000L) { CoverScrapeTaskManager.state.first { !it.running } } }
                assertNull(finished.error)
                val result = requireNotNull(finished.result)
                assertEquals(2, result.titleCount)
                assertEquals(1, result.failedCount)
                assertEquals(0, result.updatedCount)
                assertEquals(0, result.skippedCount)
                val entries = runBlocking { db.gameLibraryDao().libraryWithTitles() }.associateBy { it.game.uri }
                assertEquals("Translated 1", entries.getValue("/test/1").names.single().scraped)
                assertTrue(entries.getValue("/test/2").names.isEmpty())
                assertEquals("Translated 3", entries.getValue("/test/3").names.single().scraped)
            }
        } finally {
            CoverScrapeTaskManager.resetForTest()
            NextMoeCoverService.testHttpRoundTrip = null
            GameLibraryFacade.skipPersistForTest = skip
            GameLibraryRepository.resetMigrationForTest(migrated)
            GameLibraryFacade.resetCachesForTest()
            testPrefs.forEach { app.deleteSharedPreferences(it) }
        }
    }

    @Test
    fun rollbackRestoresImportedEntryButRejectsLaterRegistrationAtTheSamePath() {
        val app = targetContext()
        val prefsName = "test_rollback_titles"
        val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val old = ScanGame("Folder", "/games/Folder", EngineType.ONS, "0.txt", nextmoeId = "53", titles = GameTitles(custom = "Player"))
        val backup = GameRecordCodec.serializeGame(old)
        try {
            val cases = listOf(Triple(10, "53", "53"), Triple(20, "53", "53"),
                Triple(10, "86", "53"), Triple(10, "86", null))
            for ((discovered, boundId, mirrorId) in cases) {
                val mirror = GameRecordCodec.serializeGame(old.copy(nextmoeId = mirrorId)).substringBeforeLast('\u0001')
                prefs.edit().putString("game_titles_v7", backup).putString("scan_games", mirror).commit()
                val name = registerDb("test_rollback_identity_${discovered}_${boundId}_$mirrorId.db")
                seedRawDatabase(ctx, name, 6, "897c37ef83c1cf83c989f4c0dd5f70d5",
                    ", runtime_module_package TEXT, bangumi_id TEXT, hikarinagi_id TEXT, nextmoe_id TEXT",
                    "CREATE INDEX index_games_runtime_module_package ON games(runtime_module_package)",
                    "INSERT INTO games(uri,root_uri,title,engine,launch_target,last_opened_at,discovered_at,updated_at,sort_title,sort_tag) " +
                        "VALUES ('/games/Folder','/games','Folder','ONS','0.txt',0,$discovered,21,'folder','')",
                    old.uri)
                SQLiteDatabase.openDatabase(ctx.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                    it.execSQL("INSERT INTO scan_roots(uri,added_at,last_scanned_at) VALUES ('/games',10,0)")
                    it.execSQL("UPDATE games SET nextmoe_id=? WHERE uri=?", arrayOf(boundId, old.uri))
                }
                openConfiguredDbAsSingleton(ctx, name) { db ->
                    val restored = runBlocking { db.gameLibraryDao().libraryWithTitles().single().toModel() }
                    assertEquals(boundId, restored.nextmoeId)
                    assertEquals(if (discovered == 10 && boundId == "53") "Player" else null, restored.titles.custom)
                }
            }
        } finally {
            app.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun manualEditWritesMirrorImmediatelyAndReplacementClearsOrphanTitles() {
        val app = targetContext()
        val prefsName = "test_game_titles_mirror"
        val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val migrated = GameLibraryRepository.isMigrationDoneForTest()
        val skip = GameLibraryFacade.skipPersistForTest
        val base = ScanGame("Folder", "/games/demo", EngineType.ONS, "0.txt")
        val edited = base.copy(titles = GameTitles(localized = mapOf(
            GameTitleLanguage.ENGLISH to GameLocalizedTitle(manual = "Personal title"),
        )))
        try {
            openConfiguredDbAsSingleton(ctx, registerDb("test_orphan_titles.db")) { db ->
                GameLibraryFacade.skipPersistForTest = false
                GameLibraryFacade.resetCachesForTest()
                GameLibraryRepository.resetMigrationForTest(true)
                val dao = db.gameLibraryDao()
                runBlocking {
                    dao.upsertGames(listOf(GameEntity.from(base, 3, 3)))
                    val edit = GameTitleEdit(null, null, mapOf(GameTitleLanguage.ENGLISH to "Personal title"))
                    GameLibraryFacade.editGameTitles(ctx, base.uri, edit)
                    GameLibraryRepository.cancelPendingMirrorAndAwaitWritesForTest()
                    val saved = prefs.getString("game_titles_v7", null).orEmpty()
                    assertEquals(edited.titles, GameRecordCodec.parse(saved).single().titles)
                    // 旧行尚在磁盘，但缓存已删；同 URI 重加不能继承旧子表或搜索键。
                    GameLibraryRepository.applyDiff(ctx, emptyList(), listOf(base))
                    assertTrue(dao.libraryWithTitles().single().names.isEmpty())
                    assertTrue(dao.searchGameUris("Personal", "personal").isEmpty())
                }
            }
        } finally {
            GameLibraryFacade.skipPersistForTest = skip
            GameLibraryFacade.resetCachesForTest()
            GameLibraryRepository.resetMigrationForTest(migrated)
            app.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun coverAndTitleCommitReportsRollbackAndCanRetryWithoutLosingTheOldCover() {
        val context = targetContext()
        val original = ScanGame("Folder", "/games/receipt", EngineType.ONS, "0.txt", coverUri = "file:///old.jpg")
        val changed = original.copy(coverUri = "file:///new.jpg", titles = GameTitles(localized = mapOf(
            GameTitleLanguage.SIMPLIFIED to GameLocalizedTitle("译名", source = "nextmoe", alternatives = listOf("别名")),
        )))
        val migrated = GameLibraryRepository.isMigrationDoneForTest()
        val skip = GameLibraryFacade.skipPersistForTest
        try {
            openConfiguredDbAsSingleton(context, registerDb("test_title_commit_rollback.db")) { db ->
                GameLibraryFacade.skipPersistForTest = false
                GameLibraryRepository.resetMigrationForTest(true)
                GameLibraryFacade.resetCachesForTest()
                runBlocking { db.gameLibraryDao().upsertGames(listOf(GameEntity.from(original, 1, 1))) }
                val sql = db.openHelper.writableDatabase
                sql.execSQL("CREATE TRIGGER reject_title BEFORE INSERT ON game_localized_titles " +
                    "BEGIN SELECT RAISE(ABORT, 'test rollback'); END")
                val rejected = GameLibraryFacade.commitCoverUpdate(context, original.uri) { changed }
                assertTrue(rejected.failed)
                assertNull(rejected.game)
                assertEquals(original, GameLibraryFacade.loadGames(context).single())
                sql.execSQL("DROP TRIGGER reject_title")
                // 已排队的改名只变更 custom，previous 仍然包含上一笔已回滚的译名。
                val renamed = changed.copy(titles = changed.titles.copy(custom = "My title"))
                runBlocking {
                    GameLibraryRepository.applyDiff(context, listOf(changed), listOf(renamed))
                    assertEquals(renamed, db.gameLibraryDao().libraryWithTitles().single().toModel())
                    assertEquals(listOf(original.uri), db.gameLibraryDao().searchGameUris("别名", "别名"))
                    GameLibraryRepository.applyDiff(context, listOf(renamed), listOf(original))
                }
                val committed = GameLibraryFacade.commitCoverUpdate(context, original.uri) { changed }
                assertEquals(changed, committed.game)
                assertEquals(changed, runBlocking { db.gameLibraryDao().libraryWithTitles().single().toModel() })
                val unchanged = GameLibraryFacade.commitCoverUpdate(context, original.uri) { it }
                assertTrue(!unchanged.failed && unchanged.game == null)
            }
        } finally {
            GameLibraryFacade.skipPersistForTest = skip
            GameLibraryRepository.resetMigrationForTest(migrated)
            GameLibraryFacade.resetCachesForTest()
        }
    }

    @Test
    fun facadeRepositoryAndPrefsMirrorRoundTripWithRealRoomPersistence() {
        val context = targetContext()
        runBlocking { GameLibraryRepository.flushPrefsMirrorForTest(context) }
        val prefs = context.getSharedPreferences(AppStorageNames.GAME_SCANNER_PREFS, Context.MODE_PRIVATE)
        val prevRoots = prefs.getString("scan_roots", null)
        val prevGames = prefs.getString("scan_games", null)
        val prevRecent = prefs.getString("recent_games", null)
        val prevQuick = prefs.getString("quick_launch", null)
        val prevFlag = prefs.getBoolean("storage_migration_v1_done", false)
        val prevSkipPersist = GameLibraryFacade.skipPersistForTest
        val prevMigrationDone = GameLibraryRepository.isMigrationDoneForTest()

        val testRoot = "file:///device_persist_test/root"
        val testGame = ScanGame(
            title = "PersistDeviceGame",
            uri = "$testRoot/game_1",
            engine = EngineType.ARTEMIS,
            launchTarget = "root.pfs",
            bangumiId = "4154",
            nextmoeId = "207379",
        )
        GameLibraryFacade.skipPersistForTest = false
        try {
            GameLibraryFacade.saveRoot(context, testRoot)
            GameLibraryFacade.updateGames(context) { current ->
                current.filterNot { it.uri == testGame.uri } + testGame
            }
            GameLibraryFacade.updateGameCoverMetadata(context, testGame.uri) { current ->
                current.copy(
                    coverUri = "file:///covers/persist_1.webp",
                    coverSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                    vndbId = "v562",
                    hikarinagiId = "hkn-562",
                    metadataTitle = "PersistMeta",
                )
            }
            runBlocking {
                GameLibraryRepository.flushPrefsMirrorForTest(context)
            }

            // 丢弃内存缓存强制从 Room DB 回源，验证全部 16 字段真实落库且 prefs 镜像同步写入
            GameLibraryFacade.resetCachesForTest()
            val reloaded = GameLibraryFacade.loadGames(context).firstOrNull { it.uri == testGame.uri }
            assertEquals("file:///covers/persist_1.webp", reloaded?.coverUri)
            assertEquals("v562", reloaded?.vndbId)
            assertEquals("4154", reloaded?.bangumiId)
            assertEquals("hkn-562", reloaded?.hikarinagiId)
            assertEquals("207379", reloaded?.nextmoeId)
            assertEquals("PersistMeta", reloaded?.metadataTitle)

            val mirroredGames = GameRecordCodec.parse(prefs.getString("scan_games", null).orEmpty())
            assertEquals(reloaded, mirroredGames.firstOrNull { it.uri == testGame.uri })
            assertTrue(GameLibraryFacade.loadRoots(context).contains(testRoot))
        } finally {
            runCatching { GameLibraryFacade.removeRootAndGames(context, android.net.Uri.parse(testRoot)) }
            runCatching { GameLibraryFacade.removeGame(context, testGame.uri) }
            runCatching {
                runBlocking {
                    GameLibraryRepository.flushPrefsMirrorForTest(context)
                }
            }
            prefs.edit().apply {
                if (prevRoots == null) remove("scan_roots") else putString("scan_roots", prevRoots)
                if (prevGames == null) remove("scan_games") else putString("scan_games", prevGames)
                if (prevRecent == null) remove("recent_games") else putString("recent_games", prevRecent)
                if (prevQuick == null) remove("quick_launch") else putString("quick_launch", prevQuick)
                putBoolean("storage_migration_v1_done", prevFlag)
            }.commit()
            GameLibraryFacade.skipPersistForTest = prevSkipPersist
            GameLibraryRepository.resetMigrationForTest(prevMigrationDone)
            GameLibraryFacade.resetCachesForTest()
        }
    }

    /** v7 只随测试包发布过：单一数据键要拆成四个键，没搬完的设置、书笺步骤按数据实际位置回指。 */
    @Test
    fun migrateV7SplitsTheSingleDataKeyWithoutLosingDossiers() {
        val dbName = registerDb("test_game_library_migration_v7_to_v9.db")
        val context = targetContext()
        seedRawDatabase(
            context = context,
            dbName = dbName,
            version = 5,
            identityHash = "27886b6e1425d8734b192b361b75780a",
            extraGameColumnsSql = ", `bangumi_id` TEXT, `hikarinagi_id` TEXT, `runtime_module_package` TEXT",
            extraGameIndexSql = "CREATE INDEX IF NOT EXISTS `index_games_runtime_module_package` ON `games` (`runtime_module_package`)",
            gameInsertSql = "INSERT INTO `games` (`uri`, `title`, `engine`, `launch_target`, `last_opened_at`, " +
                "`discovered_at`, `updated_at`, `sort_title`, `sort_tag`) VALUES (" +
                "'/games/live', 'Live', 'ONS', 'arc.nsa', 0, 100, 200, 'live', '')",
            quickLaunchUri = "/games/live",
        )
        upgradeRaw(context, dbName, 7) { db ->
            GameLibraryDatabase.MIGRATION_5_6.migrate(db)
            GameLibraryDatabase.MIGRATION_6_7.migrate(db)
            fun insert(id: String, bound: String?, key: String, moves: String?) = db.execSQL(
                "INSERT INTO `game_dossiers` (`dossier_id`, `bound_uri`, `data_key`, `last_uri`, `title`, `engine`, " +
                    "`launch_target`, `last_opened_at`, `created_at`, `pending_moves`, `updated_at`) " +
                    "VALUES (?, ?, ?, ?, 'T', 'ONS', 'arc.nsa', 0, 1, ?, 2)",
                arrayOf(id, bound, key, bound ?: key, moves),
            )
            insert("live", "/games/live", "/games/live", null)
            insert("gone", null, "/games/gone", null)
            insert(
                "parked", null, "dossier:parked",
                "[{\"store\":\"NOTES\",\"from\":\"/games/parked\",\"to\":\"dossier:parked\"}]",
            )
        }

        val db = Room.databaseBuilder(context, GameLibraryDatabase::class.java, dbName)
            .addMigrations(GameLibraryDatabase.MIGRATION_7_8, GameLibraryDatabase.MIGRATION_8_9)
            .build()
        try {
            runBlocking {
                val rows = db.gameDossierDao().all().associateBy { it.dossierId }
                assertEquals(3, rows.size)
                val live = rows.getValue("live")
                assertEquals(GameKeys.of("/games/live"), live.keys)
                assertEquals("/games/live", live.boundUri)
                assertNull(live.reattachUri)
                assertEquals("/games/gone", rows.getValue("gone").reattachUri)
                val parked = rows.getValue("parked")
                assertNull(parked.reattachUri)
                assertEquals("/games/parked", parked.notesKey)
                assertEquals("dossier:parked", parked.settingsKey)
                assertNull(parked.pendingMoves)
            }
        } finally {
            db.close()
        }
    }

    private fun upgradeRaw(context: Context, dbName: String, version: Int, block: (SupportSQLiteDatabase) -> Unit) {
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = block(db)
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(dbName).callback(callback).build(),
        )
        helper.writableDatabase
        helper.close()
    }

    private fun registerDb(name: String): String {
        createdDbs += name
        targetContext().deleteDatabase(name)
        return name
    }

    private fun openConfiguredDbAsSingleton(context: Context, dbName: String, block: (GameLibraryDatabase) -> Unit) {
        // 仅排空在途写并取消防抖 mirrorJob，不能写回 prefs 覆盖测试刚写入的迁移夹具
        runBlocking { GameLibraryRepository.cancelPendingMirrorAndAwaitWritesForTest() }
        val db = GameLibraryDatabase.buildWithProductionConfig(context, dbName)
        val previous = GameLibraryDatabase.replaceInstanceForTest(db)
        try {
            block(db)
        } finally {
            runCatching { runBlocking { GameLibraryRepository.cancelPendingMirrorAndAwaitWritesForTest() } }
            GameLibraryDatabase.replaceInstanceForTest(previous)
            db.close()
        }
    }

    private fun openMigratedDb(context: Context, dbName: String, block: (GameLibraryDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, GameLibraryDatabase::class.java, dbName)
            .addMigrations(
                GameLibraryDatabase.MIGRATION_2_3,
                GameLibraryDatabase.MIGRATION_3_4,
                GameLibraryDatabase.MIGRATION_4_5,
                GameLibraryDatabase.MIGRATION_5_6,
                GameLibraryDatabase.MIGRATION_6_7,
                GameLibraryDatabase.MIGRATION_7_8,
                GameLibraryDatabase.MIGRATION_8_9,
            )
            .build()
        try {
            block(db)
            // v7 只新增档案表；旧条目由启动流程补建档案，迁移本身不写入数据。
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM game_dossiers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        } finally {
            db.close()
        }
    }

    private fun readGamesIndices(db: GameLibraryDatabase): Set<String> {
        val indices = mutableSetOf<String>()
        db.openHelper.readableDatabase.query("PRAGMA index_list(`games`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) indices += cursor.getString(nameIdx)
            }
        }
        return indices
    }

    private fun seedRawDatabase(
        context: Context,
        dbName: String,
        version: Int,
        identityHash: String,
        extraGameColumnsSql: String,
        extraGameIndexSql: String?,
        gameInsertSql: String,
        quickLaunchUri: String,
    ) {
        object : SQLiteOpenHelper(context, dbName, null, version) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `games` (" +
                        "`uri` TEXT NOT NULL, `root_uri` TEXT, `title` TEXT NOT NULL, " +
                        "`engine` TEXT NOT NULL, `launch_target` TEXT NOT NULL, `launch_file` TEXT, " +
                        "`cover_uri` TEXT, `cover_source` TEXT, `vndb_id` TEXT, `metadata_title` TEXT, " +
                        "`external_module_alias` TEXT, `detected_renpy_version` TEXT" +
                        extraGameColumnsSql +
                        ", `last_opened_at` INTEGER NOT NULL, `discovered_at` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL, `sort_title` TEXT NOT NULL, `sort_tag` TEXT NOT NULL, " +
                        "PRIMARY KEY(`uri`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_root_uri` ON `games` (`root_uri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_engine` ON `games` (`engine`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_sort_title` ON `games` (`sort_title`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_last_opened_at` ON `games` (`last_opened_at`)")
                extraGameIndexSql?.let { db.execSQL(it) }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `scan_roots` (" +
                        "`uri` TEXT NOT NULL, `display_name` TEXT, `added_at` INTEGER NOT NULL, " +
                        "`scan_depth` INTEGER, `last_scanned_at` INTEGER NOT NULL, PRIMARY KEY(`uri`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `quick_launch` (" +
                        "`game_uri` TEXT NOT NULL, `slot_index` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`game_uri`), FOREIGN KEY(`game_uri`) REFERENCES `games`(`uri`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_quick_launch_slot_index` ON `quick_launch` (`slot_index`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `game_overrides` (" +
                        "`game_uri` TEXT NOT NULL, `kr_json` TEXT, `artemis_json` TEXT, `ons_json` TEXT, " +
                        "`tyrano_json` TEXT, `renpy_json` TEXT, `touchpad_json` TEXT, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`game_uri`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `engine_detection_cache` (" +
                        "`game_uri` TEXT NOT NULL, `engine` TEXT NOT NULL, `fingerprint_hash` TEXT, " +
                        "`artemis_version` TEXT, `artemis_success_version` TEXT, `renpy_version` TEXT, " +
                        "`rpgm_runtime` TEXT, `mkxpz_supported` INTEGER, `confidence` INTEGER NOT NULL, " +
                        "`reason` TEXT, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`game_uri`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_engine_detection_cache_engine` " +
                        "ON `engine_detection_cache` (`engine`)",
                )
                db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
                db.execSQL(
                    "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$identityHash')",
                )
                db.execSQL(gameInsertSql)
                db.execSQL(
                    "INSERT INTO `quick_launch` (`game_uri`, `slot_index`, `updated_at`) VALUES ('$quickLaunchUri', 0, 500)",
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }.writableDatabase.close()
    }
}
