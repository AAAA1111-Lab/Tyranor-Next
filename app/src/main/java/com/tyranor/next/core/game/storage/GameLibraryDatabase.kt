package com.tyranor.next.core.game.storage

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tyranor.next.core.game.dossier.DossierV7Row
import com.tyranor.next.core.game.dossier.upgradeV7Dossiers
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.settings.AppStorageNames

/**
 * 游戏库 Room 数据库单例。主进程专用；引擎子进程不访问本库。
 * - v2 新增 `game_overrides` / `engine_detection_cache`（迁移方案阶段 4/5）。
 * - v3 新增 `games.runtime_module_package`（第三方 APK 运行时模块绑定）。
 * - v4 新增 `games.bangumi_id`（Bangumi 条目绑定）。
 * - v5 新增 `games.hikarinagi_id`（Hikarinagi 条目绑定）。
 * - v6 新增 `games.nextmoe_id`（未萌 NextMoe 条目绑定）。
 * - v7 新增 `game_dossiers`（与路径无关的游戏档案；现有游戏的档案由启动流程补建）。只随测试包发布过。
 * - v8 `game_dossiers` 的单一数据键拆成时长、设置、书笺、攻略四个键，并单独记录可自动接回的原路径。
 * - v9 多语言名称、显示偏好、搜索别名与档案名称快照；兼容另一套仅含多语言名称的 v7 测试库。
 * 降级（用户回滚旧版本后再次升级）无迁移路径可走时破坏性重建是安全的：games/scan_roots/
 * quick_launch 由 prefs 镜像 + 启动修复导入恢复，game_overrides 由 syncFromPrefs 恢复；
 * engine_detection_cache 为可重建缓存，Artemis 记忆丢失后经一次特征识别 + 一次成功启动
 * 自动重学（已知取舍）。
 *
 * 升级路径（m7）：已启用 exportSchema 并导出到 `app/schemas`。破坏性升级**仅对从 v1 起的旧安装
 * 历史过渡开放**（`.fallbackToDestructiveMigrationFrom(1)`，老安装可重建后直升当前版本）；
 * v2 至 v9 均有显式 Migration；未来任何 version+n 变更必须注册显式
 * Migration，缺失时启动即抛异常（在开发/CI 阶段暴露），不再静默清空整库。
 */
