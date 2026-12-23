package com.tyranor.next.core.cover

import android.content.Context
import android.util.Log
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameLibraryFacade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class CoverScrapeTaskState(
    val running: Boolean = false,
    val result: CoverScrapeResult? = null,
    /** 错误码而非文案；本地化由 UI 映射（`ui/cover/CoverErrorMessages.kt`）。 */
    val error: CoverErrorCode? = null,
    val eventId: Long = 0L,
)

/**
 * 批量刮削单条封面持久化通知：[game] 为已提交的行快照，四个修订号为写入排队时该行
 * 逐源绑定修订。收集方在应用回填前与实时修订号比对：任一来源推进（期间发生了绑定/解绑）
 * 即跳过该来源的缺失回填，防止迟到的批量刮削事件把用户刚解绑的条目 ID 重新写回 UI 状态
 * （DB 侧护栏见 [mergeScrapedCover]，UI 侧护栏见 `MainLibraryStateReducer.applyScrapedGame`）。
 */
data class ScrapedCoverUpdate(
    val game: ScanGame,
    val vndbRevision: Long,
    val bangumiRevision: Long,
    val hikarinagiRevision: Long,
    val nextmoeRevision: Long,
    val entryGeneration: Long,
)

object CoverScrapeTaskManager {
    private const val TAG = "CoverScrapeTask"

    private val _state = MutableStateFlow(CoverScrapeTaskState())
    val state: StateFlow<CoverScrapeTaskState> = _state.asStateFlow()
    private val _gameUpdates = MutableSharedFlow<ScrapedCoverUpdate>()
    val gameUpdates: SharedFlow<ScrapedCoverUpdate> = _gameUpdates.asSharedFlow()
    // 最近一次被任一界面确认消费的完成事件：刮削设置页 clearFinished 后，主库侧据此不再
    // 把同一次 scrapeEventId/scrapeMessage 发布进 MainLibraryUiState，避免返回 GameScreen 重复弹提示
    private val _acknowledgedEventId = MutableStateFlow(0L)
    val acknowledgedEventId: StateFlow<Long> = _acknowledgedEventId.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var job: Job? = null
    private var activeGeneration = 0L
    private var nextEventId = 0L

    fun start(context: Context, games: List<ScanGame>? = null, mode: ScrapeMode = ScrapeMode.LIBRARY): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (job?.isActive == true) return false
            val generation = ++activeGeneration
            _state.value = CoverScrapeTaskState(running = true)
            job = scope.launch {
                var changed = false
                try {
                    val (input, initialRevisions) = withContext(Dispatchers.IO) {
                        GameLibraryFacade.loadGamesWithBindingRevisions(appContext, games)
                    }
                    var titlesAccepted = 0
                    var coversAccepted = 0
                    var rejected = 0
                    var saveFailures = 0
                    val result = CoverScraperService.scrapeLibraryCovers(appContext, input, mode) { original, scraped ->
                        val (persisted, revisions, failed) = withContext(NonCancellable + Dispatchers.IO) {
                            val expectedRev = initialRevisions[original.uri]
                                ?: GameLibraryFacade.BindingRevisionSnapshot()
                            persistScrapedCover(appContext, original, scraped, expectedRev)
                        }
                        if (failed) {
                            saveFailures++
                        } else if (persisted != null && isCurrentGeneration(generation)) {
                            changed = true
                            if ((scraped.coverUri != original.coverUri || scraped.coverSource != original.coverSource) &&
                                persisted.coverUri == scraped.coverUri && persisted.coverSource == scraped.coverSource
                            ) coversAccepted++
                            if (scraped.titles != original.titles && persisted.titles == scraped.titles) titlesAccepted++
                            _gameUpdates.emit(
                                ScrapedCoverUpdate(
                                    game = persisted,
                                    vndbRevision = revisions.vndb,
                                    bangumiRevision = revisions.bangumi,
                                    hikarinagiRevision = revisions.hikarinagi,
                                    nextmoeRevision = revisions.nextmoe,
                                    entryGeneration = revisions.entryGeneration,
                                ),
                            )
                        } else if (persisted == null) {
                            rejected++
                        }
                    }
                    // 各行已分别提交，失败只计入对应游戏，其余游戏继续处理。
                    val mergedGames = withContext(NonCancellable + Dispatchers.IO) {
                        GameLibraryFacade.loadGames(appContext)
                    }
                    postFinished(generation, result.copy(
                        games = mergedGames, updatedCount = coversAccepted, titleCount = titlesAccepted,
                        skippedCount = result.skippedCount + rejected,
                        failedCount = result.failedCount + saveFailures,
                    ), error = null)
                } catch (e: CancellationException) {
                    postFinished(generation = generation, result = null, error = CoverErrorCode.CANCELLED)
                    throw e
                } catch (e: CoverSearchException) {
                    postFinished(generation = generation, result = null, error = e.error)
                } catch (e: Exception) {
                    // 底层 message 只作日志线索，不外泄给 UI（AGENTS.md 错误处理协议）
                    Log.w(TAG, "cover scrape task failed", e)
                    postFinished(generation = generation, result = null, error = CoverErrorCode.UNKNOWN)
                } finally {
                    if (changed) GameLibraryFacade.notifyGamesChanged()
                    synchronized(lock) {
                        if (generation == activeGeneration) {
                            job = null
                        }
                    }
                }
            }
        }
        return true
    }

    fun clearFinished(eventId: Long) {
        synchronized(lock) {
            val current = _state.value
            if (!current.running && current.eventId == eventId) {
                _state.value = current.copy(result = null, error = null)
                _acknowledgedEventId.value = eventId
            }
        }
    }

    /**
     * 单行落库刮削封面并回收被替换的旧图；返回已提交的行（null = 未采纳）与入队前采集的
     * 逐源绑定修订快照（见 [GameLibraryFacade.commitCoverUpdate]）。
     */
    internal fun persistScrapedCover(
        context: Context,
        original: ScanGame,
        scraped: ScanGame,
        expectedRevision: GameLibraryFacade.BindingRevisionSnapshot = GameLibraryFacade.BindingRevisionSnapshot(),
    ): GameLibraryFacade.CoverCommit {
        val commit = GameLibraryFacade.commitCoverUpdate(
            context, original.uri, expectedGeneration = expectedRevision.entryGeneration,
        ) { current ->
            val currentRevision = GameLibraryFacade.bindingRevision(current.uri)
            mergeScrapedCover(
                current = current,
                original = original,
                scraped = scraped,
                vndbRevisionUnchanged = currentRevision.vndb == expectedRevision.vndb,
                bangumiRevisionUnchanged = currentRevision.bangumi == expectedRevision.bangumi,
                hikarinagiRevisionUnchanged = currentRevision.hikarinagi == expectedRevision.hikarinagi,
                nextmoeRevisionUnchanged = currentRevision.nextmoe == expectedRevision.nextmoe,
            )
        }
        if (scraped.coverUri == original.coverUri) return commit
        val persisted = commit.game
        if (persisted != null && persisted.coverUri == scraped.coverUri) {
            // 换封面成功后清理被替换的旧图。mergeScrapedCover 仅在 current 与任务快照一致时生效，
            // 因此此时 original.coverUri 就是落库前的旧封面；deleteCachedCover 只在 covers_remote
            // 目录内删除，并自动跳过与新封面相同的文件。
            CoverImageCache.deleteCachedCover(context, original.coverUri, exceptUri = persisted.coverUri)
            return commit
        }
        if (commit.committedCoverUri != scraped.coverUri) {
            discardUncommittedCover(context, scraped.coverUri, original.coverUri)
        }
        return commit
    }

    private fun isCurrentGeneration(generation: Long): Boolean = synchronized(lock) {
        generation == activeGeneration
    }

    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        val activeJob = synchronized(lock) {
            activeGeneration += 1L
            val current = job
            job = null
            nextEventId = 0L
            _state.value = CoverScrapeTaskState()
            _acknowledgedEventId.value = 0L
            current
        }
        if (activeJob != null) {
            runBlocking { activeJob.cancelAndJoin() }
        }
    }

    private suspend fun postFinished(generation: Long, result: CoverScrapeResult?, error: CoverErrorCode?) {
        // NonCancellable：取消路径也要把终态写入，否则 running 永久停留在 true；
        // 按任务代次隔离，resetForTest() 后滞后退出的旧任务不再回写 _state。
        withContext(NonCancellable) {
            synchronized(lock) {
                if (generation != activeGeneration) return@withContext
                job = null
                nextEventId += 1
                val eventId = nextEventId
                _state.value = CoverScrapeTaskState(
                    running = false,
                    result = result,
                    error = error,
                    eventId = eventId,
                )
            }
        }
    }
}

