package com.tyranor.next.core.game.dossier

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import com.core.engine.EnginePrefs
import com.tyranor.next.core.cover.CoverImageCache
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.guide.WorkGuideService
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.notes.GameNotesStore
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.playtime.PlaytimeRecordLogic
import com.tyranor.next.core.game.save.GameSaveException
import com.tyranor.next.core.game.save.SaveErrorCode
import com.tyranor.next.core.game.save.sync.SaveSyncError
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.save.sync.SaveSyncRuntime
import com.tyranor.next.core.game.storage.GameDataKeys
import com.tyranor.next.core.game.storage.GameDossierDao
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameLibraryDatabase
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.GameKeys
import com.tyranor.next.core.game.storage.GameLibraryRepository
import com.tyranor.next.core.game.storage.dossierDataKey
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 游戏档案的业务入口。档案 id 与路径无关；游戏离库后档案转为离线，数据原样保留，直到用户在「游戏档案」页删除。
 *
 * 时长、设置、书笺和攻略跟着档案自己的键走，关联与解除只改指向；只有合并时长和独立存档需要搬动，
 * 搬动先写日志再动手，任何一步中断都能续做，且从不覆盖目标已有的内容。关联、解除、删除、导出串行执行。
 */
object GameDossiers {
    private const val TAG = "GameDossiers"
    private val operations = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** null 表示还没有从库里读出来。 */
    @Volatile
    private var retainedCovers: Set<String>? = null

    // ============ 库生命周期 ============

    /** 库预热完成后：给旧版本遗留的数据补建离线档案，并续做上次没搬完的数据。 */
    internal fun onLibraryReady(context: Context) {
        val app = context.applicationContext
        scope.launch {
            maintain("RECOVER") {
                // 先读出封面引用；补建的历史档案没有封面，不影响结果。
                refreshRetainedCovers(app)
                adoptOrphans(app)
                operations.withLock { resumePending(app) }
            }
        }
    }

    /** 条目增减后：接回的档案把保管的存档放回原位，让出路径的档案收走自己的存档。失败留待下次启动。 */
    internal fun onLibraryChanged(context: Context) {
        val app = context.applicationContext
        scope.launch {
            maintain("TRANSFER") {
                GameLibraryRepository.awaitPendingWrites()
                GameLibraryFacade.notifyGamesChanged()
                refreshRetainedCovers(app)
                operations.withLock { resumePending(app) }
            }
        }
    }

    /**
     * 启动 [game] 前续做与它有关的存档搬动。返回 false 表示上一份档案的存档还占着它的存档目录，
     * 此时启动会让新游戏读到旧存档，应稍后重试。放回失败不影响启动，存档仍在档案里。
     */
    internal suspend fun settleSaves(context: Context, game: ScanGame): Boolean {
        GameLibraryRepository.awaitPendingWrites()
        val app = context.applicationContext
        suspend fun pending() = dao(app).pending().map { row ->
            row.dossierId to DossierMove.decode(row.pendingMoves).filter { it.store == DossierStore.SAVES }
        }.filter { it.second.isNotEmpty() }
        if (pending().isEmpty()) return true
        val saves = DossierSaves(app)
        fun related(moves: List<DossierMove>) =
            moves.any { it.from == game.uri || it.to == game.uri } || saves.occupies(moves, game)
        if (pending().none { related(it.second) }) return true
        return operations.withLock {
            for ((id, moves) in pending()) if (related(moves)) DossierTransfers(app).run(id)
            !saves.occupies(pending().flatMap { it.second }, game)
        }
    }

