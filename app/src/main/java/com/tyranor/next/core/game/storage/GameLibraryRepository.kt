package com.tyranor.next.core.game.storage

import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.dossier.DossierBackupCodec
import com.tyranor.next.core.game.dossier.DossierLedger
import com.tyranor.next.core.game.dossier.DossierPresence
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.dossier.compareProfiles
import com.tyranor.next.core.game.dossier.dossierFolderName
import com.tyranor.next.core.game.dossier.managedCoverFile
import com.tyranor.next.core.game.model.GameSortKeys
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.game.scan.GameRootMatcher
import com.tyranor.next.core.process.AppProcess
import com.tyranor.next.core.settings.AppStorageNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.Executors

/**
 * 游戏库持久化仓库（迁移方案第八节）：Room 是唯一数据源，旧 game_scanner prefs 仅作两用——
 * 1) 首次启动一次性导入（storage_migration_v1_done 标记，导入后保留旧数据至少一个版本便于回滚）；
 * 2) 过渡期镜像写回（防抖合并），保证用户回滚旧版本（只读 prefs）时数据基本可用。
 * 标记在库之外：若恢复备份后出现「标记在但库为空」的快照不一致（WAL 未入备份），
 * 启动时会按旧镜像幂等重导入兜底。
 *
 * 线程模型：所有挂起 API 供 IO 线程调用；GameLibraryFacade 同步 API 的写入经 [post]
 * （单线程 FIFO 调度 + 写互斥）串行落库，保证先发写不被后发写覆盖；镜像写回排在同一队列之后。
 */
object GameLibraryRepository {

    private const val TAG = "GameLibraryRepo"

    private const val LEGACY_PREFS = AppStorageNames.GAME_SCANNER_PREFS
    private const val LEGACY_KEY_ROOTS = "scan_roots"
    private const val LEGACY_KEY_GAMES = "scan_games"
    private const val LEGACY_KEY_RECENT = "recent_games"
    private const val LEGACY_KEY_QUICK = "quick_launch"
    private const val TITLE_BACKUP = "game_titles_v7"
    /** 档案镜像：库文件不参与系统备份，旧版本回滚也会重建库，永久 id 靠它保留。 */
    private const val KEY_DOSSIERS = "game_dossiers"
    private const val KEY_DOSSIER_TITLES = "game_dossier_titles_v9"
    private const val KEY_MIGRATION_FLAG = "storage_migration_v1_done"

    /** prefs 镜像防抖窗口：批量刮削期间多次单行更新合并为一次整库镜像写。 */
    private const val PREFS_MIRROR_DELAY_MS = 1500L

    /** SQLite 绑定变量上限（旧系统 999）以下的安全分片大小。 */
    private const val SQL_CHUNK_SIZE = 500

