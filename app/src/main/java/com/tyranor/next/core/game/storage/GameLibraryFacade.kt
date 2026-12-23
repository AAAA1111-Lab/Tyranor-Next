package com.tyranor.next.core.game.storage

import android.content.Context
import android.net.Uri
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.runtime.RuntimeModuleBindings
import com.tyranor.next.core.game.dossier.DossierLedger
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.dossier.managedCoverFile
import com.tyranor.next.core.game.guide.cleanupRemovedBooks
import com.tyranor.next.core.game.guide.attemptBookCleanup
import com.tyranor.next.core.game.guide.retryCatalogImageCleanup
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.GameTitleEdit
import com.tyranor.next.core.game.save.SystemNnnCleanupQueue
import com.tyranor.next.core.game.save.sync.SaveSyncError
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.scan.GameRootMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 游戏库门面：对 UI / 启动编排暴露同步的内存缓存读与「缓存先行、FIFO 落库」写。
 *
 * 从 EngineScanner 拆出（架构优化 P0-1），Scanner 只保留扫描与引擎识别；职责边界：
 * - 读命中内存缓存，未命中阻塞读库一次（Application 启动已 [prewarmCaches] 预热）；
 * - 写同步更新缓存并按发起顺序在仓库单线程写调度器上落库，写失败后清除缓存并回源；
 * - 修订号广播（[libraryRevision] / [rootsRevision] / [quickLaunchRevision]）统一在本层维护。
 */
object GameLibraryFacade {

    /** 快捷启动槽位上限，供 UI 校验；唯一来源为 [GameLibraryDao.MAX_QUICK_LAUNCH]。 */
    const val MAX_QUICK_LAUNCH = GameLibraryDao.MAX_QUICK_LAUNCH

    // 主页面会在 Tab 动画中反复进入组合。将已解析的数据保留在进程内，避免每次切页都在
    // 主线程重新读库、解析并构造完整游戏列表。
    private val cacheLock = Any()
    private val bindingRevisionLock = Any()
    private val gameWrites = GameLibraryWriteGate()
    // 只包住同步引用发布和文件删除。写队列不在这把锁里等读取、Room 或其他协程。
    private val bookCleanupWrites = GameLibraryWriteGate()
    // 每游戏逐源条目绑定修订号（进程内单调计数）：批量封面刮削跨异步周期完成时，用于识别
    // 「先绑定再解绑」使当前 id 回到 null 的场景，避免刮削写回绕过用户显式解绑重新自动回填。
    // 独立于 cacheLock（锁序始终 cacheLock -> bindingRevisionLock，仅纯内存操作），
    // 使主线程/收集器读 bindingRevision 不与后台 readBlocking 争持 cacheLock。
    internal data class BindingRevisionSnapshot(
        val vndb: Long = 0L,
        val bangumi: Long = 0L,
        val hikarinagi: Long = 0L,
        val nextmoe: Long = 0L,
        /** 同 URI 删除后重新注册的游戏是新条目；逐源修订号可能与旧条目相同。 */
        val entryGeneration: Long = 0L,
    )

    private val bindingRevisions = mutableMapOf<String, BindingRevisionSnapshot>()
    private var nextEntryGeneration = 0L

    @Volatile
    private var gamesCache: List<ScanGame>? = null
    @Volatile
    private var recentGamesCache: List<ScanGame>? = null
    @Volatile
    private var quickLaunchCache: List<ScanGame>? = null
    @Volatile
    private var rootsCache: List<String>? = null

    // 快捷启动版本号：任何增删/刷新后自增，供首页实时感知改动后重新加载
    private val _quickLaunchRevision = MutableStateFlow(0)
    val quickLaunchRevision: StateFlow<Int> = _quickLaunchRevision.asStateFlow()
    private val _rootsRevision = MutableStateFlow(0)
    val rootsRevision: StateFlow<Int> = _rootsRevision.asStateFlow()
    private val _libraryRevision = MutableStateFlow(0)
    val libraryRevision: StateFlow<Int> = _libraryRevision.asStateFlow()

    @Volatile
    private var persistFailureListenerInstalled = false

    @androidx.annotation.VisibleForTesting
    internal fun resetCachesForTest() {
        invalidatePersistenceCaches()
        synchronized(cacheLock) {
            rootsCache = null
            synchronized(bindingRevisionLock) {
                bindingRevisions.clear()
            }
        }
    }