@Database(
    entities = [
        GameEntity::class,
        GameLocalizedTitleEntity::class,
        ScanRootEntity::class,
        QuickLaunchEntity::class,
        GameOverrideEntity::class,
        EngineDetectionEntity::class,
        GameDossierEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
internal abstract class GameLibraryDatabase : RoomDatabase() {

    abstract fun gameLibraryDao(): GameLibraryDao

    abstract fun gameDossierDao(): GameDossierDao

    companion object {
        private const val DB_NAME = AppStorageNames.GAME_LIBRARY_DATABASE

        /** v2→v3：新增第三方 APK 运行时模块绑定列及其索引（旧行为 null）。 */
        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN runtime_module_package TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_games_runtime_module_package " +
                        "ON games(runtime_module_package)",
                )
            }
        }

        /** v3→v4：新增 Bangumi 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN bangumi_id TEXT")
            }
        }

        /** v4→v5：新增 Hikarinagi 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN hikarinagi_id TEXT")
            }
        }

        /** v5→v6：新增未萌 NextMoe 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN nextmoe_id TEXT")
            }
        }

        /** v6→v7：新增游戏档案表。这里只建表，补建统一走 GameLibraryRepository，回滚和恢复备份后也用同一入口。 */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `game_dossiers` (`dossier_id` TEXT NOT NULL, `bound_uri` TEXT, " +
                        "`data_key` TEXT NOT NULL, `last_uri` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`engine` TEXT NOT NULL, `launch_target` TEXT NOT NULL, `launch_file` TEXT, " +
                        "`cover_uri` TEXT, `cover_source` TEXT, `vndb_id` TEXT, `bangumi_id` TEXT, " +
                        "`hikarinagi_id` TEXT, `nextmoe_id` TEXT, `metadata_title` TEXT, " +
                        "`external_module_alias` TEXT, `detected_renpy_version` TEXT, " +
                        "`runtime_module_package` TEXT, `last_opened_at` INTEGER NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, `detached_at` INTEGER, `replaced_by` TEXT, " +
                        "`pending_moves` TEXT, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`dossier_id`))",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_game_dossiers_bound_uri` ON `game_dossiers` (`bound_uri`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_game_dossiers_data_key` ON `game_dossiers` (`data_key`)",
                )
            }
        }

        /**
         * v7→v8：四项数据各有各的键，原来的键全部沿用，只改档案表，不碰任何数据文件。
         * SQLite 旧版本不支持删列，因此重建整张表。
         */
        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 多语言测试版 v7 与上游档案版 v7 并行发布。前者没有档案，先补建空表。
                if (hasTitleTable(db)) MIGRATION_6_7.migrate(db)
                val shared = "`last_uri`, `title`, `engine`, `launch_target`, `launch_file`, `cover_uri`, " +
                    "`cover_source`, `vndb_id`, `bangumi_id`, `hikarinagi_id`, `nextmoe_id`, `metadata_title`, " +
                    "`external_module_alias`, `detected_renpy_version`, `runtime_module_package`, " +
                    "`last_opened_at`, `created_at`, `detached_at`, `replaced_by`, `pending_moves`, `updated_at`"
                db.execSQL(
                    "CREATE TABLE `game_dossiers_v8` (`dossier_id` TEXT NOT NULL, `bound_uri` TEXT, " +
                        "`reattach_uri` TEXT, `playtime_key` TEXT NOT NULL, `settings_key` TEXT NOT NULL, " +
                        "`notes_key` TEXT NOT NULL, `guide_key` TEXT NOT NULL, `last_uri` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `engine` TEXT NOT NULL, `launch_target` TEXT NOT NULL, " +
                        "`launch_file` TEXT, `cover_uri` TEXT, `cover_source` TEXT, `vndb_id` TEXT, " +
                        "`bangumi_id` TEXT, `hikarinagi_id` TEXT, `nextmoe_id` TEXT, `metadata_title` TEXT, " +
                        "`external_module_alias` TEXT, `detected_renpy_version` TEXT, " +
                        "`runtime_module_package` TEXT, `last_opened_at` INTEGER NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, `detached_at` INTEGER, `replaced_by` TEXT, " +
                        "`pending_moves` TEXT, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`dossier_id`))",
                )
                db.execSQL(
                    "INSERT INTO `game_dossiers_v8` (`dossier_id`, `bound_uri`, `reattach_uri`, `playtime_key`, " +
                        "`settings_key`, `notes_key`, `guide_key`, $shared) SELECT `dossier_id`, `bound_uri`, " +
                        "CASE WHEN `bound_uri` IS NULL AND `data_key` NOT LIKE 'dossier:%' THEN `data_key` END, " +
                        "`data_key`, `data_key`, `data_key`, `data_key`, $shared FROM `game_dossiers`",
                )
                val rows = ArrayList<DossierV7Row>()
                db.query("SELECT `dossier_id`, `data_key`, `pending_moves` FROM `game_dossiers`").use { cursor ->
                    while (cursor.moveToNext()) {
                        rows += DossierV7Row(
                            cursor.getString(0), cursor.getString(1), if (cursor.isNull(2)) null else cursor.getString(2),
                        )
                    }
                }
                if (rows.any { it.pendingMoves != null }) {
                    for ((id, row) in upgradeV7Dossiers(rows)) {
                        db.execSQL(
                            "UPDATE `game_dossiers_v8` SET `settings_key` = ?, `notes_key` = ?, `guide_key` = ?, " +
                                "`pending_moves` = ? WHERE `dossier_id` = ?",
                            arrayOf(row.keys.settings, row.keys.notes, row.keys.guide, row.pendingMoves, id),
                        )
                    }
                }
                db.execSQL("DROP TABLE `game_dossiers`")
                db.execSQL("ALTER TABLE `game_dossiers_v8` RENAME TO `game_dossiers`")
                for (column in listOf("bound_uri", "reattach_uri", "playtime_key")) {
                    db.execSQL("CREATE UNIQUE INDEX `index_game_dossiers_$column` ON `game_dossiers` (`$column`)")
                }
            }
        }

        private fun hasTitleTable(db: SupportSQLiteDatabase): Boolean =
            db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='game_localized_titles'").use { it.moveToFirst() }

        internal val MIGRATION_8_9 = titleMigration()

        private fun titleMigration(context: Context? = null) = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE game_dossiers ADD COLUMN title_snapshot TEXT")
                // 已离库的旧名称只存在于档案。接回后即使重扫得到不同的本地名称，也要能找回旧名。
                val backup = context?.let(GameLibraryRepository::dossierTitleBackup).orEmpty()
                db.query(
                    "SELECT dossier_id, title, last_uri, engine, launch_target, vndb_id, bangumi_id, hikarinagi_id, nextmoe_id " +
                        "FROM game_dossiers WHERE bound_uri IS NULL",
                ).use { rows ->
                    while (rows.moveToNext()) {
                        val saved = backup[rows.getString(0)]?.takeIf { old ->
                            old.title == rows.getString(1) && old.uri == rows.getString(2) &&
                                old.engine.name == rows.getString(3) && old.launchTarget == rows.getString(4) &&
                                !GameRecordCodec.hasConflictingBinding(
                                    old, rows.getString(5), rows.getString(6), rows.getString(7), rows.getString(8),
                                )
                        }
                        if (saved == null && rows.getString(3) == "UNKNOWN") continue
                        val titles = saved?.titles ?: GameTitles(legacy = rows.getString(1))
                        db.execSQL(
                            "UPDATE game_dossiers SET title_snapshot = ? WHERE dossier_id = ?",
                            arrayOf(titles.encode(), rows.getString(0)),
                        )
                    }
                }
                // 已有多语言测试库的名称、用户清空操作和实际绑定优先于回滚镜像。
                if (hasTitleTable(db)) return
                db.execSQL("ALTER TABLE games ADD COLUMN custom_title TEXT")
                db.execSQL("ALTER TABLE games ADD COLUMN title_language TEXT")
                db.execSQL("ALTER TABLE games ADD COLUMN legacy_title TEXT")
                db.execSQL("ALTER TABLE games ADD COLUMN title_alias_keys TEXT")
                db.execSQL("UPDATE games SET legacy_title = title, title_alias_keys = sort_title")
                db.execSQL(
                    "CREATE TABLE game_localized_titles (game_uri TEXT NOT NULL, language TEXT NOT NULL, " +
                        "scraped_title TEXT, manual_title TEXT, source TEXT, migrated INTEGER NOT NULL, " +
                        "PRIMARY KEY(game_uri, language), FOREIGN KEY(game_uri) REFERENCES games(uri) ON DELETE CASCADE)",
                )
                if (context != null) GameLibraryRepository.restoreTitleBackup(context, db, backup)
            }
        }

        @Volatile
        private var instance: GameLibraryDatabase? = null

        fun get(context: Context): GameLibraryDatabase = instance ?: synchronized(this) {
            instance ?: buildWithProductionConfig(context, DB_NAME).also { instance = it }
        }

        internal fun buildWithProductionConfig(context: Context, dbName: String): GameLibraryDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                GameLibraryDatabase::class.java,
                dbName,
            )
                // 用户回滚到旧版本后再次升级（降级→升级）时，无迁移路径可走则重建（数据可从 prefs 恢复）。
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                // 仅 v1→v2 历史过渡允许破坏性重建；未来版本缺 Migration 必须显式暴露（m7）。
                .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
                .addMigrations(
                    MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                    titleMigration(context.applicationContext),
                )
                .build()

        @VisibleForTesting
        internal fun replaceInstanceForTest(testDb: GameLibraryDatabase?): GameLibraryDatabase? = synchronized(this) {
            val previous = instance
            instance = testDb
            previous
        }
    }
}