    private suspend fun maintain(stage: String, action: suspend () -> Unit) = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "DOSSIER_$stage", error = failure)
        Log.w(TAG, "Dossier maintenance failed: $stage", failure)
        Unit
    }

    private suspend fun resumePending(context: Context) {
        for (row in dao(context).pending()) DossierTransfers(context).run(row.dossierId)
    }

    internal suspend fun adoptOrphans(context: Context) {
        val overrides = context.getSharedPreferences(EnginePrefs.GAME_OVERRIDES_PREFS, Context.MODE_PRIVATE)
        val keys = GamePlaytimeRepository.totals(context).keys + overrides.all.keys + GameNotesStore.savedKeys(context)
        fun missing(rows: List<GameDossierEntity>) =
            orphanDossiers(keys, rows, System.currentTimeMillis(), ::dossierFolderName)
        // 平常启动没有遗留数据，不为此触发一次整库镜像写回。
        if (missing(dao(context).all()).isEmpty() && GameLibraryRepository.hasDossierMirror(context)) return
        GameLibraryRepository.writeAwaited(context) { app, control ->
            val rows = missing(dao(app).all())
            control.beginCommit()
            if (rows.isNotEmpty()) dao(app).upsert(rows)
        }
    }

    internal suspend fun refreshRetainedCovers(context: Context) {
        retainedCovers = dao(context).retainedCovers().toSet()
    }

    @androidx.annotation.VisibleForTesting
    internal fun seedRetainedCoversForTest(covers: Set<String>?) {
        retainedCovers = covers
    }

    /** 离线档案仍在使用的封面；更换或清理其他游戏的封面时不得删除同一个文件。引用尚未读出时一律保留。 */
    internal fun retainsCover(coverUri: String): Boolean = retainedCovers?.contains(coverUri) ?: true

    /** 库条目删除后接管其数据的档案 id。没有档案时返回 null，调用方应保留全部数据。 */
    internal suspend fun detachedIdFor(context: Context, uri: String): String? {
        GameLibraryRepository.awaitPendingWrites()
        return dao(context).detached().firstOrNull { it.reattachUri == uri }?.dossierId
    }

    // ============ 查询 ============

    suspend fun list(context: Context): List<GameDossier> = withContext(Dispatchers.IO) {
        GameLibraryRepository.awaitPendingWrites()
        GamePlaytimeRepository.refresh(context)
        val totals = GamePlaytimeRepository.totals(context)
        val games = GameLibraryFacade.loadGames(context).associateBy(ScanGame::uri)
        dao(context).all().map { it.toDossier(games, totals) }
            .sortedWith(compareByDescending(GameDossier::lastActivityAt).thenBy { it.game.title })
    }

    /** 关联中但游戏目录已经不在的档案 id。需要访问存储，列表先显示、再补上这个状态。 */
    suspend fun missingPaths(context: Context, dossiers: List<GameDossier>): Set<String> = withContext(Dispatchers.IO) {
        val data = DossierData(context)
        dossiers.filter { it.linked && data.isPathMissing(it.game) }.mapTo(HashSet()) { it.id }
    }

    suspend fun details(context: Context, id: String): DossierResult<GameDossierDetails> = withContext(Dispatchers.IO) {
        attempt {
            val row = find(context, id)
            val data = DossierData(context)
            val games = GameLibraryFacade.loadGames(context).associateBy(ScanGame::uri)
            val snapshots = GamePlaytimeRepository.snapshots(context, row.playtimeKey)
            val history = PlaytimeRecordLogic.historyFor(row.playtimeKey, snapshots, ZoneId.systemDefault())
            val dossier = row.toDossier(games, mapOf(row.playtimeKey to history.totalMillis))
            val files = data.saveFiles(row).flatMap { it.second }
            GameDossierDetails(
                dossier = dossier,
                history = history,
                settingCount = data.settings(row.settingsKey)?.length() ?: 0,
                notes = data.notes(row.notesKey) ?: GameNotes(),
                guide = LocalGuideStore.current(context, row.guideKey),
                saveCount = files.size,
                saveBytes = files.sumOf(File::length),
                versionCount = data.versionFiles(row).size,
                work = dossier.game.nextmoeId?.let { WorkGuideService.cachedWork(context, it) },
            )
        }
    }

    /** 可关联到 [gameUri] 的档案：离线档案，以及目录已经不在的条目所用的档案。相似的排在前面，但不自动关联。 */
    suspend fun candidates(context: Context, gameUri: String): List<GameDossierCandidate> = try {
        findCandidates(context, gameUri)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "DOSSIER_CANDIDATES", error = failure)
        throw failure
    }

    private suspend fun findCandidates(context: Context, gameUri: String) = withContext(Dispatchers.IO) {
        val game = GameLibraryFacade.loadGames(context).firstOrNull { it.uri == gameUri }
            ?: return@withContext emptyList<GameDossierCandidate>()
        val data = DossierData(context)
        list(context).mapNotNull { dossier ->
            val missing = dossier.linked && dossier.game.uri != gameUri && data.isPathMissing(dossier.game)
            if (dossier.linked && !missing) return@mapNotNull null
            GameDossierCandidate(dossier, matchDossier(game, dossier.game, ::dossierFolderName), missing)
        }.sortedWith(
            compareBy<GameDossierCandidate> { it.match }
                .thenBy { it.dossier.game.engine != game.engine }
                .thenBy { it.dossier.replaced }
                .thenByDescending { it.dossier.lastActivityAt },
        )
    }

    suspend fun preview(context: Context, id: String, gameUri: String): DossierResult<DossierLinkPreview> =
        withContext(Dispatchers.IO) {
            attempt {
                GamePlaytimeRepository.refresh(context)
                val stale = requireAvailable(context, id, gameUri)
                val target = target(context, id, gameUri)
                val comparison = DossierData(context).compare(target.dossier, target.current, target.game)
                val totals = GamePlaytimeRepository.totals(context)
                val saved = target.dossier.toModel()
                DossierLinkPreview(
                    dossierId = id,
                    replacedId = target.current.dossierId,
                    dossierTitle = saved.title,
                    dossierEngine = saved.engine,
                    dossierTitles = saved.titles,
                    game = target.game,
                    dossierPlaytimeMillis = totals[target.dossier.playtimeKey] ?: 0L,
                    gamePlaytimeMillis = totals[target.current.playtimeKey] ?: 0L,
                    restores = comparison.presence.filterValues { it == DossierPresence.DOSSIER_ONLY }.keys,
                    conflicts = comparison.presence.filterValues { it == DossierPresence.CONFLICT }.keys,
                    savesHeld = comparison.savesHeld,
                    removesOldEntry = stale != null,
                )
            }
        }

    // ============ 关联、解除与删除 ============

    /**
     * 把档案 [id] 关联到 [gameUri]：时长合并，其余数据按 [choices] 逐项决定用哪一份档案的键。
     * 落选的数据留在被换下的档案里；没有落选内容时，那份档案随即删除。
     * [replacedId] 是用户核对时当前游戏所用的档案，已经换过就不执行。
     */
    suspend fun link(
        context: Context,
        id: String,
        gameUri: String,
        choices: Map<DossierField, DossierSide>,
        replacedId: String? = null,
    ): DossierResult<Unit> = mutate(context) {
        val data = DossierData(context)
        val stale = requireAvailable(context, id, gameUri)
        val confirmed = target(context, id, gameUri)
        if (replacedId != null && confirmed.current.dossierId != replacedId) fail(DossierError.CHANGED)
        val comparison = data.compare(confirmed.dossier, confirmed.current, confirmed.game)
        val plan = DossierLinkPlan(comparison.presence, choices)
        if (!plan.complete) fail(DossierError.UNRESOLVED_CONFLICT)
        // 全部确认之后才移除旧条目；移除只让档案离线，对比结果不变。
        if (stale != null) release(context, stale)
        val (dossier, replaced, game) = target(context, id, gameUri)
        val linked = plan.mergedProfile(dossier, game, data::isManagedCover)
        val moves = plan.moves(dossier, replaced, game, comparison.sameSaveDirectory)
        val now = System.currentTimeMillis()
        // 与生成计划时读到的资料比较：中途更新过的话，冲突判断已经过时。
        commit(context, listOf(dossier, replaced), confirmed.game, linked, now) {
            listOf(
                // 先让出路径，再由新关联的档案占用。
                replaced.withSnapshot(plan.replacedProfile(dossier, game), now)
                    .withKeys(plan.replacedKeys(dossier.keys, replaced.keys))
                    .copy(boundUri = null, reattachUri = null, detachedAt = now, replacedBy = id),
                dossier.withSnapshot(linked, now).withKeys(plan.linkedKeys(dossier.keys, replaced.keys)).copy(
                    boundUri = gameUri, reattachUri = null, detachedAt = null, replacedBy = null,
                    pendingMoves = DossierMove.encode(moves),
                ),
            )
        }
        // 关联已经提交，数据没搬完时留在待办里续做；被换下的档案此时不能判断为空。
        if (!DossierTransfers(context).run(id)) fail(DossierError.PARTIAL)
        if (!plan.keepsReplaced) {
            val leftover = find(context, replaced.dossierId)
            // 它可能还保管着更早收进来的存档，例如换引擎之前的那一份。
            if (data.saveFiles(leftover).isEmpty() && data.versionFiles(leftover).isEmpty()) {
                discard(context, data, leftover)
            }
        }
    }

    /** 解除错误的关联：档案带走全部数据转为离线，游戏换成一份新的空档案。 */
    suspend fun unlink(context: Context, id: String): DossierResult<Unit> = mutate(context) {
        val row = find(context, id)
        val uri = row.boundUri ?: fail(DossierError.CHANGED)
        val game = GameLibraryFacade.loadGames(context).firstOrNull { it.uri == uri } ?: fail(DossierError.CHANGED)
        requireIdle(context, game)
        requireSettled(context, row)
        GamePlaytimeRepository.refresh(context)
        val fresh = game.copy(
            title = if (game.engine.isManual) game.title else dossierFolderName(uri).ifBlank { game.title },
            titles = GameTitles.Empty,
            coverUri = null, coverSource = null, vndbId = null, bangumiId = null, hikarinagiId = null,
            nextmoeId = null, metadataTitle = null, launchFile = null, openTime = 0L,
        )
        val now = System.currentTimeMillis()
        val freshId = DossierLedger.newId()
        commit(context, listOf(row), game, fresh, now) {
            listOf(
                row.withSnapshot(game, now).copy(
                    boundUri = null, reattachUri = null, detachedAt = now,
                    pendingMoves = DossierMove.encode(DossierMove.parkSaves(uri, id, game)),
                ),
                // 原来的键留给解除下来的档案，新档案从自己的空键开始。
                GameDossierEntity.create(freshId, fresh, now, keys = GameKeys.of(dossierDataKey(freshId))),
            )
        }
        if (!DossierTransfers(context).run(id)) fail(DossierError.PARTIAL)
    }

    /** 永久删除离线档案及其应用内数据，不触碰游戏目录。关联中的档案必须先从库中移除或解除关联。 */
    suspend fun delete(context: Context, id: String): DossierResult<Unit> = mutate(context) {
        val row = find(context, id)
        if (row.boundUri != null) fail(DossierError.IN_USE)
        requireSettled(context, row)
        val data = DossierData(context)
        val uri = row.reattachUri
        if (uri != null) requireIdle(context, row.toModel(uri = uri))
        discard(context, data, if (uri == null) row else withdraw(context, data, row, uri))
    }

    /** 导出一份完整档案（ZIP）。应用内数据保持不变。 */
    suspend fun export(context: Context, id: String, destination: Uri): DossierResult<Unit> =
        withContext(Dispatchers.IO) {
            operations.withLock {
                attempt {
                    val row = find(context, id)
                    // 没搬完时只能读到一部分数据，不能当成完整档案导出。
                    requireSettled(context, row)
                    val live = row.boundUri?.let { uri ->
                        GameLibraryFacade.loadGames(context).firstOrNull { it.uri == uri }
                    }
                    row.savesUri?.let { requireIdle(context, live ?: row.toModel(uri = it)) }
                    GameDossierExporter(context).export(row, live ?: row.toModel(), destination)
                }
            }
        }

    private suspend fun mutate(context: Context, action: suspend () -> Unit): DossierResult<Unit> {
        val result = withContext(Dispatchers.IO) {
            operations.withLock {
                // 提交后必须搬完数据再返回；页面关闭不应把操作拦腰截断。
                withContext(NonCancellable) {
                    attempt { action() }.also { maintain("COVERS") { refreshRetainedCovers(context) } }
                }
            }
        }
        GameLibraryFacade.notifyGamesChanged()
        return result
    }

    private suspend fun <T> attempt(action: suspend () -> T): DossierResult<T> = try {
        DossierResult.Success(action())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: DossierFailure) {
        DossierResult.Failure(failure.error)
    } catch (failure: Exception) {
        AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "DOSSIER", error = failure)
        Log.w(TAG, "Dossier operation failed", failure)
        val running = (failure as? GameSaveException)?.code == SaveErrorCode.ENGINE_RUNNING ||
            (failure as? SaveSyncException)?.code == SaveSyncError.GAME_RUNNING
        DossierResult.Failure(if (running) DossierError.GAME_RUNNING else DossierError.STORAGE)
    }

    private class DossierFailure(val error: DossierError) : Exception()

    private fun fail(error: DossierError): Nothing = throw DossierFailure(error)

    private fun requireIdle(context: Context, game: ScanGame) {
        if (SaveSyncRuntime.isGameRunning(context, game)) fail(DossierError.GAME_RUNNING)
    }

    private suspend fun requireSettled(context: Context, vararg rows: GameDossierEntity) {
        val pending = dao(context).pending()
        if (rows.any { DossierMove.touches(it, pending) }) fail(DossierError.INCOMPLETE)
    }

    private fun dao(context: Context): GameDossierDao = GameLibraryDatabase.get(context).gameDossierDao()

    private suspend fun find(context: Context, id: String): GameDossierEntity {
        GameLibraryRepository.awaitPendingWrites()
        return dao(context).find(id) ?: fail(DossierError.NOT_FOUND)
    }

    private data class LinkTarget(
        val dossier: GameDossierEntity,
        val current: GameDossierEntity,
        val game: ScanGame,
    )

    private suspend fun target(context: Context, id: String, gameUri: String): LinkTarget {
        val row = find(context, id)
        val games = GameLibraryFacade.loadGames(context)
        // 快照只在离线时更新；仍挂在失效条目上的档案以库里的现有资料为准，与移除后的快照一致。
        val dossier = games.firstOrNull { it.uri == row.boundUri }?.let { row.withSnapshot(it, row.updatedAt) } ?: row
        val current = dao(context).findBound(gameUri) ?: fail(DossierError.CHANGED)
        val game = games.firstOrNull { it.uri == gameUri } ?: fail(DossierError.CHANGED)
        if (current.dossierId == id) fail(DossierError.IN_USE)
        requireIdle(context, game)
        requireSettled(context, dossier, current)
        return LinkTarget(dossier, current, game)
    }

    /** 档案行与库条目在同一事务内更新。[expected] 或条目资料 [current] 变过就不再执行，由用户重新确认。 */
    private suspend fun commit(
        context: Context,
        expected: List<GameDossierEntity>,
        current: ScanGame,
        game: ScanGame,
        now: Long,
        rows: () -> List<GameDossierEntity>,
    ) {
        val committed = GameLibraryFacade.withoutRegistration {
            GameLibraryRepository.writeAwaited(context) { app, control ->
                control.beginCommit()
                val database = GameLibraryDatabase.get(app)
                database.withTransaction {
                    val dossiers = database.gameDossierDao()
                    if (expected.any { dossiers.find(it.dossierId) != it }) return@withTransaction false
                    val library = database.gameLibraryDao()
                    val existing = library.gamesWithTitles(listOf(game.uri)).singleOrNull() ?: return@withTransaction false
                    // 后台刮削可能刚写入新封面或绑定，不能用旧资料盖掉。
                    if (!sameDossierProfile(existing.toModel(), current)) return@withTransaction false
                    for (row in rows()) dossiers.upsert(listOf(row))
                    library.replaceProfile(existing.game, game, now)
                    true
                }.also { if (it) GameDataKeys.publish(app, database.gameDossierDao().all()) }
            }.also { if (it) GameLibraryFacade.applyDossierProfile(game) }
        }
        if (!committed) fail(DossierError.CHANGED)
    }

    /**
     * 档案离线时返回 null；仍挂在目录已不存在的旧条目上时返回该条目，关联前需要先移除它。
     * 目录还在则拒绝，避免抢走别的游戏的档案。
     */
    private suspend fun requireAvailable(context: Context, id: String, gameUri: String): ScanGame? {
        val bound = find(context, id).boundUri ?: return null
        val stale = GameLibraryFacade.loadGames(context).firstOrNull { it.uri == bound }
            ?: fail(DossierError.CHANGED)
        if (bound == gameUri || !DossierData(context).isPathMissing(stale)) fail(DossierError.IN_USE)
        requireIdle(context, stale)
        return stale
    }

    private suspend fun release(context: Context, stale: ScanGame) {
        GameLibraryFacade.removeGame(context, stale.uri)
        GameLibraryFacade.removeRecentGame(context, stale.uri)
        GameLibraryFacade.removeQuickLaunch(context, stale.uri)
        GameLibraryRepository.awaitPendingWrites()
    }

    /**
     * 永久删除前先放弃自动接回，并把原位置的存档收进档案。取消接回与离线复查在同一事务里，之后重扫
     * 同一路径只会新建另用一套键的档案；中断或失败时档案仍在列表里，续做完可以再次删除。
     */
    private suspend fun withdraw(
        context: Context,
        data: DossierData,
        row: GameDossierEntity,
        uri: String,
    ): GameDossierEntity {
        val game = row.toModel(uri = uri)
        val directory = data.saves.directory(game)
        // 别的游戏或离线档案还在用同一个存档目录时不动它。
        val shared = directory != null &&
            data.saves.sharedWithOthers(directory, data.saves.claimants(), setOf(uri))
        val moves = DossierMove.parkSaves(uri, row.dossierId, game)
            .filterNot { shared && it.store == DossierStore.SAVES }
        val withdrawn = GameLibraryFacade.withoutRegistration {
            GameLibraryRepository.writeAwaited(context) { app, control ->
                control.beginCommit()
                val database = GameLibraryDatabase.get(app)
                database.withTransaction {
                    val dossiers = database.gameDossierDao()
                    if (dossiers.find(row.dossierId) != row) return@withTransaction false
                    dossiers.upsert(listOf(row.copy(reattachUri = null, pendingMoves = DossierMove.encode(moves))))
                    true
                }
            }
        }
        if (!withdrawn) fail(DossierError.CHANGED)
        if (!DossierTransfers(context).run(row.dossierId)) fail(DossierError.INCOMPLETE)
        return find(context, row.dossierId)
    }

    /** 清除不再挂在任何路径上的档案。数据先删、档案行最后删：中途失败时档案仍在列表里，可以再次删除。 */
    private suspend fun discard(context: Context, data: DossierData, row: GameDossierEntity) {
        check(row.savesUri == null) { "Dossier is still attached to a game path" }
        data.saves.vault.delete(row.dossierId)
        GamePlaytimeRepository.delete(context, row.playtimeKey)
        PerGameSettingsStore.clearByKey(context, row.settingsKey)
        GameNotesStore.delete(context, row.notesKey)
        GameLibraryFacade.cleanupDossierBook(context, row.dossierId, row.toModel(uri = row.guideKey))
        // 上面的清理尽力而为、不报告失败；攻略删不掉时这里抛出，保留档案让用户可以重试。
        LocalGuideStore.removeAndWait(context, row.guideKey, report = { Log.w(TAG, "Could not clean up guide body", it) })
        GameLibraryRepository.writeAwaited(context) { app, control ->
            control.beginCommit()
            dao(app).deleteDetached(row.dossierId)
        }
        refreshRetainedCovers(context)
        val cover = row.coverUri ?: return
        if (GameLibraryFacade.loadGames(context).none { it.coverUri == cover }) {
            CoverImageCache.deleteCachedCover(context, cover)
        }
    }

    private fun GameDossierEntity.toDossier(games: Map<String, ScanGame>, totals: Map<String, Long>) = GameDossier(
        id = dossierId,
        game = boundUri?.let(games::get) ?: toModel(),
        linked = boundUri != null,
        createdAt = createdAt,
        detachedAt = detachedAt,
        replaced = replacedBy != null && boundUri == null,
        incomplete = pendingMoves != null,
        playtimeMillis = totals[playtimeKey] ?: 0L,
    )
}