    /** 持久化写失败后，从 Room 重新读取可能已经先行发布的缓存。 */
    private fun invalidatePersistenceCaches() {
        synchronized(cacheLock) {
            gamesCache = null
            recentGamesCache = null
            quickLaunchCache = null
            rootsCache = null
        }
        // 单游戏覆盖同样走「缓存先行、post 落库」模式，一并回源
        GameOverridesRepository.invalidateRowCache()
    }

    /**
     * 注册落库失败自愈回调：预热或首次读库时显式安装，避免 object 间隐式加载顺序耦合。
     */
    private fun installPersistFailureListener() {
        if (persistFailureListenerInstalled) return
        synchronized(cacheLock) {
            if (persistFailureListenerInstalled) return
            GameLibraryRepository.onPersistFailure = ::invalidatePersistenceCaches
            persistFailureListenerInstalled = true
        }
    }

    /** Application 启动预热：回填全部同步门面缓存，避免主线程首读阻塞。 */
    internal fun prewarmCaches(context: Context) {
        installPersistFailureListener()
        loadGames(context)
        loadRecentGames(context)
        loadQuickLaunch(context)
        loadRoots(context)
    }

    // ============ 游戏库 ============

    @Volatile
    internal var skipPersistForTest: Boolean = false

    fun loadGames(context: Context): List<ScanGame> =
        gamesCache ?: synchronized(cacheLock) {
            loadGamesLocked(context)
        }

    /** Returns the current in-memory row without opening the library database on a cache miss. */
    internal fun findCachedGame(uri: String): ScanGame? =
        gamesCache?.firstOrNull { it.uri == uri }

    /** 在同一 `cacheLock` 下原子读取游戏列表与各条目当前绑定版本快照，消除刮削启动时的交错竞态。 */
    internal fun loadGamesWithBindingRevisions(
        context: Context,
        overrideGames: List<ScanGame>? = null,
    ): Pair<List<ScanGame>, Map<String, BindingRevisionSnapshot>> = synchronized(cacheLock) {
        val currentGames = loadGamesLocked(context)
        // 按选定 URI 从当前权威列表取快照，避免旧列表与锁内较新修订号错配（如先绑后解再写回）
        val snapshot = if (overrideGames == null) {
            currentGames.toList()
        } else {
            val currentByUri = currentGames.associateBy { it.uri }
            overrideGames.mapNotNull { candidate -> currentByUri[candidate.uri] }
        }
        val revisions = synchronized(bindingRevisionLock) {
            snapshot.associate { game ->
                game.uri to (bindingRevisions[game.uri] ?: BindingRevisionSnapshot())
            }
        }
        snapshot to revisions
    }