    /** 单线程写调度：同步 API 发出的 DB 写按发起顺序执行。 */
    private val writeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "game-library-writer")
    }
    private val writeDispatcher = writeExecutor.asCoroutineDispatcher()
    private val writeScope = CoroutineScope(SupervisorJob() + writeDispatcher)

    /**
     * 写互斥：缓存门面发出的 DB 写与一致性搜索共用，保证搜索不会读到未落库的中间状态。
     * 搜索额外先切到同一线程排队（见 [searchGameUrisConsistent]），mutex 只兜挂起恢复后的乱序。
     */
    private val writeMutex = Mutex()

    private val migrationMutex = Mutex()

    @Volatile
    private var migrationDone = false

    @Volatile
    private var initJob: Job? = null

    /** 应用启动预热（仅主进程）：旧数据迁移检查 + 单游戏覆盖 prefs 同步 + GameLibraryFacade
     * 同步门面缓存回填，避免主线程首次读库阻塞。引擎子进程直接跳过。 */
    fun init(context: Context) {
        if (!AppProcess.isMain(context)) return
        val app = context.applicationContext
        initJob = writeScope.launch {
            try {
                ensureMigrated(app)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.e(TAG, "Game library migration failed", t)
            }
            try {
                GameOverridesRepository.ensureSynced(app)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "SYNC_OVERRIDES", error = t)
                Log.e(TAG, "Game overrides sync failed", t)
            }
            try {
                GameLibraryFacade.prewarmCaches(app)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "PREWARM", error = t)
                Log.e(TAG, "Game library prewarm failed", t)
            }
            GameDossiers.onLibraryReady(app)
        }
    }

    // ============ 迁移 ============

    /**
     * 首次访问前把旧 prefs 导入 DB；标记写在导入完成之后，中途崩溃会在下次启动重跑幂等导入。
     * 恢复备份可能出现「标记在但库为空」（WAL 不进备份）：此时按旧镜像幂等重导入兜底。
     */
    suspend fun ensureMigrated(context: Context) {
        if (migrationDone) return
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        migrationMutex.withLock {
            if (migrationDone) return
            val alreadyFlagged = prefs.getBoolean(KEY_MIGRATION_FLAG, false)
            val repairNeeded = alreadyFlagged &&
                dao(context).countGames() == 0 &&
                !prefs.getString(LEGACY_KEY_GAMES, null).isNullOrBlank()
            try {
                if (alreadyFlagged && !repairNeeded) {
                    ensureDossiers(context, prefs)
                    migrationDone = true
                    return
                }
                runImport(context, prefs)
                ensureDossiers(context, prefs)
                if (!alreadyFlagged) {
                    prefs.edit().putBoolean(KEY_MIGRATION_FLAG, true).commit()
                }
                migrationDone = true
                Log.i(TAG, "Legacy game_scanner prefs imported into Room (repair=$repairNeeded)")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                // 导入失败不阻断启动：DB 保持空/旧状态，下次启动重试；旧 prefs 未删，可整体回滚。
                AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "MIGRATE", error = t)
                Log.e(TAG, "Legacy game library import failed", t)
            }
        }
    }

    private suspend fun runImport(context: Context, prefs: android.content.SharedPreferences) {
        val db = GameLibraryDatabase.get(context)
        val dao = dao(context)
        db.withTransaction {
            val plan = LegacyGameLibraryImportPlan.build(
                rootsText = prefs.getString(LEGACY_KEY_ROOTS, null),
                gamesText = prefs.getString(LEGACY_KEY_GAMES, null),
                titleBackupText = prefs.getString(TITLE_BACKUP, null),
                recentText = prefs.getString(LEGACY_KEY_RECENT, null),
                quickText = prefs.getString(LEGACY_KEY_QUICK, null),
                now = System.currentTimeMillis(),
                isGameUnderRoot = GameRootMatcher::isGameUnderRoot,
            )
            dao.insertRootsIfAbsent(plan.roots)
            val existing = dao.getGamesChunked(plan.games.map { it.uri }).mapTo(hashSetOf()) { it.uri }
            dao.insertGamesIfAbsent(plan.games)
            dao.insertTitles(plan.titles.filterNot { it.gameUri in existing })
            dao.clearQuickLaunch()
            if (plan.quickLaunch.isNotEmpty()) dao.insertQuickLaunchIfAbsent(plan.quickLaunch)
        }
    }

    /**
     * 每个库条目都必须有档案。表为空说明刚升级、恢复了备份或回滚后重建过库：先从镜像恢复原有 id 和离线档案，
     * 再为仍没有档案的条目补建。失败由 [ensureMigrated] 按迁移失败处理，游戏库照常可用，下次访问重试。
     */
    private suspend fun ensureDossiers(context: Context, prefs: android.content.SharedPreferences) {
        val db = GameLibraryDatabase.get(context)
        db.withTransaction {
            val dossiers = db.gameDossierDao()
            val library = db.gameLibraryDao()
            val entries = library.libraryWithTitles()
            val games = entries.map { it.toModel() }
            val now = System.currentTimeMillis()
            if (dossiers.count() == 0) {
                val restored = DossierBackupCodec.decode(prefs.getString(KEY_DOSSIERS, null), dossierTitleBackup(context))
                    .map { DossierBackupCodec.reconcile(it, games) }
                if (restored.isNotEmpty()) dossiers.upsert(restored)
            }
            // 回退到旧版本时可能重新入库。仅有登记会用空白条目覆盖离线档案的译名。
            val detached = dossiers.detached().filter { it.reattachUri != null }.associateBy { it.reattachUri }
            val registered = games.mapIndexed { index, game ->
                val row = detached[game.uri]?.takeIf { DossierLedger.canReattach(it, game) } ?: return@mapIndexed game
                fun managed(uri: String) = managedCoverFile(context, uri) != null
                val saved = row.toModel()
                val presence = compareProfiles(saved, game, ::managed, ::dossierFolderName)
                // 回退期间也可能编辑过资料。保留当前游戏的修改，旧资料另存供手动选择；
                // 原档案的 id、各项数据键和待办仍按同路径接回，不复制或搬动存档。
                if (presence == DossierPresence.CONFLICT) {
                    val id = DossierLedger.newId()
                    val other = GameDossierEntity.create(
                        id, saved.copy(launchFile = null, openTime = 0), now, boundUri = null,
                        keys = GameKeys.of(dossierDataKey(id)), detachedAt = now,
                    ).copy(replacedBy = row.dossierId)
                    dossiers.upsert(listOf(other))
                }
                val restored = when (presence) {
                    DossierPresence.GAME_ONLY, DossierPresence.CONFLICT -> game.copy(
                        launchFile = game.launchFile ?: saved.launchFile, openTime = maxOf(game.openTime, saved.openTime),
                    )
                    else -> DossierLedger.restoreProfile(game, row, coverUsable = ::managed)
                }
                if (restored != game) library.replaceProfile(entries[index].game, restored, now)
                restored
            }
            DossierLedger.onAdded(dossiers, registered, now)
        }
        publishDataKeys(context)
    }

    /** 档案增减或换绑提交之后，把路径对应的数据键同步给读写方与引擎子进程。 */
    private suspend fun publishDataKeys(context: Context) =
        GameDataKeys.publish(context, GameLibraryDatabase.get(context).gameDossierDao().all())

    // ============ games ============

    suspend fun loadGames(context: Context): List<ScanGame> = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        dao(context).libraryWithTitles().map { it.toModel() }
    }

    /** 档案镜像是否已经写过；升级后的首次启动需要补写一次。 */
    internal fun hasDossierMirror(context: Context): Boolean =
        context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).let {
            it.contains(KEY_DOSSIERS) && it.contains(KEY_DOSSIER_TITLES)
        }

    internal fun dossierTitleBackup(context: Context): Map<String, ScanGame> {
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        return DossierBackupCodec.decodeTitles(prefs.getString(KEY_DOSSIER_TITLES, null))
    }

    /** 全部档案的最新状态，晚于已排队的库写入；用于条目进库时接回资料或分配数据键。 */
    internal suspend fun loadDossiersAfterWrites(context: Context): List<GameDossierEntity> =
        withContext(writeDispatcher) {
            writeMutex.withLock {
                ensureMigrated(context)
                GameLibraryDatabase.get(context).gameDossierDao().all()
            }
        }

    /** 已在写队列内的调用方使用；不得再等待写队列。 */
    internal suspend fun loadDetachedDossiers(context: Context): List<GameDossierEntity> {
        ensureMigrated(context)
        return GameLibraryDatabase.get(context).gameDossierDao().detached()
    }

    /** Resource reclamation must see the durable library after earlier writes have completed. */
    internal suspend fun loadGamesAfterWrites(context: Context): List<ScanGame> = withContext(writeDispatcher) {
        writeMutex.withLock { loadGames(context) }
    }

    internal suspend fun referencesCoverAfterWrites(context: Context, uri: String): Boolean =
        withContext(writeDispatcher) {
            writeMutex.withLock { dao(context).referencesCover(uri) }
        }

    /** 权威差量落库：变更行单行 upsert（保留首次发现时间），消失行删除（级联清理快捷启动）。 */
    suspend fun applyDiff(context: Context, previous: List<ScanGame>, updated: List<ScanGame>) =
        withContext(Dispatchers.IO) {
            ensureMigrated(context)
            val db = GameLibraryDatabase.get(context)
            val prevByUri = previous.associateBy { it.uri }
            val updatedByUri = updated.associateBy { it.uri }
            val changed = updated.filter { prevByUri[it.uri] != it }
            val removed = previous.mapNotNull { if (updatedByUri.containsKey(it.uri)) null else it.uri }
            if (changed.isEmpty() && removed.isEmpty()) return@withContext

            val now = System.currentTimeMillis()
            var added = false
            db.withTransaction {
                val dao = dao(context)
                val dossiers = db.gameDossierDao()
                // 快照取库内现有行，删除后仍能恢复最后一次的封面、绑定和启动文件。
                DossierLedger.onRemoved(dossiers, dao.dossierSnapshots(removed), now)
                removed.chunked(SQL_CHUNK_SIZE).forEach { dao.deleteGamesByUris(it) }
                if (changed.isNotEmpty()) {
                    // 首次发现时间取自现有行；扫描根归属在事务内按当前 roots 解析。
                    val existing = changed.chunked(SQL_CHUNK_SIZE).flatMap { chunk ->
                        dao.gamesWithTitles(chunk.map { it.uri })
                    }.associateBy { it.game.uri }
                    val rootUris = dao.getRoots().map { it.uri }
                    dao.upsertGames(
                        changed.map { game ->
                            GameEntity.from(
                                game,
                                discoveredAt = existing[game.uri]?.game?.discoveredAt ?: now,
                                updatedAt = now,
                                rootUri = rootUris.firstOrNull { GameRootMatcher.isGameUnderRoot(it, game.uri) },
                            )
                        },
                    )
                    // 上一次乐观写入可能已回滚，不能据缓存跳过实际缺失的译名。
                    val edited = changed.filter { game ->
                        existing[game.uri]?.toModel()?.titles?.localized.orEmpty() != game.titles.localized
                    }
                    edited.chunked(SQL_CHUNK_SIZE).forEach { chunk ->
                        dao.clearTitles(chunk.map { it.uri })
                        dao.insertTitles(chunk.flatMap { it.titles.rows(it.uri) })
                    }
                    val fresh = changed.filter { it.uri !in existing }
                    added = fresh.isNotEmpty()
                    DossierLedger.onAdded(dossiers, fresh, now)
                }
            }
            if (added || removed.isNotEmpty()) publishDataKeys(context)
        }

    /** 封面/绑定元数据单行更新（方案阶段 2）：封面刮削不再触碰整库。返回是否有行被更新。 */
    suspend fun updateCover(
        context: Context,
        uri: String,
        coverUri: String?,
        coverSource: String?,
        vndbId: String?,
        bangumiId: String?,
        hikarinagiId: String?,
        nextmoeId: String?,
        metadataTitle: String?,
        changedTitles: GameTitles? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        val dao = dao(context)
        GameLibraryDatabase.get(context).withTransaction {
            val updated = dao.updateCover(
                uri, coverUri, coverSource, vndbId, bangumiId, hikarinagiId, nextmoeId,
                metadataTitle, System.currentTimeMillis(),
            ) > 0
            if (updated && changedTitles != null) {
                dao.clearTitles(listOf(uri))
                dao.insertTitles(changedTitles.rows(uri))
                dao.updateTitleKeys(uri, changedTitles.searchKey().ifEmpty { null })
            }
            updated
        }
    }

    /** 最近打开列表：games.last_opened_at 的派生视图（方案 4.1），替代旧 recent_games 快照。 */
    suspend fun loadRecentGames(
        context: Context,
        limit: Int = GameLibraryDao.RECENT_LIMIT,
    ): List<ScanGame> = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        dao(context).recentWithTitles(limit).map { it.toModel() }
    }

    /** 从最近打开列表移除：派生视图写 0 即移除。 */
    internal suspend fun clearRecent(context: Context, uri: String, expectedOpenedAt: Long?) = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        val dao = dao(context)
        val now = System.currentTimeMillis()
        if (expectedOpenedAt == null) {
            dao.updateLastOpened(uri, 0L, now)
        } else {
            dao.clearLastOpenedIfMatches(uri, expectedOpenedAt, now)
        }
    }

    /** 最近打开时间回写：仅更新 openTime 实际变化的行（方案 4.1 的 recent 派生模型）。 */
    suspend fun restoreRecent(context: Context, entries: List<ScanGame>) = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext
        ensureMigrated(context)
        val dao = dao(context)
        val current = dao.getGamesChunked(entries.map { it.uri }).associateBy { it.uri }
        val now = System.currentTimeMillis()
        val changed = entries.filter { entry ->
            current[entry.uri]?.let { it.lastOpenedAt != entry.openTime } == true
        }
        if (changed.isEmpty()) return@withContext
        GameLibraryDatabase.get(context).withTransaction {
            changed.forEach { dao.updateLastOpened(it.uri, it.openTime, now) }
        }
    }

    // ============ 标题搜索 ============

    /**
     * 与写入串行化的一致性搜索：先切到单线程写调度器排队（严格晚于已排队的写），
     * 再经写互斥兜住挂起恢复后的乱序。返回命中的 URI，展示使用当前库快照及用户排序。
     */
    suspend fun searchGameUrisConsistent(context: Context, query: String): Set<String> =
        withContext(writeDispatcher) {
            val term = query.trim()
            if (term.isEmpty()) return@withContext emptySet()
            val titleKey = GameSortKeys.titleKey(term)
            writeMutex.withLock {
                ensureMigrated(context)
                dao(context).searchGameUris(term, titleKey).toSet()
            }
        }

    /** 从 Room 确认库中引擎，等候已排队的写入。旧库导入未完成时返回 null。 */
    suspend fun loadEngineTypesConsistent(context: Context): Set<EngineType>? =
        withContext(writeDispatcher) {
            writeMutex.withLock {
                ensureMigrated(context)
                if (!migrationDone) return@withLock null
                dao(context).getEngineTypes().mapTo(mutableSetOf()) { name ->
                    runCatching { EngineType.valueOf(name) }.getOrDefault(EngineType.UNKNOWN)
                }
            }
        }

    // ============ scan_roots ============

    suspend fun loadRoots(context: Context): List<String> = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        dao(context).getRoots().map { it.uri }
    }

    /** 幂等新增扫描根；返回是否新增（供 GameLibraryFacade 决定是否广播修订号）。 */
    suspend fun saveRoot(context: Context, rootKey: String): Boolean = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        val dao = dao(context)
        if (dao.getRoots().any { it.uri == rootKey }) return@withContext false
        GameLibraryDatabase.get(context).withTransaction {
            dao.insertRootsIfAbsent(listOf(ScanRootEntity(uri = rootKey, addedAt = System.currentTimeMillis())))
        }
        true
    }

    internal suspend fun removeRootAndGames(context: Context, rootKey: String, gameUris: Set<String>) = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        val db = GameLibraryDatabase.get(context)
        db.withTransaction {
            val dao = dao(context)
            dao.deleteRoot(rootKey)
            DossierLedger.onRemoved(
                db.gameDossierDao(), dao.dossierSnapshots(gameUris), System.currentTimeMillis(),
            )
            gameUris.chunked(SQL_CHUNK_SIZE).forEach { dao.deleteGamesByUris(it) }
        }
        publishDataKeys(context)
    }

    // ============ quick_launch ============

    /** 快捷启动为 games 的关联视图（JOIN）；槽位顺序即旧列表顺序。 */
    suspend fun loadQuickLaunch(context: Context): List<ScanGame> = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        dao(context).quickWithTitles().map { it.toModel() }
    }

    suspend fun replaceQuickLaunch(context: Context, orderedUris: List<String>) = withContext(Dispatchers.IO) {
        ensureMigrated(context)
        val db = GameLibraryDatabase.get(context)
        val dao = dao(context)
        val validUris = if (orderedUris.isEmpty()) {
            emptySet()
        } else {
            dao.getGamesChunked(orderedUris).mapTo(HashSet()) { it.uri }
        }
        db.withTransaction { dao.replaceQuickLaunch(orderedUris, System.currentTimeMillis(), validUris) }
    }

    // ============ prefs 镜像（回滚兼容，方案第九/十二节） ============

    private val mirrorLock = Any()
    private var mirrorJob: Job? = null

    /** 在写队列尾部追加防抖镜像写：批量单行更新只产生一次整库 prefs 序列化。 */
    private fun schedulePrefsMirror(context: Context) {
        val app = context.applicationContext
        synchronized(mirrorLock) {
            mirrorJob?.cancel()
            mirrorJob = writeScope.launch {
                delay(PREFS_MIRROR_DELAY_MS)
                try {
                    writeMutex.withLock {
                        writePrefsMirror(app)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "WRITE_MIRROR", error = t)
                    Log.e(TAG, "Prefs mirror write failed", t)
                }
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun isMigrationDoneForTest(): Boolean = migrationDone

    @androidx.annotation.VisibleForTesting
    internal fun resetMigrationForTest(done: Boolean) {
        migrationDone = done
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun cancelPendingMirrorAndAwaitWritesForTest() {
        initJob?.join()
        awaitPendingWrites()
        synchronized(mirrorLock) {
            mirrorJob?.cancel()
            mirrorJob = null
        }
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun flushPrefsMirrorForTest(context: Context) {
        val app = context.applicationContext
        cancelPendingMirrorAndAwaitWritesForTest()
        writeMutex.withLock {
            writePrefsMirror(app)
        }
    }

    private data class MirrorSnapshot(
        val games: List<GameWithTitles>,
        val roots: List<String>,
        val recent: List<GameWithTitles>,
        val quick: List<GameWithTitles>,
        val dossiers: List<GameDossierEntity>,
    )

    /** v6 回退导入为目录与条目写入同一个 now。若条目晚于所属目录才出现，不能回放旧名称。 */
    internal fun restoreTitleBackup(context: Context, db: SupportSQLiteDatabase, offline: Map<String, ScanGame>) {
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val text = prefs.getString(TITLE_BACKUP, null).orEmpty()
        val mirror = prefs.getString(LEGACY_KEY_GAMES, null).orEmpty()
        val backup = GameRecordCodec.parse(text).associateBy { it.uri }
        val saved = GameRecordCodec.parse(mirror, backup).filter { it.uri in backup }.associateBy { it.uri }
        if (saved.isEmpty() && offline.isEmpty()) return
        db.query("SELECT g.uri, g.title, g.engine, g.launch_target, g.vndb_id, g.bangumi_id, g.hikarinagi_id, g.nextmoe_id, " +
            "d.dossier_id, r.added_at, g.discovered_at FROM games g LEFT JOIN scan_roots r ON r.uri = g.root_uri " +
            "LEFT JOIN game_dossiers d ON d.bound_uri = g.uri").use { rows ->
            while (rows.moveToNext()) {
                val uri = rows.getString(0)
                // v8 可能已将原离线档案接回。此时核对永久 id，而非仅从发现时间推断旧条目。
                val reattached = if (rows.isNull(8)) null else offline[rows.getString(8)]
                if (reattached == null && rows.getLong(9) > 0 && rows.getLong(10) > rows.getLong(9)) continue
                val game = reattached ?: saved[uri] ?: continue
                if (game.uri != uri || game.title != rows.getString(1) || game.engine.name != rows.getString(2) ||
                    game.launchTarget != rows.getString(3)
                ) continue
                // v6 的主库可能比两份防抖镜像更新；即使中间镜像没有绑定也要核对原备份。
                fun conflicts(row: ScanGame) = GameRecordCodec.hasConflictingBinding(
                    row, rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7),
                )
                if (conflicts(game) || (reattached == null && conflicts(backup.getValue(uri)))) continue
                val titles = game.titles
                db.execSQL(
                    "UPDATE games SET custom_title=?, title_language=?, legacy_title=?, title_alias_keys=? WHERE uri=?",
                    arrayOf(titles.custom, titles.language?.code, titles.legacy, titles.searchKey(), game.uri),
                )
                for (row in titles.rows(game.uri)) {
                    db.execSQL(
                        "INSERT INTO game_localized_titles(game_uri, language, scraped_title, manual_title, source, migrated) VALUES(?,?,?,?,?,?)",
                        arrayOf<Any?>(row.gameUri, row.language, row.scraped, row.manual, row.source, if (row.migrated) 1 else 0),
                    )
                }
            }
        }
    }

    /** 手动编辑或选名才等待镜像；Room 已提交时，镜像故障只能安排重试，不能回滚主库。 */
    private suspend fun commitTitleMirror(context: Context): Boolean {
        synchronized(mirrorLock) {
            mirrorJob?.cancel()
            mirrorJob = null
        }
        try {
            writePrefsMirror(context, durable = true)
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "WRITE_MIRROR", error = failure)
            return false
        }
    }

    private suspend fun writePrefsMirror(context: Context, durable: Boolean = false) {
        val db = GameLibraryDatabase.get(context)
        val dao = db.gameLibraryDao()
        val snapshot = db.withTransaction {
            MirrorSnapshot(
                games = dao.libraryWithTitles(),
                roots = dao.getRoots().map { it.uri },
                recent = dao.recentWithTitles(GameLibraryDao.RECENT_LIMIT),
                quick = dao.quickWithTitles(),
                dossiers = db.gameDossierDao().all(),
            )
        }
        val games = snapshot.games.map { it.toModel() }
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putString(TITLE_BACKUP, GameRecordCodec.serialize(games.filter { it.titles != GameTitles.Empty }))
            .putString(LEGACY_KEY_ROOTS, snapshot.roots.joinToString("\n"))
            .putString(LEGACY_KEY_GAMES, GameRecordCodec.serialize(games))
            .putString(LEGACY_KEY_RECENT, GameRecordCodec.serialize(snapshot.recent.map { it.toModel() }))
            .putString(LEGACY_KEY_QUICK, GameRecordCodec.serialize(snapshot.quick.map { it.toModel() }))
            .putString(KEY_DOSSIERS, DossierBackupCodec.encode(snapshot.dossiers))
            .putString(KEY_DOSSIER_TITLES, DossierBackupCodec.encodeTitles(snapshot.dossiers))
        if (durable) check(editor.commit()) else editor.apply()
    }

    // ============ 缓存门面接入 ============

    /** 等候已经排队的写，调用方再读取缓存或写失败后恢复的 Room 快照。 */
    internal suspend fun awaitPendingWrites() = withContext(writeDispatcher) {
        writeMutex.withLock { }
    }

    /** 持久化写失败回调：缓存先行更新后落库失败会让内存缓存与 DB（事实源）分叉，
     *  注册方（GameLibraryFacade）借此丢弃内存缓存，下次读取回源 DB 自愈。 */
    @Volatile
    var onPersistFailure: (() -> Unit)? = null

    /**
     * 把一次持久化写追加到单线程写队列：FIFO 启动、互斥完成、失败仅记日志（缓存已先行更新）；
     * 成功后追加防抖 prefs 镜像。
     */
    fun post(context: Context, block: suspend (Context) -> Unit) {
        postWithReceipt(context, block = block)
    }

    /** 在缓存锁内排队、锁外等候；失败时先使乐观缓存失效，再交付失败回执。 */
    internal fun postWithReceipt(
        context: Context,
        mirrorTitlesNow: Boolean = false,
        block: suspend (Context) -> Unit,
    ): Deferred<Boolean> {
        val app = context.applicationContext
        return writeScope.async {
            try {
                val mirrored = writeMutex.withLock {
                    block(app)
                    mirrorTitlesNow && commitTitleMirror(app)
                }
                if (!mirrored) schedulePrefsMirror(app)
                true
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "PERSIST", error = t)
                Log.e(TAG, "Game library persistence failed", t)
                // 缓存已指向未落库的新状态：丢弃之，下次读取回源 DB，避免分叉永不自愈
                runCatching { onPersistFailure?.invoke() }
                false
            }
        }
    }

    /**
     * Await a serialized write in the same FIFO queue as [post]. Unlike [post], the caller receives
     * persistence errors; use this for user-visible operations that must not report success early.
     */
    internal suspend fun <T> writeAwaited(
        context: Context,
        block: suspend (Context, AwaitedWriteControl) -> T,
    ): T {
        val app = context.applicationContext
        val control = AwaitedWriteControl(currentCoroutineContext()[Job])
        val result = CompletableDeferred<T>()
        val writeJob = writeScope.launch {
            try {
                control.checkBeforeCommit()
                ensureMigrated(app)
                val value = writeMutex.withLock {
                    control.checkBeforeCommit()
                    block(app, control)
                }
                schedulePrefsMirror(app)
                result.complete(value)
            } catch (ce: CancellationException) {
                result.completeExceptionally(ce)
                throw ce
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }
        return try {
            result.await()
        } catch (cancelled: CancellationException) {
            if (control.cancelBeforeCommit()) writeJob.cancel(cancelled)
            throw cancelled
        }
    }

    /**
     * 缓存未命中的一次性阻塞读：与旧实现的首读 SharedPreferences XML 成本相当，
     * 由 [init] 在启动时预热把主线程首读概率降到最低。禁止在 Room 事务/写互斥内调用。
     */
    fun <T> readBlocking(context: Context, block: suspend (Context) -> T): T {
        val app = context.applicationContext
        return runBlocking {
            ensureMigrated(app)
            withContext(Dispatchers.IO) { block(app) }
        }
    }

    /** IN 查询分片，规避旧系统（SQLite <3.32）999 绑定变量上限。 */
    /** 随后删除主行会级联删除译名，必须先在同一个事务内读取整份资料。 */
    private suspend fun GameLibraryDao.dossierSnapshots(uris: Collection<String>): List<ScanGame> =
        uris.chunked(SQL_CHUNK_SIZE).flatMap { chunk -> gamesWithTitles(chunk).map { it.toModel() } }

    private suspend fun GameLibraryDao.getGamesChunked(uris: Collection<String>): List<GameEntity> =
        uris.chunked(SQL_CHUNK_SIZE).flatMap { chunk -> getGamesByUris(chunk) }

    private fun dao(context: Context): GameLibraryDao = GameLibraryDatabase.get(context).gameLibraryDao()

}

/** Cancellation gate for awaited writes: queued work is abandoned; committed work may finish atomically. */
internal class AwaitedWriteControl(private val callerJob: Job?) {
    private val monitor = Any()
    private var commitStarted = false
    private var cancelledBeforeCommit = false

    fun checkBeforeCommit() = synchronized(monitor) {
        if (cancelledBeforeCommit) throw CancellationException("awaited write cancelled before commit")
        if (!commitStarted) callerJob?.ensureActive()
    }

    /** Must be called immediately before the first durable side effect. */
    fun beginCommit() = synchronized(monitor) {
        if (cancelledBeforeCommit) throw CancellationException("awaited write cancelled before commit")
        if (!commitStarted) callerJob?.ensureActive()
        commitStarted = true
    }

    /** Returns true when the queued writer must be cancelled. */
    fun cancelBeforeCommit(): Boolean = synchronized(monitor) {
        if (commitStarted) false else {
            cancelledBeforeCommit = true
            true
        }
    }
}