/** 只在封面仍与任务启动快照一致时应用结果，避免覆盖用户同时进行的手动换封面。 */
internal fun mergeScrapedCover(
    current: ScanGame,
    original: ScanGame,
    scraped: ScanGame,
    vndbRevisionUnchanged: Boolean = true,
    bangumiRevisionUnchanged: Boolean = true,
    hikarinagiRevisionUnchanged: Boolean = true,
    nextmoeRevisionUnchanged: Boolean = true,
): ScanGame {
    val sameBinding = vndbRevisionUnchanged && bangumiRevisionUnchanged && hikarinagiRevisionUnchanged && nextmoeRevisionUnchanged
    val titles = if (sameBinding && current.title == original.title && current.titles == original.titles) {
        scraped.titles
    } else current.titles
    if (current.coverUri != original.coverUri || current.coverSource != original.coverSource) {
        return if (titles == current.titles) current else current.copy(titles = titles)
    }
    return current.copy(
        titles = titles,
        coverUri = scraped.coverUri,
        coverSource = scraped.coverSource,
        // 已有绑定优先。逐源检查修订号，防止任务期间先绑定再解绑的 ID 被回填（BK-40）。
        vndbId = current.vndbId?.takeIf { it.isNotBlank() }
            ?: scraped.vndbId?.takeIf { it.isNotBlank() && vndbRevisionUnchanged && current.vndbId == original.vndbId },
        bangumiId = current.bangumiId?.takeIf { it.isNotBlank() }
            ?: scraped.bangumiId?.takeIf { it.isNotBlank() && bangumiRevisionUnchanged && current.bangumiId == original.bangumiId },
        hikarinagiId = current.hikarinagiId?.takeIf { it.isNotBlank() }
            ?: scraped.hikarinagiId?.takeIf { it.isNotBlank() && hikarinagiRevisionUnchanged && current.hikarinagiId == original.hikarinagiId },
        nextmoeId = current.nextmoeId?.takeIf { it.isNotBlank() }
            ?: scraped.nextmoeId?.takeIf { it.isNotBlank() && nextmoeRevisionUnchanged && current.nextmoeId == original.nextmoeId },
        metadataTitle = current.metadataTitle?.takeIf { it.isNotBlank() }
            ?: scraped.metadataTitle?.takeIf { it.isNotBlank() },
    )
}