    @androidx.annotation.VisibleForTesting
    internal fun seedGamesForTest(games: List<ScanGame>?) {
        synchronized(cacheLock) {
            gamesCache = games?.toList()
            if (games == null) {
                recentGamesCache = null
                quickLaunchCache = null
                rootsCache = null
            }
            synchronized(bindingRevisionLock) {
                bindingRevisions.clear()
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun seedDerivedCachesForTest(recent: List<ScanGame>?, quickLaunch: List<ScanGame>?) {
        synchronized(cacheLock) {
            recentGamesCache = recent?.toList()
            quickLaunchCache = quickLaunch?.toList()
        }
    }

    /** Use [registerGames] when adding URI references. Existing entries can be edited or removed here. */
    fun updateGames(context: Context, transform: (List<ScanGame>) -> List<ScanGame>): List<ScanGame> =
        gameWrites.update { updateGames(context, mirrorTitlesNow = false, transform = transform) }

    internal fun editGameTitles(
        context: Context,
        uri: String,
        edit: GameTitleEdit,
        expectedGeneration: Long = bindingRevision(uri).entryGeneration,
    ) = editGame(context, uri, expectedGeneration, mirrorTitlesNow = true, transform = edit::applyTo)

    /** 命令排队期间可能已经换绑。最近与快捷启动仅更新缓存，不重写播放时间和槽位。 */
    internal fun editGame(
        context: Context,
        uri: String,
        expectedGeneration: Long,
        mirrorTitlesNow: Boolean = false,
        transform: (ScanGame) -> ScanGame,
    ) = gameWrites.update {
        synchronized(cacheLock) {
            if (bindingRevision(uri).entryGeneration != expectedGeneration) return@synchronized
            val game = updateGames(context, mirrorTitlesNow) { games ->
                games.map { if (it.uri == uri) transform(it) else it }
            }.firstOrNull { it.uri == uri } ?: return@synchronized
            recentGamesCache = recentGamesCache?.map { if (it.uri == uri) game.copy(openTime = it.openTime) else it }
            quickLaunchCache = quickLaunchCache?.map { if (it.uri == uri) game else it }
        }
    }

    private fun updateGames(
        context: Context,
        mirrorTitlesNow: Boolean,
        transform: (List<ScanGame>) -> List<ScanGame>,
    ): List<ScanGame> =
        synchronized(cacheLock) {
            val current = loadGamesLocked(context)
            val updated = transform(current).toList()
            if (updated != current) {
                bookCleanupWrites.update { gamesCache = updated }
                recordBindingRevisionsLocked(current, updated)
                if (!skipPersistForTest) {
                    // 差量落库：仅 upsert 变更行、删除消失行，封面单字段变化不再触发整库序列化。
                    GameLibraryRepository.postWithReceipt(context, mirrorTitlesNow) {
                        GameLibraryRepository.applyDiff(it, current, updated)
                    }
                }
            }
            updated
        }

    internal suspend fun registerGames(
        context: Context,
        onRegistered: () -> Unit = {},
        transform: (List<ScanGame>) -> List<ScanGame>,
    ): List<ScanGame> =
        withContext(Dispatchers.IO) {
            val coroutine = currentCoroutineContext()
            gameWrites.update {
                coroutine.ensureActive()
                // 移除操作同样持有 gameWrites；在进入 cacheLock 之前等待写队列。
                val dossiers = if (skipPersistForTest) emptyList() else {
                    GameLibraryRepository.readBlocking(context, GameLibraryRepository::loadDossiersAfterWrites)
                }
                val detached = dossiers.filter { it.reattachUri != null }.associateBy { it.reattachUri }
                val taken = DossierLedger.takenKeys(dossiers)
                updateGames(context) { current ->
                    val known = current.mapTo(HashSet(), ScanGame::uri)
                    val assignments = HashMap<String, DossierAssignment>()
                    val registered = transform(current).map { game ->
                        if (game.uri in known) return@map game
                        val dossier = detached[game.uri]?.takeIf { DossierLedger.canReattach(it, game) }
                        assignments.getOrPut(game.uri) {
                            dossier?.let { DossierAssignment(it.dossierId, it.keys) } ?: DossierLedger.assign(game.uri, taken)
                        }
                        if (dossier == null) game
                        else DossierLedger.restoreProfile(game, dossier) { managedCoverFile(context, it) != null }
                    }
                    // 条目出现在界面上之前就定好数据键，不会先读写到同一路径上一份档案的数据。
                    if (!skipPersistForTest) GameDataKeys.assign(context, assignments)
                    val sources = registered.asSequence().filter { it.uri !in known }
                        .mapNotNull { SystemNnnGameDirectory.sourceIdentity(it.uri) }.distinct()
                        .filter { SystemNnnCopyStore.activeRoot(context, it) != null }.toSet()
                    if (sources.isNotEmpty()) SystemNnnCleanupQueue.open(context).retainCopies {
                        SystemNnnGameDirectory.sourceIdentity(it) in sources
                    }
                    // 接回档案还会恢复最近打开时间。只过滤旧缓存会遗漏刚恢复的条目及其译名。
                    if (recentGamesCache != null && registered.any { it.uri !in known && it.openTime > 0 }) {
                        recentGamesCache = registered.filter { it.openTime > 0 }
                            .sortedByDescending(ScanGame::openTime).take(GameLibraryDao.RECENT_LIMIT)
                    }
                    registered
                }.also { onRegistered() }
            }.also { if (!skipPersistForTest) GameDossiers.onLibraryChanged(context) }
        }

    /**
     * 档案换绑或放弃自动接回时使用：与 [registerGames] 互斥，它读到的档案快照在条目发布之前不会过时，
     * 不会让新条目拿到刚被别处接管或即将删除的数据键。写队列不取这把锁，[write] 里可以等它。
     */
    internal fun <T> withoutRegistration(write: suspend () -> T): T {
        beforeRegistrationGateForTest?.invoke()
        return gameWrites.update { runBlocking { write() } }
    }

    /** 并发用例借它得知换绑线程即将取锁。 */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var beforeRegistrationGateForTest: (() -> Unit)? = null

    /** 在 withoutRegistration 内发布已提交的资料，不再排一次旧快照写入。即使路径和绑定值没变，
     * 换绑和解除都换了档案，必须使先前启动的刮削和已发出的 UI 通知失效。 */
    internal fun applyDossierProfile(game: ScanGame) {
        synchronized(cacheLock) {
            synchronized(bindingRevisionLock) {
                bindingRevisions[game.uri] = BindingRevisionSnapshot(entryGeneration = ++nextEntryGeneration)
            }
            bookCleanupWrites.update {
                gamesCache = gamesCache?.map { if (it.uri == game.uri) game else it }
            }
            // 最近打开是按打开时间派生的视图，重新从库中读取。
            recentGamesCache = null
            quickLaunchCache = quickLaunchCache?.map { if (it.uri == game.uri) game else it }
            _quickLaunchRevision.value++
        }
        notifyGamesChanged()
    }

    /** An asynchronous Room failure may leave an old reference after the cache changed. */
    internal fun evictUnusedSystemNnnCopy(
        context: Context,
        sourceId: String,
        evict: () -> Boolean,
    ): Boolean? = gameWrites.evictIfUnused(
        referenced = {
            // The writer does not take gameWrites. Do not hold cacheLock while waiting for it.
            val durable = GameLibraryRepository.readBlocking(context, GameLibraryRepository::loadGamesAfterWrites)
            (durable.asSequence() + loadGames(context).asSequence()).map(ScanGame::uri).distinct().any {
                SystemNnnGameDirectory.sourceIdentity(it) == sourceId
            }
        },
        evict = evict,
    )

    private fun loadGamesLocked(context: Context): List<ScanGame> {
        installPersistFailureListener()
        return gamesCache ?: GameLibraryRepository.readBlocking(context) { GameLibraryRepository.loadGames(it) }
            .also { gamesCache = it }
    }

    /** 失败前乐观发布的封面可能已被改名等整行写入复制。只在刮削/选图 IO 线程上使用，
     * 等已有写入完成时不持有 cacheLock，检查与删除之间不允许新的条目资料写入。 */
    internal fun evictUnusedCover(context: Context, uri: String, evict: () -> Unit) {
        gameWrites.evictIfUnused(
            referenced = {
                gamesCache?.any { it.coverUri == uri } == true ||
                    (!skipPersistForTest && GameLibraryRepository.readBlocking(context) {
                        GameLibraryRepository.referencesCoverAfterWrites(it, uri)
                    })
            },
            evict = evict,
        )
    }

    /**
     * 封面/绑定元数据单行更新（迁移方案阶段 2）：DB 只 UPDATE 封面与绑定相关列，封面刮削
     * 等高频路径不再触发整库序列化。返回更新后的游戏；游戏不在库中或封面/绑定七列均无变化
     * 时返回 null。（BK-51：原名单提「封面」，实际比较与落库含绑定 id 与 metadataTitle，
     * 更名 [updateGameCoverMetadata] 名副其实。）
     */
    fun updateGameCoverMetadata(
        context: Context,
        uri: String,
        transform: (ScanGame) -> ScanGame,
    ): ScanGame? = gameWrites.update { enqueueCoverUpdate(context, uri, transform = transform).game }

    internal data class CoverCommit(
        val game: ScanGame?,
        val revisions: BindingRevisionSnapshot,
        val failed: Boolean = false,
        /** 提交通知过期也不代表图片未落库，它可能已随游戏转入离线档案。 */
        val committedCoverUri: String? = game?.coverUri,
    )

    /** 仅供刮削 IO 线程使用。写入失败和没有变化必须区分，尤其不能把失败当作幂等成功。 */
    internal fun commitCoverUpdate(
        context: Context,
        uri: String,
        expectedGeneration: Long? = null,
        confirmUnchanged: Boolean = false,
        transform: (ScanGame) -> ScanGame,
    ): CoverCommit {
        // 与换绑提交互斥的只有代次检查与排队，网络及等待事务回执均在锁外。
        val pending = gameWrites.update {
            enqueueCoverUpdate(context, uri, expectedGeneration, confirmUnchanged, transform)
        }
        val receipt = pending.receipt
        if (receipt != null && !runBlocking { receipt.await() }) {
            notifyGamesChanged()
            return CoverCommit(null, pending.revisions, failed = true)
        }
        // 首次从库读取的条目与刚移除的条目都可能没有代次记录，必须同时确认仍在库内。
        val stillCurrent = pending.game != null && synchronized(cacheLock) {
            loadGamesLocked(context).any { it.uri == uri } &&
                bindingRevision(uri).entryGeneration == pending.revisions.entryGeneration
        }
        return CoverCommit(pending.game.takeIf { stillCurrent }, pending.revisions, committedCoverUri = pending.game?.coverUri)
    }

    private data class PendingCoverUpdate(
        val game: ScanGame?,
        val revisions: BindingRevisionSnapshot,
        val receipt: Deferred<Boolean>? = null,
    )

    /**
     * [updateGameCoverMetadata] 的修订号伴随版：返回「更新后的行」与「本行入队时刻的
     * 逐源绑定修订快照」。快照在同一 `cacheLock` 临界区内、于 [recordBindingRevisionLocked]
     * 之后采集，因此此后任何绑定/解绑写都会推进实时修订号——调用方（批量刮削通知）据此
     * 识别「事件迟于并发绑定变更」，在 UI 状态回填前丢弃过期绑定值，防止刚解绑的条目 ID
     * 被 `_uiState` 复活（DB 侧护栏见 core/cover `mergeScrapedCover`）。
     */
    private fun enqueueCoverUpdate(
        context: Context,
        uri: String,
        expectedGeneration: Long? = null,
        confirmUnchanged: Boolean = false,
        transform: (ScanGame) -> ScanGame,
    ): PendingCoverUpdate = synchronized(cacheLock) {
        val current = loadGamesLocked(context)
        val before = current.firstOrNull { it.uri == uri }
            ?: return@synchronized PendingCoverUpdate(null, bindingRevision(uri))
        val revision = bindingRevision(uri)
        if (expectedGeneration != null && expectedGeneration != revision.entryGeneration) {
            return@synchronized PendingCoverUpdate(null, revision)
        }
        val after = transform(before)
        // 手选确认不能把先前尚未提交的乐观缓存当成已保存；同值也排队核实一次。
        if (!confirmUnchanged && after.coverUri == before.coverUri && after.coverSource == before.coverSource &&
            after.vndbId == before.vndbId && after.bangumiId == before.bangumiId &&
            after.hikarinagiId == before.hikarinagiId && after.nextmoeId == before.nextmoeId &&
            after.metadataTitle == before.metadataTitle && after.titles.localized == before.titles.localized
        ) {
            return@synchronized PendingCoverUpdate(null, bindingRevision(uri))
        }
        bookCleanupWrites.update { gamesCache = current.map { if (it.uri == uri) after else it } }
        recentGamesCache = recentGamesCache?.map { recent ->
            if (recent.uri == uri) after.copy(openTime = recent.openTime) else recent
        }
        quickLaunchCache = quickLaunchCache?.map { quick ->
            if (quick.uri == uri) after else quick
        }
        val revisionAfter = synchronized(bindingRevisionLock) {
            recordBindingRevisionLocked(before, after)
            bindingRevisions[uri] ?: BindingRevisionSnapshot()
        }
        val receipt = if (skipPersistForTest) null else {
            GameLibraryRepository.postWithReceipt(context, mirrorTitlesNow = confirmUnchanged && after.titles != before.titles) {
                val updated = GameLibraryRepository.updateCover(
                    it,
                    uri,
                    after.coverUri,
                    after.coverSource,
                    after.vndbId,
                    after.bangumiId,
                    after.hikarinagiId,
                    after.nextmoeId,
                    after.metadataTitle,
                    after.titles.takeIf { confirmUnchanged || it.localized != before.titles.localized },
                )
                check(updated)
            }
        }
        PendingCoverUpdate(after, revisionAfter, receipt)
    }

    internal fun bindingRevision(uri: String): BindingRevisionSnapshot = synchronized(bindingRevisionLock) {
        bindingRevisions[uri] ?: BindingRevisionSnapshot()
    }

    private fun recordBindingRevisionsLocked(before: List<ScanGame>, after: List<ScanGame>) {
        val beforeByUri = before.associateBy { it.uri }
        val afterByUri = after.associateBy { it.uri }
        synchronized(bindingRevisionLock) {
            for (uri in beforeByUri.keys + afterByUri.keys) {
                val prev = beforeByUri[uri]
                val next = afterByUri[uri]
                if (next == null) {
                    bindingRevisions.remove(uri)
                    continue
                }
                if (prev == null) {
                    bindingRevisions[uri] = BindingRevisionSnapshot(entryGeneration = ++nextEntryGeneration)
                    continue
                }
                recordBindingRevisionLocked(prev, next)
            }
        }
    }

    private fun recordBindingRevisionLocked(before: ScanGame, after: ScanGame) {
        recordBindingRevisionLocked(
            uri = after.uri,
            vndbChanged = before.vndbId != after.vndbId,
            bangumiChanged = before.bangumiId != after.bangumiId,
            hikarinagiChanged = before.hikarinagiId != after.hikarinagiId,
            nextmoeChanged = before.nextmoeId != after.nextmoeId,
        )
    }

    private fun recordBindingRevisionLocked(
        uri: String,
        vndbChanged: Boolean,
        bangumiChanged: Boolean,
        hikarinagiChanged: Boolean,
        nextmoeChanged: Boolean,
    ) {
        if (!vndbChanged && !bangumiChanged && !hikarinagiChanged && !nextmoeChanged) return
        val current = bindingRevisions[uri] ?: BindingRevisionSnapshot()
        bindingRevisions[uri] = current.copy(
            vndb = if (vndbChanged) current.vndb + 1L else current.vndb,
            bangumi = if (bangumiChanged) current.bangumi + 1L else current.bangumi,
            hikarinagi = if (hikarinagiChanged) current.hikarinagi + 1L else current.hikarinagi,
            nextmoe = if (nextmoeChanged) current.nextmoe + 1L else current.nextmoe,
        )
    }

    /** 从持久游戏库中移除指定游戏（在游戏页或首页删除游戏时调用，保证库与最近列表一致）。 */
    internal fun removeGame(context: Context, uri: String): Boolean = gameWrites.update {
        var queued = false
        updateGames(context) { games ->
            val targets = games.filter { it.uri == uri }
            val remaining = games.filterNot { it.uri == uri }
            queued = enqueueSystemNnnRemoval(context, targets, retireCopy = true, remaining = remaining)
            remaining
        }
        queued
    }

    /**
     * 永久删除档案时清理它的攻略副本与导读缓存。[game] 的 uri 是档案的攻略键。
     * 游戏移出库只会让档案离线，不清理这些数据；其他离线档案引用的条目同样保留。
     */
    internal suspend fun cleanupDossierBook(context: Context, dossierId: String, game: ScanGame) {
        cleanupRemovedBooks(context, listOf(game), withPendingReferences = { use ->
            bookCleanupWrites.update { use(gamesCache.orEmpty().withGuideKeys(context)) }
        }) {
            GameLibraryRepository.loadGames(context).withGuideKeys(context) +
                GameLibraryRepository.loadDetachedDossiers(context)
                    .filter { it.dossierId != dossierId }.map { it.toModel(uri = it.guideKey) }
        }
    }

    private fun List<ScanGame>.withGuideKeys(context: Context) =
        map { it.copy(uri = GameDataKeys.of(context, it.uri).guide) }

    internal fun retryBookCatalogCleanup(context: Context) {
        GameLibraryRepository.post(context) { app ->
            attemptBookCleanup({ android.util.Log.w("BookGuideCleanup", "Could not retry catalog cleanup", it) }) {
                val durable = GameLibraryRepository.loadGames(app) +
                    GameLibraryRepository.loadDetachedDossiers(app).map { it.toModel() }
                bookCleanupWrites.update {
                    retryCatalogImageCleanup(app.filesDir, app.cacheDir, durable + gamesCache.orEmpty())
                }
            }
        }
    }

    internal fun enqueueSystemNnnRemoval(
        context: Context,
        games: List<ScanGame>,
        retireCopy: Boolean,
        remaining: List<ScanGame> = emptyList(),
    ): Boolean {
        val targets = try {
            games.asSequence().map(RuntimeModuleBindings::builtInSystemNnn)
                .filter { it.engine == EngineType.SYSTEMNNN && SystemNnnGameDirectory.committed(context, it.uri) != null }
                .map(ScanGame::uri).toList()
        } catch (failure: IOException) {
            throw SaveSyncException(SaveSyncError.SAVE_UNAVAILABLE, cause = failure)
        } catch (failure: SecurityException) {
            throw SaveSyncException(SaveSyncError.SAVE_UNAVAILABLE, cause = failure)
        }
        if (targets.isEmpty()) return false
        val queue = SystemNnnCleanupQueue.open(context)
        val referenced = remaining.mapNotNull { SystemNnnGameDirectory.sourceIdentity(it.uri) }.toSet()
        val sources = targets.associateWith { SystemNnnGameDirectory.sourceIdentity(it) }
        val retain = sources.values.filterNotNull()
            .filter { !retireCopy || it in referenced }.toSet()
        if (retain.isNotEmpty()) queue.retainCopies { SystemNnnGameDirectory.sourceIdentity(it) in retain }
        queue.add(sources.map { (uri, source) ->
            SystemNnnCleanupQueue.Target(uri, retireCopy && source != null && source !in referenced)
        })
        return true
    }

    // ============ 最近打开 ============

    fun recordRecentGame(context: Context, game: ScanGame) {
        synchronized(cacheLock) {
            // 同步回填主库缓存：applyDiff 全行 upsert 以缓存快照为准，不同步会让后续
            // 改名/重扫等整行写把 DB 的 last_opened_at 回滚到启动时的旧值（最近列表退化）。
            val games = loadGamesLocked(context)
            val recent = loadRecentGamesLocked(context)
            val openTime = System.currentTimeMillis()
            val touched = game.copy(openTime = openTime)
            gamesCache = games.map { if (it.uri == game.uri) it.copy(openTime = openTime) else it }
            recentGamesCache = (listOf(touched) + recent.filterNot { it.uri == game.uri }).take(GameLibraryDao.RECENT_LIMIT)
            GameLibraryRepository.post(context) { GameLibraryRepository.restoreRecent(it, listOf(touched)) }
        }
        notifyGamesChanged()
    }

    fun loadRecentGames(context: Context): List<ScanGame> =
        recentGamesCache ?: synchronized(cacheLock) {
            loadRecentGamesLocked(context)
        }

    private fun loadRecentGamesLocked(context: Context): List<ScanGame> =
        recentGamesCache ?: GameLibraryRepository.readBlocking(context) { GameLibraryRepository.loadRecentGames(it) }
            .also { recentGamesCache = it }

    /** 清除用户选中的打开记录；删除游戏时不传时间，清除该游戏的记录。 */
    fun removeRecentGame(context: Context, uri: String, expectedOpenedAt: Long? = null) {
        fun matches(game: ScanGame) = game.uri == uri && (expectedOpenedAt == null || game.openTime == expectedOpenedAt)
        synchronized(cacheLock) {
            val games = loadGamesLocked(context)
            val recent = loadRecentGamesLocked(context)
            recentGamesCache = recent.filterNot(::matches)
            // 主库缓存同步清零，避免后续整行 upsert 复活已移除的最近记录。
            gamesCache = games.map { if (matches(it)) it.copy(openTime = 0) else it }
            if (!skipPersistForTest) {
                GameLibraryRepository.post(context) { GameLibraryRepository.clearRecent(it, uri, expectedOpenedAt) }
            }
        }
    }

    internal fun updateRecentGames(
        context: Context,
        transform: (List<ScanGame>) -> List<ScanGame>,
    ): List<ScanGame> = synchronized(cacheLock) {
        val current = loadRecentGamesLocked(context)
        val updated = transform(current).toList()
        if (updated != current) {
            recentGamesCache = updated
            // 最近打开为派生视图：只回写保留条目的 openTime，被过滤条目对应游戏行已不在库中。
            if (!skipPersistForTest) {
                GameLibraryRepository.post(context) { GameLibraryRepository.restoreRecent(it, updated) }
            }
        }
        updated
    }

    // ============ 首页快捷启动（最多 3 个） ============

    fun loadQuickLaunch(context: Context): List<ScanGame> =
        quickLaunchCache ?: synchronized(cacheLock) {
            loadQuickLaunchLocked(context)
        }

    private fun loadQuickLaunchLocked(context: Context): List<ScanGame> =
        quickLaunchCache ?: GameLibraryRepository.readBlocking(context) { GameLibraryRepository.loadQuickLaunch(it) }
            .also { quickLaunchCache = it }

    fun isQuickLaunched(context: Context, uri: String): Boolean =
        loadQuickLaunch(context).any { it.uri == uri }

    /** 加入快捷启动。已存在视为成功；槽位满（MAX_QUICK_LAUNCH=3）返回 false。 */
    fun addQuickLaunch(context: Context, game: ScanGame): Boolean = synchronized(cacheLock) {
        val current = loadQuickLaunch(context)
        if (current.any { it.uri == game.uri }) return@synchronized true
        if (current.size >= GameLibraryDao.MAX_QUICK_LAUNCH) return@synchronized false
        saveQuickLaunch(context, current + game)
        true
    }

    fun removeQuickLaunch(context: Context, uri: String) {
        synchronized(cacheLock) {
            saveQuickLaunch(context, loadQuickLaunch(context).filterNot { it.uri == uri })
        }
    }

    /**
     * 用主游戏库最新数据刷新快捷启动快照（游戏页修改封面等后首页实时同步），并回写存储。
     * 快捷启动为 games 的关联视图（JOIN），标题/封面更新自动生效；不存在孤儿快照。
     */
    fun refreshQuickLaunch(context: Context): List<ScanGame> = synchronized(cacheLock) {
        val library = loadGames(context).associateBy { it.uri }
        val current = loadQuickLaunch(context)
        val refreshed = current.mapNotNull { library[it.uri] ?: it }
        if (refreshed != current) saveQuickLaunch(context, refreshed)
        refreshed
    }

    internal fun saveQuickLaunch(context: Context, games: List<ScanGame>) {
        synchronized(cacheLock) {
            val snapshot = games.toList()
            quickLaunchCache = snapshot
            if (!skipPersistForTest) {
                GameLibraryRepository.post(context) {
                    GameLibraryRepository.replaceQuickLaunch(it, snapshot.map { game -> game.uri })
                }
            }
            _quickLaunchRevision.value++
        }
    }

    /**
     * 快捷启动的原子「读-改-写」：加载、变换、保存同一把缓存锁内完成，
     * 避免并发路径（设置页直写 vs VM 命令队列）互相丢失更新。
     */
    internal fun updateQuickLaunch(context: Context, transform: (List<ScanGame>) -> List<ScanGame>) {
        synchronized(cacheLock) {
            saveQuickLaunch(context, transform(loadQuickLaunch(context)))
        }
    }

    // ============ 扫描根目录 ============

    fun saveRoot(context: Context, uri: Uri): List<String> = saveRoot(context, uri.toString())

    /**
     * 保存扫描根目录（支持 SAF URI 与真实路径）。
     * 真实路径会规范化：去除首尾空白与尾部路径分隔符（保留根目录 "/"），
     * 避免「/games」与「/games/」作为两个根重复保存、删除其一误清整目录游戏。
     */
    fun saveRoot(context: Context, rootPath: String): List<String> {
        val key = rootPath.trim().trimEnd('/').let { if (it.isEmpty()) "/" else it }
        synchronized(cacheLock) {
            val existing = loadRootsLocked(context).toMutableList()
            val added = !existing.contains(key)
            if (!added) return existing
            existing.add(key)
            rootsCache = existing.toList()
            GameLibraryRepository.post(context) { GameLibraryRepository.saveRoot(it, key) }
            _rootsRevision.value++
            return existing
        }
    }

    internal fun removeRootAndGames(context: Context, uri: Uri) = gameWrites.update {
        synchronized(cacheLock) {
            val root = uri.toString()
            val roots = loadRootsLocked(context)
            val games = loadGamesLocked(context)
            val removed = games.filter { isGameUnderRoot(root, it.uri) }
            if (root !in roots && removed.isEmpty()) return@synchronized
            val removedUris = removed.mapTo(HashSet()) { it.uri }
            val remaining = games.filterNot { it.uri in removedUris }
            enqueueSystemNnnRemoval(context, removed, retireCopy = true, remaining = remaining)
            rootsCache = roots - root
            gamesCache = remaining
            synchronized(bindingRevisionLock) { removedUris.forEach(bindingRevisions::remove) }
            recentGamesCache = recentGamesCache?.filterNot { it.uri in removedUris }
            quickLaunchCache = quickLaunchCache?.filterNot { it.uri in removedUris }
            GameLibraryRepository.post(context) {
                GameLibraryRepository.removeRootAndGames(it, root, removedUris)
            }
            if (!skipPersistForTest) GameDossiers.onLibraryChanged(context)
            _quickLaunchRevision.value++
            _rootsRevision.value++
            _libraryRevision.value++
        }
    }

    /** 外部逻辑（如运行时模块降级）直接改库后通知 UI 重新读取派生列表。 */
    fun notifyGamesChanged() {
        _libraryRevision.update { it + 1 }
    }

    fun loadRoots(context: Context): List<String> =
        rootsCache ?: synchronized(cacheLock) {
            loadRootsLocked(context)
        }

    private fun loadRootsLocked(context: Context): List<String> =
        rootsCache ?: GameLibraryRepository.readBlocking(context) { GameLibraryRepository.loadRoots(it) }
            .also { rootsCache = it }

    private fun isGameUnderRoot(rootUriText: String, gameUriText: String): Boolean =
        GameRootMatcher.isGameUnderRoot(rootUriText, gameUriText)
}
