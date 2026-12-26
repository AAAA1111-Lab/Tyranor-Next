package com.tyranor.next.ui.game

import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.cover.CoverErrorCode
import com.tyranor.next.core.cover.CoverSearchCandidate
import com.tyranor.next.core.cover.CoverSearchResult
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.playtime.localPlaytimeMillisToMinutes
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.auth.BangumiAuthStore
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.auth.NextMoeAuthStore
import com.tyranor.next.core.auth.VndbAuthStore
import com.tyranor.next.core.auth.VndbPermissionTier
import com.tyranor.next.core.auth.evaluateVndbPermissionTier
import com.tyranor.next.core.status.BangumiCollectTypes
import com.tyranor.next.core.status.HikarinagiStatuses
import com.tyranor.next.core.status.NextMoeWorkStates
import com.tyranor.next.core.status.PLAY_STATUS_LOG_TAG
import com.tyranor.next.core.status.PlayStatusError
import com.tyranor.next.core.status.PlayStatusException
import com.tyranor.next.core.status.PlayStatusService
import com.tyranor.next.core.status.VndbLabels
import com.tyranor.next.core.status.isHikarinagiStatus
import com.tyranor.next.core.status.isNextMoeWorkState
import com.tyranor.next.core.status.vndbLabelsToUnset
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.AppSearchField
import com.tyranor.next.ui.common.appDialogSecondaryTextColor
import com.tyranor.next.ui.common.dialogListHeight
import com.tyranor.next.ui.common.formatPlaytimeMinutesCompact
import com.tyranor.next.ui.common.NoIndication
import com.tyranor.next.ui.common.RefreshRuntimeModulePlaytime
import com.tyranor.next.ui.common.observeGamePlaytime
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.motion.rememberLastNonNull
import com.tyranor.next.ui.common.motion.shakeOnTrigger
import com.tyranor.next.ui.common.notice.AppNotice
import com.tyranor.next.ui.cover.coverErrorMessage
import com.tyranor.next.ui.cover.coverSourceTitle
import com.tyranor.next.ui.cover.playStatusErrorMessage
import com.tyranor.next.ui.cover.playStatusError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PlayStatusOption(val code: String, val labelRes: Int)

private val bangumiStatusOptions = listOf(
    PlayStatusOption(BangumiCollectTypes.WISH.toString(), R.string.play_status_bangumi_wish),
    PlayStatusOption(BangumiCollectTypes.DONE.toString(), R.string.play_status_bangumi_done),
    PlayStatusOption(BangumiCollectTypes.DOING.toString(), R.string.play_status_bangumi_doing),
    PlayStatusOption(BangumiCollectTypes.ON_HOLD.toString(), R.string.play_status_bangumi_on_hold),
    PlayStatusOption(BangumiCollectTypes.DROPPED.toString(), R.string.play_status_bangumi_dropped),
)

private val vndbStatusOptions = listOf(
    PlayStatusOption(VndbLabels.PLAYING.toString(), R.string.play_status_vndb_playing),
    PlayStatusOption(VndbLabels.FINISHED.toString(), R.string.play_status_vndb_finished),
    PlayStatusOption(VndbLabels.STALLED.toString(), R.string.play_status_vndb_stalled),
    PlayStatusOption(VndbLabels.DROPPED.toString(), R.string.play_status_vndb_dropped),
)

private val hikarinagiStatusOptions = listOf(
    PlayStatusOption(HikarinagiStatuses.PLAN, R.string.play_status_hikarinagi_plan),
    PlayStatusOption(HikarinagiStatuses.COMPLETED, R.string.play_status_hikarinagi_completed),
    PlayStatusOption(HikarinagiStatuses.GOING, R.string.play_status_hikarinagi_going),
    PlayStatusOption(HikarinagiStatuses.ON_HOLD, R.string.play_status_hikarinagi_on_hold),
    PlayStatusOption(HikarinagiStatuses.DROPPED, R.string.play_status_hikarinagi_dropped),
)

private val nextmoeStatusOptions = listOf(
    PlayStatusOption(NextMoeWorkStates.WISH, R.string.play_status_nextmoe_wish),
    PlayStatusOption(NextMoeWorkStates.DONE, R.string.play_status_nextmoe_done),
    PlayStatusOption(NextMoeWorkStates.DOING, R.string.play_status_nextmoe_doing),
    PlayStatusOption(NextMoeWorkStates.ON_HOLD, R.string.play_status_nextmoe_on_hold),
    PlayStatusOption(NextMoeWorkStates.DROPPED, R.string.play_status_nextmoe_dropped),
)

private fun statusOptionText(context: Context, options: List<PlayStatusOption>, code: String?): String? =
    code?.let { target -> options.firstOrNull { it.code == target } }
        ?.let { AppLocaleController.wrap(context).getString(it.labelRes) }

internal fun boundIdForSource(game: ScanGame, source: String): String? = when (source) {
    AppSettingsStore.COVER_SOURCE_BANGUMI -> game.bangumiId
    AppSettingsStore.COVER_SOURCE_VNDB -> game.vndbId
    AppSettingsStore.COVER_SOURCE_HIKARINAGI -> game.hikarinagiId
    AppSettingsStore.COVER_SOURCE_NEXTMOE -> game.nextmoeId
    else -> null
}?.takeIf { it.isNotBlank() }

/**
 * 屏幕旋转重建后校验 rememberSaveable 恢复的二级弹窗目标来源：
 * 若异步解绑已落库并刷新 game，关闭过时的状态选择弹窗；若异步绑定已落库并刷新 game，关闭过时的搜索绑定弹窗。
 */
internal fun reconcilePlayStatusSubDialogSources(
    game: ScanGame,
    pickSource: String?,
    bindSource: String?,
): Pair<String?, String?> {
    val validPick = pickSource?.takeIf { boundIdForSource(game, it) != null }
    val validBind = bindSource?.takeIf { boundIdForSource(game, it) == null }
    return validPick to validBind
}

/**
 * 抽屉副文本缓存：按「游戏 + 绑定 + 逐源授权门 + locale」键控，TTL 5 分钟——避免每次打开
 * 抽屉都发起网络回读。授权状态变化（如登出）即换键重读，不会命中陈旧变体；缓存值为本地化
 * 文案，locale 入键（BK-41）：语言切换后按新键重读一次（与授权态换键同机制），TTL 内不再
 * 命中旧语言变体，旧键随 TTL 自然过期。
 */
internal object PlayStatusSummaryCache {
    private const val TTL_MS = 5 * 60_000L

    /** 容量上限：缓存只省一次回读，超限逐出无正确性影响。 */
    private const val MAX_ENTRIES = 32

    internal data class CacheKey(
        val uri: String,
        val bangumiId: String?,
        val vndbId: String?,
        val hikarinagiId: String?,
        val bangumiReady: Boolean,
        val vndbReady: Boolean,
        val hikarinagiReady: Boolean,
        val localeTag: String,
        val bangumiAuthEpoch: Long = 0L,
        val vndbAuthEpoch: Long = 0L,
        val hikarinagiAuthEpoch: Long = 0L,
        val nextmoeId: String? = null,
        val nextmoeReady: Boolean = false,
        val nextmoeAuthEpoch: Long = 0L,
    )

    private data class Entry(val line: String, val fetchedAt: Long)
    private val entries = mutableMapOf<CacheKey, Entry>()
    private val invalidationGenerations = mutableMapOf<String, Long>()

    fun key(
        uri: String,
        bangumiId: String?,
        vndbId: String?,
        hikarinagiId: String?,
        bangumiReady: Boolean,
        vndbReady: Boolean,
        hikarinagiReady: Boolean,
        localeTag: String,
        bangumiAuthEpoch: Long = 0L,
        vndbAuthEpoch: Long = 0L,
        hikarinagiAuthEpoch: Long = 0L,
        nextmoeId: String? = null,
        nextmoeReady: Boolean = false,
        nextmoeAuthEpoch: Long = 0L,
    ): CacheKey = CacheKey(
        uri = uri,
        bangumiId = bangumiId,
        vndbId = vndbId,
        hikarinagiId = hikarinagiId,
        bangumiReady = bangumiReady,
        vndbReady = vndbReady,
        hikarinagiReady = hikarinagiReady,
        localeTag = localeTag,
        bangumiAuthEpoch = bangumiAuthEpoch,
        vndbAuthEpoch = vndbAuthEpoch,
        hikarinagiAuthEpoch = hikarinagiAuthEpoch,
        nextmoeId = nextmoeId,
        nextmoeReady = nextmoeReady,
        nextmoeAuthEpoch = nextmoeAuthEpoch,
    )

    fun generation(uri: String): Long = synchronized(entries) { invalidationGenerations[uri] ?: 0L }

    fun get(key: CacheKey): String? = synchronized(entries) {
        val entry = entries[key] ?: return null
        if (System.currentTimeMillis() - entry.fetchedAt > TTL_MS) {
            entries.remove(key)
            return null
        }
        entry.line
    }

    fun put(key: CacheKey, line: String, fetchedAtMillis: Long = System.currentTimeMillis()) = synchronized(entries) {
        putLocked(key, line, fetchedAtMillis)
    }

    private fun putLocked(key: CacheKey, line: String, fetchedAtMillis: Long) {
        if (entries.size >= MAX_ENTRIES && key !in entries) {
            evictForCapacity(System.currentTimeMillis())
        }
        entries[key] = Entry(line, fetchedAtMillis)
    }

    /**
     * 仅当 [summary] 全部来源回读成功时写入缓存；失败文案即时展示、不入缓存
     * （网络恢复后下次打开抽屉立即重读）。若传入 [expectedGeneration]，写前确认
     * 期间未发生 [invalidate]，避免在途旧回读覆盖写/解绑后的失效标记。
     */
    fun putIfCacheable(
        key: CacheKey,
        summary: PlayStatusDrawerSummary,
        expectedGeneration: Long? = null,
    ) {
        if (!summary.cacheable) return
        val line = summary.line ?: return
        synchronized(entries) {
            if (expectedGeneration != null && (invalidationGenerations[key.uri] ?: 0L) != expectedGeneration) {
                return
            }
            putLocked(key, line, System.currentTimeMillis())
        }
    }

    /** 使某游戏的全部缓存变体失效（写操作改变远端状态后调用）。 */
    fun invalidate(uri: String) = synchronized(entries) {
        invalidationGenerations[uri] = (invalidationGenerations[uri] ?: 0L) + 1L
        entries.keys.removeAll { key -> key.uri == uri }
    }

    /** 容量逐出：先清过期变体，仍超限再按最旧逐出。 */
    private fun evictForCapacity(now: Long) {
        entries.keys.removeAll { key -> now - entries.getValue(key).fetchedAt > TTL_MS }
        while (entries.size >= MAX_ENTRIES) {
            val oldest = entries.entries.minByOrNull { it.value.fetchedAt } ?: return
            entries.remove(oldest.key)
        }
    }

    /**
     * JVM 测试隔离缝隙（与 SecureAuthStore.testCipherDelegate 同款 @VisibleForTesting 模式，
     * 生产路径零调用）：清空全部缓存条目。object 级缓存在测试类内共享，容量逐出按 fetchedAt
     * 取全局最旧——不隔离时用例间的人工时间戳会跨用例干扰逐出顺序（谁先谁后取决于执行顺序，
     * 非生产行为）。生产代码不得调用。
     */
    @VisibleForTesting
    internal fun clearForTest() = synchronized(entries) {
        entries.clear()
        invalidationGenerations.clear()
    }
}

/** 阻塞状态请求统一包装：取消透传，类型化失败保留错误码。 */
private inline fun <T> statusResult(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: PlayStatusException) {
        Result.failure(e)
    } catch (t: Throwable) {
        Result.failure(t)
    }

private class PlayStatusSourceHandle<T>(
    private val resultState: MutableState<Result<T>?>,
    private val lastKnownValueState: MutableState<T?>,
    private val opEpochState: MutableIntState,
    private val refreshNonceState: MutableIntState,
    private val pendingConfirmRereadState: MutableState<Boolean>,
    private val awaitingPlaytimeConfirmState: MutableState<Boolean>,
    private val readingState: MutableState<Boolean>,
) {
    var result: Result<T>?
        get() = resultState.value
        set(value) {
            resultState.value = value
            value?.getOrNull()?.let { lastKnownValueState.value = it }
        }
    val lastKnownValue: T?
        get() = lastKnownValueState.value
    var opEpoch: Int
        get() = opEpochState.intValue
        set(value) { opEpochState.intValue = value }
    var refreshNonce: Int
        get() = refreshNonceState.intValue
        set(value) { refreshNonceState.intValue = value }
    /** 存在在途或待收敛的确认回读：后续写入递增 opEpoch 作废旧回读时须承接补发 refreshNonce。 */
    var pendingConfirmReread: Boolean
        get() = pendingConfirmRereadState.value
        set(value) { pendingConfirmRereadState.value = value }
    /** 清除或局部回写后的时长确认回读在途：期间二级弹窗时长行显示加载态并暂禁重开，防节流窗内见到旧值。 */
    var awaitingPlaytimeConfirm: Boolean
        get() = awaitingPlaytimeConfirmState.value
        set(value) { awaitingPlaytimeConfirmState.value = value }
    /** 回读请求在途：保留已有成功结果（不闪烁且不阻断五态操作），同时驱动时长行加载态与重试防重入。 */
    var reading: Boolean
        get() = readingState.value
        set(value) { readingState.value = value }

    fun scheduleConfirmReread(blockPlaytimeUntilConfirmed: Boolean = false) {
        pendingConfirmReread = true
        if (blockPlaytimeUntilConfirmed) {
            awaitingPlaytimeConfirm = true
        }
        refreshNonce++
    }

    fun requestRetry() {
        if (reading) return
        reading = true
        refreshNonce++
    }
}

/**
 * 游玩状态单源回读与状态容器：按登录会话代次分键（同账号后台刷新令牌时不清除已读状态），
 * 仅在绑定条目、会话代次或刷新序号变更时执行 IO 回读，并在读失败时立即失效抽屉摘要缓存。
 */
@Composable
private fun <T> rememberPlayStatusSourceRead(
    context: Context,
    gameUri: String,
    boundId: String?,
    sessionEpoch: Long,
    isPlaytimeConfirmed: (T) -> Boolean = { true },
    mergeReadResult: (previous: T?, loaded: T) -> T = { _, loaded -> loaded },
    readStatus: (String) -> T,
): PlayStatusSourceHandle<T> {
    val resultState = remember(gameUri, boundId, sessionEpoch) { mutableStateOf<Result<T>?>(null) }
    val lastKnownValueState = remember(gameUri, boundId, sessionEpoch) { mutableStateOf<T?>(null) }
    val opEpochState = remember(gameUri) { mutableIntStateOf(0) }
    val refreshNonceState = remember(gameUri) { mutableIntStateOf(0) }
    val pendingConfirmRereadState = remember(gameUri, boundId, sessionEpoch) { mutableStateOf(false) }
    val awaitingPlaytimeConfirmState = remember(gameUri, boundId, sessionEpoch) { mutableStateOf(false) }
    val readingState = remember(gameUri, boundId, sessionEpoch) { mutableStateOf(false) }
    val readTokenState = remember(gameUri, boundId, sessionEpoch) { mutableIntStateOf(0) }
    val handle = remember(
        resultState,
        lastKnownValueState,
        opEpochState,
        refreshNonceState,
        pendingConfirmRereadState,
        awaitingPlaytimeConfirmState,
        readingState,
    ) {
        PlayStatusSourceHandle(
            resultState = resultState,
            lastKnownValueState = lastKnownValueState,
            opEpochState = opEpochState,
            refreshNonceState = refreshNonceState,
            pendingConfirmRereadState = pendingConfirmRereadState,
            awaitingPlaytimeConfirmState = awaitingPlaytimeConfirmState,
            readingState = readingState,
        )
    }
    LaunchedEffect(gameUri, boundId, sessionEpoch, handle.refreshNonce) {
        val readToken = ++readTokenState.intValue
        val opEpoch = ++handle.opEpoch
        val id = boundId?.takeIf { it.isNotBlank() } ?: run {
            handle.reading = false
            handle.pendingConfirmReread = false
            handle.awaitingPlaytimeConfirm = false
            return@LaunchedEffect
        }
        handle.reading = true
        try {
            // 仅初次加载或从失败态恢复时清为加载中；写后确认回读保留当前状态防闪烁
            if (handle.result == null || handle.result?.isFailure == true) {
                handle.result = null
            }
            val loaded = withContext(Dispatchers.IO) {
                statusResult { readStatus(id) }.also { result ->
                    if (result.isFailure) PlayStatusSummaryCache.invalidate(gameUri)
                }
            }
            if (handle.opEpoch == opEpoch) {
                val merged = if (loaded.isSuccess) {
                    Result.success(
                        mergeReadResult(
                            handle.result?.getOrNull() ?: handle.lastKnownValue,
                            loaded.getOrThrow(),
                        ),
                    )
                } else {
                    loaded
                }
                handle.result = merged
                if (merged.isSuccess) {
                    handle.pendingConfirmReread = false
                    // 仅当回读返回有效可确认的时长证据时才解除确认门控，避免畸形字段误解锁
                    if (isPlaytimeConfirmed(merged.getOrThrow())) {
                        handle.awaitingPlaytimeConfirm = false
                    }
                }
            }
        } finally {
            if (readTokenState.intValue == readToken) {
                handle.reading = false
            }
        }
    }
    return handle
}

/**
 * 游玩状态与游玩时长同步弹窗（游戏操作抽屉「游玩状态」条目）：Bangumi 收藏、VNDB ulist、
 * Hikarinagi 评分/通关耗时与未萌 NextMoe 作品记录/游玩时长四区，各自独立绑定/回读/写入；
 * 所有写入均为用户显式操作，且会出现在站点公开主页。
 *
 * 域归位注记（BK-64）：游玩状态域的文件分居 ui/game（本弹窗、`PlaytimeSyncDialog` 与
 * [PlayStatusSummaryCache]）与 ui/cover（`PlayStatusMessages.kt` 错误文案映射）两包为既有归位——
 * 文案映射最早随封面刮削域落地、与 `CoverErrorMessages` 同域同构，弹窗属游戏抽屉域；本文件跨包引用
 * 与同包 `CoverScraperSettingsActivity` 共用 `playStatusErrorMessage` 为既有约定。若按规范迁
 * `ui/common`（有 LaunchErrorMessages 先例），需连带两处 import 与 core/status/PlayStatusErrors.kt
 * 的 KDoc 指引同步改写，触碰时评估。
 */
@Composable
internal fun PlayStatusDialog(
    game: ScanGame,
    onDismiss: () -> Unit,
    onBindingUpdated: (String, ScanGame) -> Unit,
) {
    val context = LocalContext.current
    val latestGame by rememberUpdatedState(game)
    val hasPlaytimeCapableBinding = !game.hikarinagiId.isNullOrBlank() || !game.nextmoeId.isNullOrBlank()
    if (hasPlaytimeCapableBinding) {
        RefreshRuntimeModulePlaytime(game)
    }
    val localPlaytimeStats = if (hasPlaytimeCapableBinding) observeGamePlaytime(game) else null
    val localPlaytimeMinutes = localPlaytimeMillisToMinutes(localPlaytimeStats?.totalMillis ?: 0L)
    val bangumiSessionEpoch by BangumiAuthStore.sessionEpoch.collectAsStateWithLifecycle()
    val vndbSessionEpoch by VndbAuthStore.sessionEpoch.collectAsStateWithLifecycle()
    val hikarinagiSessionEpoch by HikarinagiAuthStore.sessionEpoch.collectAsStateWithLifecycle()
    val nextmoeSessionEpoch by NextMoeAuthStore.sessionEpoch.collectAsStateWithLifecycle()
    // null = 加载中；Result.failure = 回读失败（展示错误文案）
    // Bangumi 读回（GET /v0/users/{username}/collections/{id}）与三源共用同一回读容器：
    // 弹窗打开/重开、绑定或换号时自动回读远端状态，写成功仍乐观更新（写后确认回读见
    // triggerBangumiReread）
    val bangumiState = rememberPlayStatusSourceRead(context, game.uri, game.bangumiId, bangumiSessionEpoch) { id ->
        PlayStatusService.readBangumiStatus(context, id)
    }
    val vndbState = rememberPlayStatusSourceRead(context, game.uri, game.vndbId, vndbSessionEpoch) { id ->
        PlayStatusService.readVndbStatus(context, id)
    }
    val hikarinagiState = rememberPlayStatusSourceRead(
        context,
        game.uri,
        game.hikarinagiId,
        hikarinagiSessionEpoch,
        isPlaytimeConfirmed = { it.timeToFinishConfirmed },
        mergeReadResult = ::mergeHikarinagiStatusRead,
    ) { id ->
        PlayStatusService.readHikarinagiStatus(context, id)
    }
    val nextmoeState = rememberPlayStatusSourceRead(
        context,
        game.uri,
        game.nextmoeId,
        nextmoeSessionEpoch,
        isPlaytimeConfirmed = { it.playtimeConfirmed },
    ) { id ->
        PlayStatusService.readNextMoeStatus(context, id)
    }
    var pickSource by rememberSaveable(game.uri) { mutableStateOf<String?>(null) }
    var bindSource by rememberSaveable(game.uri) { mutableStateOf<String?>(null) }
    var playtimeSource by rememberSaveable(game.uri) { mutableStateOf<String?>(null) }
    var playtimeAnchorBoundId by rememberSaveable(game.uri) { mutableStateOf<String?>(null) }
    var playtimeAnchorSessionEpoch by rememberSaveable(game.uri) { mutableStateOf<Long?>(null) }

    fun sessionEpochForSource(source: String): Long = when (source) {
        AppSettingsStore.COVER_SOURCE_BANGUMI -> bangumiSessionEpoch
        AppSettingsStore.COVER_SOURCE_VNDB -> vndbSessionEpoch
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiSessionEpoch
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeSessionEpoch
        else -> 0L
    }

    fun credentialEpochForSource(source: String): Long = when (source) {
        AppSettingsStore.COVER_SOURCE_BANGUMI -> BangumiAuthStore.credentialEpoch.value
        AppSettingsStore.COVER_SOURCE_VNDB -> VndbAuthStore.credentialEpoch.value
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> HikarinagiAuthStore.credentialEpoch.value
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> NextMoeAuthStore.credentialEpoch.value
        else -> 0L
    }

    val (activePickSource, activeBindSource) = reconcilePlayStatusSubDialogSources(game, pickSource, bindSource)
    val candidatePlaytimeSource = reconcilePlayStatusPlaytimeSource(game, activePickSource, playtimeSource)
    val activePlaytimeSource = candidatePlaytimeSource?.takeIf { source ->
        val currentId = boundIdForSource(game, source)
        val currentEpoch = sessionEpochForSource(source)
        (playtimeAnchorBoundId == null || playtimeAnchorBoundId == currentId) &&
            (playtimeAnchorSessionEpoch == null || playtimeAnchorSessionEpoch == currentEpoch)
    }
    LaunchedEffect(
        game,
        pickSource,
        bindSource,
        playtimeSource,
        activePlaytimeSource,
        hikarinagiSessionEpoch,
        nextmoeSessionEpoch,
    ) {
        if (pickSource != activePickSource) pickSource = activePickSource
        if (bindSource != activeBindSource) bindSource = activeBindSource
        if (playtimeSource != activePlaytimeSource) {
            playtimeSource = activePlaytimeSource
            if (activePlaytimeSource == null) {
                playtimeAnchorBoundId = null
                playtimeAnchorSessionEpoch = null
            }
        }
    }
    // writingSource 有意不用 rememberSaveable（BK-35）：Activity 重建时写协程随 scope 取消中断，
    // 远端写为幂等操作（PUT / 不存在则创建的 POST / 显式 set+unset 的 PATCH），重建后上方
    // 回读 LaunchedEffect 重读收敛；若存留 writingSource，scope 已死、写入态永不回落，
    // 反而呈现假「写入中」
    var writingSource by remember(game.uri) { mutableStateOf<String?>(null) }
    val canDismissAny = { writingSource == null }
    val scope = rememberCoroutineScope()

    fun closePlaytimeDialog() {
        playtimeSource = null
        playtimeAnchorBoundId = null
        playtimeAnchorSessionEpoch = null
    }

    fun showWriteMismatchNotice(source: String, targetUri: String, boundId: String) {
        val stillBoundSameId = latestGame.uri == targetUri &&
            boundIdForSource(latestGame, source) == boundId
        val noticeRes = if (stillBoundSameId) {
            R.string.game_play_status_write_session_changed
        } else {
            R.string.game_play_status_write_binding_changed
        }
        AppNotice.makeText(
            context,
            AppLocaleController.wrap(context).getString(noticeRes),
            Toast.LENGTH_SHORT,
            AppNotice.Kind.Info,
        ).show()
    }

    /** 共用远端写编排：互斥锁 + 最新绑定核对 + 会话代次捕获 + IO 写与缓存失效 + 写后决策分派。 */
    fun <R> launchSourceMutation(
        source: String,
        onMissingBinding: () -> Unit,
        performIo: (boundId: String, sessionEpoch: Long) -> R,
        onApplied: (decision: PlayStatusWriteDecision, result: R) -> Unit,
        onSuperseded: () -> Unit,
        invalidateCacheOnAmbiguousFailure: Boolean = false,
        onFailure: (decision: PlayStatusWriteDecision, error: PlayStatusError) -> Unit = { _, _ -> },
    ) {
        if (writingSource != null) return
        val currentGame = latestGame
        val boundId = boundIdForSource(currentGame, source)
        if (boundId.isNullOrBlank()) {
            AppNotice.makeText(
                context,
                AppLocaleController.wrap(context).getString(R.string.game_play_status_unbound),
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Limit,
            ).show()
            onMissingBinding()
            return
        }
        val targetUri = currentGame.uri
        val sourceSessionEpoch = sessionEpochForSource(source)
        val sourceCredentialEpoch = credentialEpochForSource(source)
        writingSource = source
        scope.launch {
            val outcome: Result<R> = try {
                withContext(Dispatchers.IO) {
                    try {
                        val value = performIo(boundId, sourceSessionEpoch)
                        // 远端写成功后立即在 IO 段使抽屉摘要缓存失效，即使用户随后旋转屏幕取消 UI 协程也能保证下次刷新
                        PlayStatusSummaryCache.invalidate(targetUri)
                        Result.success(value)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        val error = t.playStatusError()
                        // 时长写/删若在响应畸形或网络超时处失败，远端可能已提交：立即失效抽屉摘要缓存防残留旧值
                        if (invalidateCacheOnAmbiguousFailure && isAmbiguousPlaytimeMutationError(error)) {
                            PlayStatusSummaryCache.invalidate(targetUri)
                        }
                        Result.failure(PlayStatusException(error))
                    }
                }
            } finally {
                writingSource = null
            }
            if (outcome.isSuccess) {
                val decision = evaluatePlayStatusWriteDecision(
                    source = source,
                    targetUri = targetUri,
                    boundId = boundId,
                    sourceSessionEpoch = sourceSessionEpoch,
                    sourceCredentialEpoch = sourceCredentialEpoch,
                    latestGame = latestGame,
                )
                if (decision.applyOptimisticResult) {
                    onApplied(decision, outcome.getOrThrow())
                } else {
                    onSuperseded()
                    showWriteMismatchNotice(source, targetUri, boundId)
                }
            } else {
                val error = (outcome.exceptionOrNull() as? PlayStatusException)?.error ?: PlayStatusError.UNKNOWN
                val decision = evaluatePlayStatusWriteDecision(
                    source = source,
                    targetUri = targetUri,
                    boundId = boundId,
                    sourceSessionEpoch = sourceSessionEpoch,
                    sourceCredentialEpoch = sourceCredentialEpoch,
                    latestGame = latestGame,
                )
                onFailure(decision, error)
                val toastDuration = when (error) {
                    PlayStatusError.HIKARINAGI_RATE_LIMITED,
                    PlayStatusError.HIKARINAGI_VALIDATION_FAILED,
                    PlayStatusError.HIKARINAGI_TOKEN_PERMISSION,
                    PlayStatusError.NEXTMOE_RATE_LIMITED,
                    PlayStatusError.NEXTMOE_VALIDATION_FAILED,
                    PlayStatusError.NEXTMOE_TOKEN_PERMISSION,
                    -> Toast.LENGTH_LONG
                    else -> Toast.LENGTH_SHORT
                }
                AppNotice.makeText(
                    context,
                    error.playStatusErrorMessage(context),
                    toastDuration,
                    AppNotice.Kind.Failure,
                ).show()
            }
        }
    }

    fun writeStatus(source: String, code: String) {
        if (writingSource != null) return
        // 防御性纵深守卫（与 UI 层 optionsEnabled = !nextmoeUnavailable 协同）：
        // 初始回读未完成或失败前禁止写 NextMoe，避免 PUT 不带已有 completion 清掉网页端完成度。
        if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE && nextmoeState.result?.isSuccess != true) {
            AppNotice.makeText(
                context,
                AppLocaleController.wrap(context).getString(R.string.game_play_status_nextmoe_read_pending),
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Limit,
            ).show()
            pickSource = null
            return
        }
        val preservedNextMoeCompletion = if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE) {
            nextmoeState.result?.getOrNull()?.completion
        } else {
            null
        }
        val preservedNextMoeMinutes = if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE) {
            nextmoeState.result?.getOrNull()?.playtimeMinutes
        } else {
            null
        }
        val preservedHikarinagiMinutes = if (source == AppSettingsStore.COVER_SOURCE_HIKARINAGI) {
            hikarinagiState.result?.getOrNull()?.timeToFinishMinutes
        } else {
            null
        }
        launchSourceMutation<PlayStatusService.HikarinagiStatus?>(
            source = source,
            onMissingBinding = { pickSource = null },
            performIo = { boundId, sessionEpoch ->
                when (source) {
                    AppSettingsStore.COVER_SOURCE_BANGUMI -> {
                        PlayStatusService.writeBangumiStatus(context, boundId, code.toInt(), sessionEpoch)
                        null
                    }
                    AppSettingsStore.COVER_SOURCE_VNDB -> {
                        PlayStatusService.writeVndbStatus(context, boundId, code.toInt(), sessionEpoch)
                        null
                    }
                    AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
                        PlayStatusService.writeHikarinagiStatus(context, boundId, code, sessionEpoch)
                    AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                        PlayStatusService.writeNextMoeStatus(
                            context,
                            boundId,
                            code,
                            preservedCompletion = preservedNextMoeCompletion,
                            expectedSessionEpoch = sessionEpoch,
                        )
                        null
                    }
                    else -> null
                }
            },
            onApplied = { decision, hikarinagiWritten ->
                when (source) {
                    AppSettingsStore.COVER_SOURCE_BANGUMI -> {
                        val carryReread = bangumiState.pendingConfirmReread || decision.triggerBangumiReread
                        ++bangumiState.opEpoch
                        bangumiState.result =
                            Result.success(PlayStatusService.BangumiStatus(exists = true, type = code.toInt()))
                        if (carryReread) {
                            bangumiState.scheduleConfirmReread()
                        }
                    }
                    AppSettingsStore.COVER_SOURCE_VNDB -> {
                        val vndbCode = code.toInt()
                        val previous = vndbState.result?.getOrNull()?.labelIds.orEmpty()
                        ++vndbState.opEpoch
                        vndbState.result = Result.success(
                            PlayStatusService.VndbStatus(
                                previous.filterNot { it in vndbLabelsToUnset(vndbCode) }.toSet() + vndbCode,
                            ),
                        )
                    }
                    AppSettingsStore.COVER_SOURCE_HIKARINAGI -> {
                        val livePrevious = hikarinagiState.result?.getOrNull()
                        val fallback = resolveHikarinagiStatusWriteFallback(
                            livePrevious = livePrevious,
                            preservedMinutes = preservedHikarinagiMinutes,
                        )
                        val carryReread = hikarinagiState.pendingConfirmReread
                        val carryBlockPlaytime = hikarinagiState.awaitingPlaytimeConfirm
                        ++hikarinagiState.opEpoch
                        if (hikarinagiWritten != null) {
                            hikarinagiState.result = Result.success(
                                PlayStatusService.HikarinagiStatus(
                                    exists = true,
                                    status = hikarinagiWritten.status ?: code,
                                    timeToFinishMinutes = hikarinagiWritten.timeToFinishMinutes,
                                    timeToFinishConfirmed = hikarinagiWritten.timeToFinishConfirmed,
                                ),
                            )
                            if (decision.triggerHikarinagiReread) {
                                hikarinagiState.scheduleConfirmReread()
                            } else if (hikarinagiWritten.timeToFinishConfirmed) {
                                hikarinagiState.pendingConfirmReread = false
                                hikarinagiState.awaitingPlaytimeConfirm = false
                            } else {
                                hikarinagiState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = true)
                            }
                        } else {
                            hikarinagiState.result = Result.success(
                                PlayStatusService.HikarinagiStatus(
                                    exists = true,
                                    status = code,
                                    timeToFinishMinutes = fallback.timeToFinishMinutes,
                                    timeToFinishConfirmed = fallback.timeToFinishConfirmed,
                                ),
                            )
                            if (livePrevious == null || !fallback.timeToFinishConfirmed || carryReread || decision.triggerHikarinagiReread) {
                                // 初始读回未完成/失败、既有耗时未确认、在途确认回读被本写入作废或发生令牌轮换：
                                // 补发确认回读，且在未获时长证据前锁住时长入口，不把未知时长当作已确认空值
                                hikarinagiState.scheduleConfirmReread(
                                    blockPlaytimeUntilConfirmed = carryBlockPlaytime || !fallback.timeToFinishConfirmed,
                                )
                            }
                        }
                    }
                    AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                        val livePrevious = nextmoeState.result?.getOrNull()
                        val minutesToKeep = if (nextmoeState.result?.isSuccess == true) {
                            livePrevious?.playtimeMinutes
                        } else {
                            preservedNextMoeMinutes
                        }
                        val carryReread = nextmoeState.pendingConfirmReread || decision.triggerNextMoeReread
                        val carryBlockPlaytime = nextmoeState.awaitingPlaytimeConfirm
                        val nextPlaytimeMalformed = if (nextmoeState.result?.isSuccess == true) {
                            livePrevious?.playtimeMalformed == true
                        } else {
                            false
                        }
                        val nextPlaytimeConfirmed = if (nextmoeState.result?.isSuccess == true) {
                            livePrevious?.playtimeConfirmed == true
                        } else {
                            false
                        }
                        ++nextmoeState.opEpoch
                        val nextCompletion = if (code == NextMoeWorkStates.WISH) null else preservedNextMoeCompletion
                        nextmoeState.result = Result.success(
                            PlayStatusService.NextMoeStatus(
                                exists = true,
                                state = code,
                                completion = nextCompletion,
                                playtimeMinutes = minutesToKeep,
                                playtimeMalformed = nextPlaytimeMalformed,
                                playtimeConfirmed = nextPlaytimeConfirmed,
                            ),
                        )
                        if (carryReread) {
                            nextmoeState.scheduleConfirmReread(
                                blockPlaytimeUntilConfirmed = carryBlockPlaytime || !nextPlaytimeConfirmed,
                            )
                        }
                    }
                }
                pickSource = null
            },
            onSuperseded = { pickSource = null },
        )
    }

    /** 纵深上传就绪守卫：远端未就绪、确认回读在途或时长畸形未确认时禁止上传覆盖，防旧值或畸形聚合覆写。 */
    fun ensurePlaytimeReadReady(source: String): Boolean {
        val ready = when (source) {
            AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
                hikarinagiState.result?.isSuccess == true &&
                    !hikarinagiState.awaitingPlaytimeConfirm &&
                    hikarinagiState.result?.getOrNull()?.timeToFinishConfirmed == true
            AppSettingsStore.COVER_SOURCE_NEXTMOE ->
                nextmoeState.result?.isSuccess == true &&
                    !nextmoeState.awaitingPlaytimeConfirm &&
                    nextmoeState.result?.getOrNull()?.playtimeConfirmed == true
            else -> false
        }
        if (!ready) {
            AppNotice.makeText(
                context,
                AppLocaleController.wrap(context).getString(R.string.game_playtime_read_pending),
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Limit,
            ).show()
        }
        return ready
    }

    /** 未萌本应用清除守卫：与跨应用聚合上传门禁分离，聚合子块畸形但记录可读且无在途回读时仍允许清除本应用上报。 */
    fun ensureNextMoeClearReady(): Boolean {
        val loaded = nextmoeState.result?.getOrNull()
        val ready = nextmoeState.result?.isSuccess == true &&
            !nextmoeState.pendingConfirmReread &&
            !nextmoeState.reading &&
            (!nextmoeState.awaitingPlaytimeConfirm || loaded?.playtimeMalformed == true)
        if (!ready) {
            AppNotice.makeText(
                context,
                AppLocaleController.wrap(context).getString(R.string.game_playtime_read_pending),
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Limit,
            ).show()
        }
        return ready
    }

    fun writePlaytime(source: String, minutes: Int) {
        if (writingSource != null || !supportsPlaytimeSync(source)) return
        if (!ensurePlaytimeReadReady(source)) return
        val initialHikarinagiPrevious = if (source == AppSettingsStore.COVER_SOURCE_HIKARINAGI) {
            hikarinagiState.result?.getOrNull()
        } else {
            null
        }
        val initialNextMoePrevious = if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE) {
            nextmoeState.result?.getOrNull()
        } else {
            null
        }
        launchSourceMutation<Pair<PlayStatusService.HikarinagiStatus?, Int?>>(
            source = source,
            onMissingBinding = { closePlaytimeDialog() },
            performIo = { boundId, sessionEpoch ->
                when (source) {
                    AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
                        PlayStatusService.writeHikarinagiPlaytime(
                            context,
                            boundId,
                            minutes,
                            expectedSessionEpoch = sessionEpoch,
                        ) to null
                    AppSettingsStore.COVER_SOURCE_NEXTMOE ->
                        null to PlayStatusService.writeNextMoePlaytime(
                            context,
                            boundId,
                            minutes,
                            expectedSessionEpoch = sessionEpoch,
                        )
                    else -> null to null
                }
            },
            onApplied = { decision, (hikarinagiWritten, nextmoeWrittenMinutes) ->
                when (source) {
                    AppSettingsStore.COVER_SOURCE_HIKARINAGI -> {
                        val previous = hikarinagiState.result?.getOrNull() ?: initialHikarinagiPrevious
                        val serverMinutes = hikarinagiWritten?.timeToFinishMinutes
                        val confirmed = hikarinagiWritten?.timeToFinishConfirmed == true
                        val missingField = !confirmed || (minutes > 0 && serverMinutes == null)
                        val effectiveMinutes = if (missingField) previous?.timeToFinishMinutes else serverMinutes
                        val needsReread = decision.triggerHikarinagiReread ||
                            hikarinagiWritten?.status == null ||
                            missingField
                        val blockPlaytime = missingField || (minutes == 0 && hikarinagiWritten?.status == null)
                        ++hikarinagiState.opEpoch
                        hikarinagiState.result = Result.success(
                            PlayStatusService.HikarinagiStatus(
                                exists = true,
                                status = hikarinagiWritten?.status ?: previous?.status,
                                timeToFinishMinutes = effectiveMinutes,
                                timeToFinishConfirmed = !missingField,
                            ),
                        )
                        if (needsReread) {
                            hikarinagiState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = blockPlaytime)
                        } else {
                            hikarinagiState.pendingConfirmReread = false
                            hikarinagiState.awaitingPlaytimeConfirm = false
                        }
                    }
                    AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                        val liveResult = nextmoeState.result
                        val liveReadFailed = liveResult?.isFailure == true
                        val previous = liveResult?.getOrNull() ?: initialNextMoePrevious
                        val writtenMinutes = nextmoeWrittenMinutes ?: minutes
                        val carryBlockPlaytime = nextmoeState.awaitingPlaytimeConfirm
                        ++nextmoeState.opEpoch
                        val optimistic = previous?.let {
                            applyNextMoeOptimisticPlaytime(
                                previous = it,
                                writtenMinutes = writtenMinutes,
                                liveReadFailed = liveReadFailed,
                            )
                        }
                        if (optimistic != null) {
                            nextmoeState.result = Result.success(optimistic)
                        } else {
                            // 保留加载态，等待真实回读补齐 work_state/completion，绝不伪造 completion = null
                            nextmoeState.result = null
                        }
                        // 未萌聚合值为各应用上报的最大值：写后触发一次确认回读对齐最终展示；
                        // 若写入前已降级/未确认或并发回读失败，则锁住门控直至新确认回读返回
                        nextmoeState.scheduleConfirmReread(
                            blockPlaytimeUntilConfirmed = carryBlockPlaytime ||
                                liveReadFailed ||
                                optimistic?.playtimeConfirmed == false,
                        )
                    }
                }
                closePlaytimeDialog()
                val hikarinagiConfirmed = hikarinagiWritten?.timeToFinishConfirmed == true
                val hikarinagiMissingField = source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
                    (!hikarinagiConfirmed || (minutes > 0 && hikarinagiWritten?.timeToFinishMinutes == null))
                val (doneRes, noticeKind) = when {
                    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
                        minutes == 0 && !hikarinagiConfirmed ->
                        R.string.game_playtime_hikarinagi_clear_pending to AppNotice.Kind.Info
                    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
                        minutes == 0 && hikarinagiConfirmed && hikarinagiWritten?.timeToFinishMinutes == null ->
                        R.string.game_playtime_hikarinagi_cleared to AppNotice.Kind.Success
                    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
                        minutes == 0 && hikarinagiWritten?.timeToFinishMinutes != null ->
                        R.string.game_playtime_hikarinagi_clear_unchanged to AppNotice.Kind.Info
                    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
                        minutes > 0 && hikarinagiMissingField ->
                        R.string.game_playtime_hikarinagi_sync_pending to AppNotice.Kind.Info
                    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
                        R.string.game_playtime_hikarinagi_sync_done to AppNotice.Kind.Success
                    else -> R.string.game_playtime_sync_done to AppNotice.Kind.Success
                }
                AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(doneRes),
                    Toast.LENGTH_SHORT,
                    noticeKind,
                ).show()
            },
            onSuperseded = { closePlaytimeDialog() },
            invalidateCacheOnAmbiguousFailure = true,
            onFailure = { decision, error ->
                if (decision.applyOptimisticResult && isAmbiguousPlaytimeMutationError(error)) {
                    when (source) {
                        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> {
                            ++hikarinagiState.opEpoch
                            hikarinagiState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = true)
                        }
                        AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                            ++nextmoeState.opEpoch
                            nextmoeState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = true)
                        }
                    }
                }
            },
        )
    }

    fun clearNextMoePlaytime() {
        val source = AppSettingsStore.COVER_SOURCE_NEXTMOE
        if (writingSource != null) return
        if (!ensureNextMoeClearReady()) return
        launchSourceMutation<Unit>(
            source = source,
            onMissingBinding = { closePlaytimeDialog() },
            performIo = { boundId, sessionEpoch ->
                PlayStatusService.deleteNextMoePlaytime(
                    context,
                    boundId,
                    expectedSessionEpoch = sessionEpoch,
                )
            },
            onApplied = { _, _ ->
                // 仅删本应用行，其他应用可能仍有记录：不盲目乐观清零跨应用聚合展示，
                // 标记确认回读在途（期间时长行显示加载态并暂禁重开，且后续写状态会承接补读）
                ++nextmoeState.opEpoch
                nextmoeState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = true)
                closePlaytimeDialog()
                AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(R.string.game_playtime_nextmoe_cleared),
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Success,
                ).show()
            },
            onSuperseded = { closePlaytimeDialog() },
            invalidateCacheOnAmbiguousFailure = true,
            onFailure = { decision, error ->
                if (decision.applyOptimisticResult && isAmbiguousPlaytimeMutationError(error)) {
                    ++nextmoeState.opEpoch
                    nextmoeState.scheduleConfirmReread(blockPlaytimeUntilConfirmed = true)
                }
            },
        )
    }

    fun unbindSource(source: String) {
        if (writingSource != null) return
        val targetGame = latestGame
        writingSource = source
        scope.launch {
            val updated = try {
                withContext(Dispatchers.IO) {
                    try {
                        PlayStatusService.unbindSubject(context, targetGame, source)
                            ?.also { PlayStatusSummaryCache.invalidate(targetGame.uri) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        // 解绑失败按既有语义静默吞掉（UI 已提示失败），但留日志便于排障
                        Log.w(PLAY_STATUS_LOG_TAG, "unbind subject failed", t)
                        null
                    }
                }
            } finally {
                writingSource = null
            }
            when (updated) {
                null -> AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(R.string.game_play_status_unbind_failed),
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Failure,
                ).show()
                else -> {
                    pickSource = null
                    closePlaytimeDialog()
                    onBindingUpdated(source, updated)
                    AppNotice.makeText(
                        context,
                        AppLocaleController.wrap(context).getString(R.string.game_play_status_unbound_done),
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Success,
                    ).show()
                }
            }
        }
    }

    /**
     * 绑定 VNDB 条目后检查 token 权限并中性提示（非错误）：只读 token 可预览游玩状态，
     * 仅在缺 listwrite 时说明写入不可用；权限齐全不打扰。未配置 token 或查询失败不弹提示。
     */
    fun checkVndbPermissionsAfterBind() {
        scope.launch {
            val permissions = withContext(Dispatchers.IO) {
                PlayStatusService.checkVndbPermissions(context)
            } ?: return@launch
            // 权限层级（均为中性提示，非错误）：未勾选 = 只读公开；仅 Access private items =
            // 可读（含私密）；勾选 Add/remove/edit items = 读写齐全。仅缺写时提示。
            when (evaluateVndbPermissionTier(permissions)) {
                VndbPermissionTier.WRITE -> return@launch
                VndbPermissionTier.READ_PUBLIC -> AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(R.string.game_vndb_bind_perm_none),
                    Toast.LENGTH_LONG,
                    AppNotice.Kind.Info,
                ).show()
                VndbPermissionTier.READ_PRIVATE -> AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(R.string.game_vndb_bind_perm_read),
                    Toast.LENGTH_LONG,
                    AppNotice.Kind.Info,
                ).show()
            }
        }
    }

    AppAlertDialog(
        onDismissRequest = onDismiss,
        onLockDismiss = onDismiss,
        dismissEnabled = writingSource == null,
        dismissEnabledNow = canDismissAny,
        textScrollEnabled = true,
        title = { Text(stringResource(R.string.game_play_status_title), style = MaterialTheme.typography.titleMedium) },
        text = {
            PlayStatusSourceList(
                context = context,
                game = game,
                bangumiResult = bangumiState.result,
                vndbResult = vndbState.result,
                hikarinagiResult = hikarinagiState.result,
                nextmoeResult = nextmoeState.result,
                busy = writingSource != null,
                onPickSource = { pickSource = it },
                onBindSource = { bindSource = it },
            )
        },
    )

    activePickSource?.let { source ->
        key(source) {
            PlayStatusPickHost(
                context = context,
                game = game,
                source = source,
                bangumiResult = bangumiState.result,
                vndbState = vndbState,
                hikarinagiState = hikarinagiState,
                nextmoeState = nextmoeState,
                localPlaytimeMinutes = localPlaytimeMinutes,
                writing = writingSource == source,
                canDismiss = canDismissAny,
                onDismiss = {
                    pickSource = null
                    closePlaytimeDialog()
                },
                onPick = { code -> writeStatus(source, code) },
                onOpenPlaytime = if (supportsPlaytimeSync(source)) {
                    {
                        playtimeSource = source
                        playtimeAnchorBoundId = boundIdForSource(latestGame, source)
                        playtimeAnchorSessionEpoch = sessionEpochForSource(source)
                    }
                } else {
                    null
                },
                onUnbind = { unbindSource(source) },
            )
        }
    }

    activePlaytimeSource?.let { source ->
        val boundId = boundIdForSource(game, source).orEmpty()
        val sessionEpoch = sessionEpochForSource(source)
        val readState: PlaytimeRemoteReadState = when (source) {
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> {
                val result = hikarinagiState.result
                when {
                    result == null -> PlaytimeRemoteReadState.Loading
                    result.isFailure -> PlaytimeRemoteReadState.Failed(hikarinagiStatusLine(context, game.hikarinagiId, result))
                    hikarinagiState.awaitingPlaytimeConfirm && hikarinagiState.pendingConfirmReread ->
                        PlaytimeRemoteReadState.Loading
                    hikarinagiState.awaitingPlaytimeConfirm || result.getOrNull()?.timeToFinishConfirmed != true ->
                        PlaytimeRemoteReadState.Failed(
                            AppLocaleController.wrap(context).getString(R.string.game_playtime_confirm_reread_failed),
                        )
                    else -> PlaytimeRemoteReadState.Ready(result.getOrNull()?.timeToFinishMinutes)
                }
            }
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                val result = nextmoeState.result
                val loaded = result?.getOrNull()
                when {
                    result == null -> PlaytimeRemoteReadState.Loading
                    result.isFailure -> PlaytimeRemoteReadState.Failed(nextmoeStatusLine(context, game.nextmoeId, result))
                    nextmoeState.awaitingPlaytimeConfirm && nextmoeState.pendingConfirmReread ->
                        PlaytimeRemoteReadState.Loading
                    loaded?.playtimeMalformed == true ->
                        // 畸形聚合不解除上传门禁（PlaytimeSyncDialog 禁用写入），仅保留清除本应用上报入口
                        PlaytimeRemoteReadState.Ready(null)
                    nextmoeState.awaitingPlaytimeConfirm || loaded?.playtimeConfirmed != true ->
                        PlaytimeRemoteReadState.Failed(
                            AppLocaleController.wrap(context).getString(R.string.game_playtime_confirm_reread_failed),
                        )
                    else -> PlaytimeRemoteReadState.Ready(loaded.playtimeMinutes)
                }
            }
            else -> PlaytimeRemoteReadState.Loading
        }
        key(source, boundId, sessionEpoch) {
            PlaytimeSyncDialog(
                game = game,
                source = source,
                boundId = boundId,
                sessionEpoch = sessionEpoch,
                readState = readState,
                localPlaytimeMinutes = localPlaytimeMinutes,
                writing = writingSource == source,
                canDismiss = canDismissAny,
                onDismiss = { closePlaytimeDialog() },
                onSubmit = { minutes -> writePlaytime(source, minutes) },
                onClearNextMoe = if (source == AppSettingsStore.COVER_SOURCE_NEXTMOE) ({ clearNextMoePlaytime() }) else null,
                remotePlaytimeMalformed = source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
                    nextmoeState.result?.getOrNull()?.playtimeMalformed == true,
                refreshRuntimePlaytime = false,
            )
        }
    }

    activeBindSource?.let { source ->
        key(source) {
            SubjectBindDialog(
                game = game,
                source = source,
                onDismiss = { bindSource = null },
                onBound = { updated ->
                    bindSource = null
                    onBindingUpdated(source, updated)
                    AppNotice.makeText(
                        context,
                        AppLocaleController.wrap(context).getString(R.string.game_bind_subject_bound),
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Success,
                    ).show()
                    if (source == AppSettingsStore.COVER_SOURCE_VNDB) {
                        // 首次绑定即检查 token 权限：只读 token 可预览，缺 listwrite 时中性提示（非错误）
                        checkVndbPermissionsAfterBind()
                    }
                },
            )
        }
    }
}

@Composable
private fun PlayStatusSourceList(
    context: Context,
    game: ScanGame,
    bangumiResult: Result<PlayStatusService.BangumiStatus>?,
    vndbResult: Result<PlayStatusService.VndbStatus>?,
    hikarinagiResult: Result<PlayStatusService.HikarinagiStatus>?,
    nextmoeResult: Result<PlayStatusService.NextMoeStatus>?,
    busy: Boolean,
    onPickSource: (String) -> Unit,
    onBindSource: (String) -> Unit,
) {
    val secondaryColor = appDialogSecondaryTextColor()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.game_play_status_public_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = secondaryColor,
        )
        val rows = listOf(
            Triple(AppSettingsStore.COVER_SOURCE_BANGUMI, game.bangumiId, bangumiStatusLine(context, game.bangumiId, bangumiResult)),
            Triple(AppSettingsStore.COVER_SOURCE_VNDB, game.vndbId, vndbStatusLine(context, game.vndbId, vndbResult)),
            Triple(AppSettingsStore.COVER_SOURCE_HIKARINAGI, game.hikarinagiId, hikarinagiStatusLine(context, game.hikarinagiId, hikarinagiResult)),
            Triple(AppSettingsStore.COVER_SOURCE_NEXTMOE, game.nextmoeId, nextmoeStatusLine(context, game.nextmoeId, nextmoeResult)),
        )
        rows.forEach { (source, boundId, statusLine) ->
            PlaySourceRow(
                sourceTitle = coverSourceTitle(source),
                boundId = boundId,
                statusLine = statusLine,
                // 跨源写互斥：任一来源写入期间四行整体置灰禁点，跨源点击不再静默 no-op
                busy = busy,
                onClick = if (boundId.isNullOrBlank()) {
                    { onBindSource(source) }
                } else {
                    { onPickSource(source) }
                },
            )
        }
    }
}

@Composable
private fun PlayStatusPickHost(
    context: Context,
    game: ScanGame,
    source: String,
    bangumiResult: Result<PlayStatusService.BangumiStatus>?,
    vndbState: PlayStatusSourceHandle<PlayStatusService.VndbStatus>,
    hikarinagiState: PlayStatusSourceHandle<PlayStatusService.HikarinagiStatus>,
    nextmoeState: PlayStatusSourceHandle<PlayStatusService.NextMoeStatus>,
    localPlaytimeMinutes: Int?,
    writing: Boolean,
    canDismiss: () -> Boolean,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onOpenPlaytime: (() -> Unit)?,
    onUnbind: () -> Unit,
) {
    val vndbResult = vndbState.result
    val hikarinagiResult = hikarinagiState.result
    val nextmoeResult = nextmoeState.result
    val nextmoeUnavailable = source == AppSettingsStore.COVER_SOURCE_NEXTMOE && nextmoeResult?.isSuccess != true
    val playtimeReadResult: Result<*>? = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiResult
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeResult
        else -> null
    }
    val playtimeAwaitingConfirm = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiState.awaitingPlaytimeConfirm
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeState.awaitingPlaytimeConfirm
        else -> false
    }
    val playtimePendingReread = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiState.pendingConfirmReread
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeState.pendingConfirmReread
        else -> false
    }
    val sourceReading = when (source) {
        AppSettingsStore.COVER_SOURCE_VNDB -> vndbState.reading
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiState.reading
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeState.reading
        else -> false
    }
    val playtimeReading = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiState.reading
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeState.reading
        else -> false
    }
    val hikarinagiPlaytimeUnconfirmed = source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
        hikarinagiResult?.getOrNull()?.let { !it.timeToFinishConfirmed } == true
    val nextmoePlaytimeMalformed = source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
        nextmoeResult?.getOrNull()?.playtimeMalformed == true
    val nextmoePlaytimeUnconfirmed = source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
        nextmoeResult?.getOrNull()?.let { !it.playtimeConfirmed && !it.playtimeMalformed } == true
    val playtimeUnconfirmedRetryable = !playtimePendingReread && (
        playtimeAwaitingConfirm ||
            hikarinagiPlaytimeUnconfirmed ||
            nextmoePlaytimeMalformed ||
            nextmoePlaytimeUnconfirmed
        )
    val playtimeRetrying = playtimeReading && playtimeUnconfirmedRetryable
    val nextmoeClearOnlyAllowed = source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
        nextmoePlaytimeMalformed &&
        !playtimePendingReread &&
        !playtimeReading
    val playtimeReadReady = playtimeReadResult?.isSuccess == true &&
        !playtimeRetrying &&
        (
            (!playtimeAwaitingConfirm && !hikarinagiPlaytimeUnconfirmed && !nextmoePlaytimeUnconfirmed) ||
                nextmoeClearOnlyAllowed
            )
    val playtimeTitle = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> stringResource(R.string.game_playtime_row_hikarinagi_title)
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> stringResource(R.string.game_playtime_row_nextmoe_title)
        else -> null
    }
    val remoteMinutes = when (source) {
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiResult?.getOrNull()?.timeToFinishMinutes
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeResult?.getOrNull()?.playtimeMinutes
        else -> null
    }
    val playtimeSummary = if (playtimeTitle != null) {
        when {
            playtimeReadResult == null -> stringResource(R.string.common_loading)
            // 畸形/未确认回读重试在途时在时长行显示加载态，保留成功结果以免阻断五态操作
            playtimeRetrying -> stringResource(R.string.common_loading)
            // 确认回读失败：失败分支会保留 pendingConfirmReread 供后续写入承接，须优先提示失败而非误显加载态
            playtimeAwaitingConfirm && playtimeReadResult.isFailure ->
                stringResource(R.string.game_playtime_confirm_reread_failed)
            // 确认回读尚在途（未失败且 pendingConfirmReread 为真）：显示加载态
            playtimeAwaitingConfirm && playtimePendingReread -> stringResource(R.string.common_loading)
            // 未萌聚合子块畸形：保留重试与进入弹窗清除本应用上报的入口，但弹窗内禁止上传覆盖
            nextmoePlaytimeMalformed -> stringResource(R.string.game_playtime_remote_malformed_hint)
            // 确认回读已完成但仍未获得有效时长证据时提示暂锁，引导用户点击重试后再修改
            playtimeAwaitingConfirm -> stringResource(R.string.game_playtime_confirm_reread_failed)
            // 普通读失败时顶部 statusHint 已展示完整错误文案，时长行不再重复渲染相同长报错
            playtimeReadResult.isFailure -> null
            hikarinagiPlaytimeUnconfirmed || nextmoePlaytimeUnconfirmed ->
                stringResource(R.string.game_playtime_confirm_reread_failed)
            remoteMinutes != null && localPlaytimeMinutes != null -> stringResource(
                R.string.game_playtime_row_remote_and_local,
                formatPlaytimeMinutesCompact(context, remoteMinutes),
                formatPlaytimeMinutesCompact(context, localPlaytimeMinutes),
            )
            remoteMinutes != null -> stringResource(
                R.string.game_playtime_row_remote_only,
                formatPlaytimeMinutesCompact(context, remoteMinutes),
            )
            localPlaytimeMinutes != null -> stringResource(
                R.string.game_playtime_row_unrecorded_and_local,
                formatPlaytimeMinutesCompact(context, localPlaytimeMinutes),
            )
            else -> stringResource(R.string.game_playtime_row_unrecorded)
        }
    } else {
        null
    }
    val statusHint = when (source) {
        AppSettingsStore.COVER_SOURCE_NEXTMOE ->
            if (nextmoeUnavailable) nextmoeStatusLine(context, game.nextmoeId, nextmoeResult) else null
        AppSettingsStore.COVER_SOURCE_VNDB ->
            if (vndbResult?.isFailure == true) vndbStatusLine(context, game.vndbId, vndbResult) else null
        AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
            if (hikarinagiResult?.isFailure == true) hikarinagiStatusLine(context, game.hikarinagiId, hikarinagiResult) else null
        else -> null
    }
    val statusHintIsError = when (source) {
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeUnavailable && nextmoeResult?.isFailure == true
        AppSettingsStore.COVER_SOURCE_VNDB -> vndbResult?.isFailure == true
        AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiResult?.isFailure == true
        else -> false
    }
    val onRetry: (() -> Unit)? = when {
        sourceReading -> null
        source == AppSettingsStore.COVER_SOURCE_NEXTMOE && (statusHintIsError || playtimeUnconfirmedRetryable) ->
            ({ nextmoeState.requestRetry() })
        source == AppSettingsStore.COVER_SOURCE_VNDB && statusHintIsError ->
            ({ vndbState.requestRetry() })
        source == AppSettingsStore.COVER_SOURCE_HIKARINAGI && (statusHintIsError || playtimeUnconfirmedRetryable) ->
            ({ hikarinagiState.requestRetry() })
        else -> null
    }
    PlayStatusPickDialog(
        sourceTitle = coverSourceTitle(source),
        options = when (source) {
            AppSettingsStore.COVER_SOURCE_BANGUMI -> bangumiStatusOptions
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiStatusOptions
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeStatusOptions
            else -> vndbStatusOptions
        },
        optionText = { labelRes -> stringResource(labelRes) },
        selected = when (source) {
            AppSettingsStore.COVER_SOURCE_BANGUMI -> bangumiResult?.getOrNull()?.type?.toString()
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> hikarinagiResult?.getOrNull()?.status
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> nextmoeResult?.getOrNull()?.state
            else -> vndbResult?.getOrNull()?.labelIds?.firstOrNull { it in VndbLabels.ALL }?.toString()
        },
        writing = writing,
        canDismiss = canDismiss,
        optionsEnabled = !nextmoeUnavailable,
        statusHint = statusHint,
        statusHintIsError = statusHintIsError,
        playtimeTitle = playtimeTitle,
        playtimeSummary = playtimeSummary,
        playtimeEnabled = !writing && playtimeReadReady && onOpenPlaytime != null,
        onOpenPlaytime = onOpenPlaytime,
        onRetry = onRetry,
        onDismiss = onDismiss,
        onPick = onPick,
        onUnbind = onUnbind,
    )
}

@Composable
private fun PlaySourceRow(
    sourceTitle: String,
    boundId: String?,
    statusLine: String,
    busy: Boolean,
    onClick: () -> Unit,
) {
    AppNavItem(
        title = sourceTitle,
        summary = when {
            boundId.isNullOrBlank() -> stringResource(R.string.game_play_status_unbound)
            // 四源已绑定行的 statusLine 恒非空（加载中/错误/未收藏/状态词），「已绑定」兜底
            // 随 Bangumi 读回接入移除——重开弹窗显示的是远端真实状态而非绑定回显
            else -> statusLine + " · " + boundId
        },
        summaryMaxLines = Int.MAX_VALUE,
        onClick = if (busy) null else onClick,
        leadingIcon = R.drawable.ic_play_status_source,
        // 弹窗条目自足禁用按压反馈（AGENTS.md 弹窗条目约定）
        indication = null,
        showArrow = true,
    )
}

internal fun bangumiStatusLine(
    context: Context,
    boundId: String?,
    result: Result<PlayStatusService.BangumiStatus>?,
): String {
    if (boundId.isNullOrBlank()) return ""
    // 读回容器复用三源口径：result == null 表示回读进行中，展示加载文案
    if (result == null) return AppLocaleController.wrap(context).getString(R.string.common_loading)
    val status = result.getOrNull()
    return when {
        status == null -> (result.exceptionOrNull()?.playStatusError() ?: PlayStatusError.UNKNOWN)
            .playStatusErrorMessage(context)
        // 读回 404 = 远端未收藏（私有收藏按官方 spec 同样 404，一并归一为未收藏）
        !status.exists -> AppLocaleController.wrap(context).getString(R.string.game_play_status_bangumi_not_collected)
        status.type == null -> AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
        else -> statusOptionText(context, bangumiStatusOptions, status.type.toString())
            ?: AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
    }
}

internal fun vndbStatusLine(
    context: Context,
    boundId: String?,
    result: Result<PlayStatusService.VndbStatus>?,
): String {
    if (boundId.isNullOrBlank()) return ""
    if (result == null) return AppLocaleController.wrap(context).getString(R.string.common_loading)
    val status = result.getOrNull()
    return when {
        status == null -> (result.exceptionOrNull()?.playStatusError() ?: PlayStatusError.UNKNOWN)
            .playStatusErrorMessage(context)
        status.labelIds.none { it in VndbLabels.ALL } -> {
            AppLocaleController.wrap(context).getString(R.string.game_play_status_not_listed)
        }
        else -> status.labelIds.filter { it in VndbLabels.ALL }
            .mapNotNull { statusOptionText(context, vndbStatusOptions, it.toString()) }
            .joinToString(" / ")
            .ifBlank { AppLocaleController.wrap(context).getString(R.string.game_play_status_not_listed) }
    }
}

internal fun hikarinagiStatusLine(
    context: Context,
    boundId: String?,
    result: Result<PlayStatusService.HikarinagiStatus>?,
): String {
    if (boundId.isNullOrBlank()) return ""
    if (result == null) return AppLocaleController.wrap(context).getString(R.string.common_loading)
    val rate = result.getOrNull()
    if (rate == null) {
        return (result.exceptionOrNull()?.playStatusError() ?: PlayStatusError.UNKNOWN)
            .playStatusErrorMessage(context)
    }
    val base = when {
        !rate.exists || rate.status.isNullOrBlank() ->
            AppLocaleController.wrap(context).getString(R.string.game_play_status_hikarinagi_not_marked)
        !isHikarinagiStatus(rate.status) ->
            AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
        else -> statusOptionText(context, hikarinagiStatusOptions, rate.status)
            ?: AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
    }
    return appendCompactPlaytime(context, base, rate.timeToFinishMinutes)
}

/**
 * 将远端时长附加到紧凑状态行；有意省略 `0` 分钟（与抽屉摘要口径一致），
 * 而二级选择弹窗与三级同步弹窗仍会显示 `0` 分钟以区分未萌已存在的 0 分钟记录与未记录 `null`。
 */
private fun appendCompactPlaytime(context: Context, base: String, minutes: Int?): String =
    if (minutes != null && minutes > 0) base + " · " + formatPlaytimeMinutesCompact(context, minutes) else base

internal fun nextmoeStatusLine(
    context: Context,
    boundId: String?,
    result: Result<PlayStatusService.NextMoeStatus>?,
): String {
    if (boundId.isNullOrBlank()) return ""
    if (result == null) return AppLocaleController.wrap(context).getString(R.string.common_loading)
    val state = result.getOrNull()
    if (state == null) {
        return (result.exceptionOrNull()?.playStatusError() ?: PlayStatusError.UNKNOWN)
            .playStatusErrorMessage(context)
    }
    val base = when {
        !state.exists || state.state.isNullOrBlank() ->
            AppLocaleController.wrap(context).getString(R.string.game_play_status_nextmoe_not_marked)
        !isNextMoeWorkState(state.state) ->
            AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
        else -> statusOptionText(context, nextmoeStatusOptions, state.state)
            ?: AppLocaleController.wrap(context).getString(R.string.game_play_status_unknown_state)
    }
    return appendCompactPlaytime(context, base, state.playtimeMinutes)
}

/**
 * 抽屉「游玩状态」条目副文本聚合结果：[line] 为展示文案；[cacheable] 表示所有回读来源均成功
 * （任一来源失败则整行即时展示、不入 TTL 缓存）。
 */
internal data class PlayStatusDrawerSummary(val line: String?, val cacheable: Boolean)

/**
 * 抽屉「游玩状态」条目副文本：绑定且已授权来源的远端状态一行汇总。逐源授权门：
 * 已绑定但未授权的来源既不发起回读、也不产出文案行；Bangumi 经单条收藏 GET 读回远端
 * 收藏状态（与三源同构，404 归一未收藏）。须在 Dispatchers.IO 调用。
 * 来源名统一走本地化 [coverSourceTitle(context, …)]（同口径，LOGIC-5：缓存键含 localeTag，
 * 本地化安全；VNDB/Hikarinagi/Bangumi 无本地化键时与 ASCII 原名一致）。
 */
internal fun playStatusDrawerSummary(
    context: Context,
    game: ScanGame,
    bangumiAuthorized: Boolean,
    vndbAuthorized: Boolean,
    hikarinagiAuthorized: Boolean,
    nextmoeAuthorized: Boolean = false,
): PlayStatusDrawerSummary {
    val parts = mutableListOf<String>()
    var cacheable = true
    if (vndbAuthorized) {
        game.vndbId?.takeIf { it.isNotBlank() }?.let { id ->
            val result = statusResult { PlayStatusService.readVndbStatus(context, id) }
            if (result.isFailure) cacheable = false
            parts.add(coverSourceTitle(context, AppSettingsStore.COVER_SOURCE_VNDB) + " · " + vndbStatusLine(context, id, result))
        }
    }
    if (hikarinagiAuthorized) {
        game.hikarinagiId?.takeIf { it.isNotBlank() }?.let { id ->
            val result = statusResult { PlayStatusService.readHikarinagiStatus(context, id) }
            if (result.isFailure) cacheable = false
            parts.add(coverSourceTitle(context, AppSettingsStore.COVER_SOURCE_HIKARINAGI) + " · " + hikarinagiStatusLine(context, id, result))
        }
    }
    if (nextmoeAuthorized) {
        game.nextmoeId?.takeIf { it.isNotBlank() }?.let { id ->
            val result = statusResult { PlayStatusService.readNextMoeStatus(context, id) }
            if (result.isFailure) cacheable = false
            parts.add(coverSourceTitle(context, AppSettingsStore.COVER_SOURCE_NEXTMOE) + " · " + nextmoeStatusLine(context, id, result))
        }
    }
    if (bangumiAuthorized) {
        game.bangumiId?.takeIf { it.isNotBlank() }?.let { id ->
            val result = statusResult { PlayStatusService.readBangumiStatus(context, id) }
            if (result.isFailure) cacheable = false
            parts.add(
                coverSourceTitle(context, AppSettingsStore.COVER_SOURCE_BANGUMI) + " · " +
                    bangumiStatusLine(context, id, result),
            )
        }
    }
    return PlayStatusDrawerSummary(parts.joinToString(" · ").ifBlank { null }, cacheable)
}

/**
 * 状态选择：单选列表，点选即写入（写入期间禁点）；底部提供「解绑条目」。
 * 等待语义（BK-56 文档固化）：写入期间遮罩/返回/条目点选一致禁用——底层为阻塞 IO、
 * 单请求最坏 ~35s（connect 15s + read 20s，core/net HttpJson 超时），无中途取消途径；
 * 与凭据弹窗（CredentialTokenDialog）同口径，防半保存状态。
 */
@Composable
private fun PlayStatusPickDialog(
    sourceTitle: String,
    options: List<PlayStatusOption>,
    optionText: @Composable (Int) -> String,
    selected: String?,
    writing: Boolean,
    canDismiss: () -> Boolean,
    optionsEnabled: Boolean = true,
    statusHint: String? = null,
    statusHintIsError: Boolean = false,
    playtimeTitle: String? = null,
    playtimeSummary: String? = null,
    playtimeEnabled: Boolean = false,
    onOpenPlaytime: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onUnbind: () -> Unit,
) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        onLockDismiss = onDismiss,
        dismissEnabled = !writing,
        dismissEnabledNow = canDismiss,
        title = { Text(stringResource(R.string.game_play_status_pick_title, sourceTitle), style = MaterialTheme.typography.titleMedium) },
        text = {
            val secondaryColor = appDialogSecondaryTextColor()
            val displayHint = rememberLastNonNull(statusHint?.takeIf { it.isNotBlank() })
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ExpandVisibility(visible = !statusHint.isNullOrBlank()) {
                    if (displayHint != null) {
                        BlurCrossfade(
                            targetState = displayHint to statusHintIsError,
                            label = "playStatusPickHint",
                        ) { (hintText, isError) ->
                            Text(
                                hintText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isError) MaterialTheme.colorScheme.error else secondaryColor,
                            )
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).dialogListHeight(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lazyItems(options, key = { it.code }, contentType = { "play_status_option" }) { option ->
                        AppNavItem(
                            title = optionText(option.labelRes),
                            summary = if (selected == option.code) {
                                stringResource(R.string.game_play_status_current)
                            } else {
                                null
                            },
                            onClick = if (writing || !optionsEnabled) null else ({ onPick(option.code) }),
                            leadingIcon = R.drawable.ic_sheet_play_status,
                            // 弹窗条目自足禁用按压反馈（AGENTS.md 弹窗条目约定）
                            indication = null,
                            // 点选即写入的「执行动作」条目：隐藏跳转箭头（AGENTS.md 功能跳转条目规范）
                            showArrow = false,
                        )
                    }
                    if (playtimeTitle != null && onOpenPlaytime != null) {
                        item(key = "playtime_sync_entry", contentType = "playtime_entry") {
                            AppNavItem(
                                title = playtimeTitle,
                                summary = playtimeSummary,
                                summaryMaxLines = Int.MAX_VALUE,
                                onClick = if (playtimeEnabled) onOpenPlaytime else null,
                                leadingIcon = R.drawable.ic_sheet_play_status,
                                indication = null,
                                showArrow = true,
                            )
                        }
                    }
                }
            }
        },
        actions = buildList {
            add(
                DialogActionButton(
                    stringResource(R.string.common_retry), DialogActionRole.Primary,
                    visible = onRetry != null, enabled = !writing && onRetry != null,
                    leadingIcon = R.drawable.ic_game_scan, onClick = { onRetry?.invoke() },
                ),
            )
            add(
                DialogActionButton(
                    stringResource(R.string.game_play_status_unbind), DialogActionRole.Danger,
                    enabled = !writing, leadingIcon = R.drawable.ic_sheet_delete, onClick = onUnbind,
                ),
            )
        },
    )
}

private sealed interface SubjectBindContentState {
    data object Idle : SubjectBindContentState
    data object Searching : SubjectBindContentState
    data class Error(val error: CoverErrorCode) : SubjectBindContentState
    data object Empty : SubjectBindContentState
    data class Results(val candidates: List<CoverSearchCandidate>) : SubjectBindContentState
}

/**
 * 条目绑定：关键词搜索 Bangumi / VNDB / Hikarinagi / 未萌 NextMoe 候选，点选即绑定（只写绑定 id，不动封面）。
 * 搜索与封面刮削共用候选映射，但不受封面来源启用开关约束。等待语义（BK-56 文档固化）：
 * 绑定进行中遮罩/返回/取消钮/候选点选一致禁用，搜索与绑定均为阻塞 IO、单请求最坏 ~35s
 * （HttpJson 超时），无中途取消途径，与状态选择弹窗/凭据弹窗同口径。
 */
@Composable
internal fun SubjectBindDialog(
    game: ScanGame,
    source: String,
    onDismiss: () -> Unit,
    onBound: (ScanGame) -> Unit,
) {
    val context = LocalContext.current
    val latestGame by rememberUpdatedState(game)
    var keyword by rememberSaveable(source, game.uri) { mutableStateOf(game.title) }
    var searching by remember(source, game.uri) { mutableStateOf(false) }
    var noMatch by rememberSaveable(source, game.uri) { mutableStateOf(false) }
    var errorCode by rememberSaveable(source, game.uri) { mutableStateOf<CoverErrorCode?>(null) }
    var candidates by rememberSaveable(source, game.uri, stateSaver = CoverSearchCandidatesSaver) {
        mutableStateOf(emptyList<CoverSearchCandidate>())
    }
    var binding by remember(source, game.uri) { mutableStateOf(false) }
    var searchRejects by remember(source, game.uri) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun search() {
        if (searching || binding) return
        val query = keyword.trim()
        if (query.isEmpty()) {
            searchRejects++
            return
        }
        searching = true
        noMatch = false
        errorCode = null
        candidates = emptyList()
        scope.launch {
            try {
                when (
                    val result = withContext(Dispatchers.IO) {
                        PlayStatusService.searchBindingCandidates(context, source, query)
                    }
                ) {
                    is CoverSearchResult.Success -> {
                        // 同 source+id 候选去重：列表 key 以 source:id 唯一，
                        // 上游重复条目会使 LazyColumn 因重复 key 崩溃
                        candidates = result.candidates.distinctBy { it.source + ":" + it.id }
                        noMatch = candidates.isEmpty()
                    }
                    is CoverSearchResult.Failure -> errorCode = result.error
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorCode = CoverErrorCode.UNKNOWN
            } finally {
                searching = false
            }
        }
    }

    fun bind(candidate: CoverSearchCandidate) {
        if (searching || binding) return
        val targetGame = latestGame
        binding = true
        scope.launch {
            val updated = try {
                withContext(Dispatchers.IO) {
                    try {
                        PlayStatusService.bindSubject(context, targetGame, source, candidate.id, candidate.metadataTitle)
                            ?.also { PlayStatusSummaryCache.invalidate(targetGame.uri) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        // 绑定失败按既有语义提示 AppNotice，留日志便于排障
                        Log.w(PLAY_STATUS_LOG_TAG, "bind subject failed", t)
                        null
                    }
                }
            } finally {
                binding = false
            }
            if (updated != null) {
                onBound(updated)
            } else {
                AppNotice.makeText(
                    context,
                    AppLocaleController.wrap(context).getString(R.string.game_bind_subject_failed),
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Failure,
                ).show()
            }
        }
    }

    AppAlertDialog(
        onDismissRequest = { if (!binding) onDismiss() },
        dismissEnabled = !binding,
        title = {
            Text(
                stringResource(R.string.game_bind_subject_title, coverSourceTitle(source)),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 输入区内禁用全部点击/按压反馈（AGENTS.md 弹窗点击反馈统一规范）
                CompositionLocalProvider(LocalIndication provides NoIndication) {
                    AppSearchField(
                        query = keyword,
                        onQueryChange = { keyword = it },
                        onSearch = { search() },
                        imeAction = ImeAction.Search,
                        leadingIcon = painterResource(R.drawable.ic_game_search),
                        iconContentDescription = stringResource(R.string.game_bind_subject_search),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.shakeOnTrigger(searchRejects, amplitude = 6.dp),
                    )
                }
                val contentState = when {
                    searching -> SubjectBindContentState.Searching
                    errorCode != null -> SubjectBindContentState.Error(errorCode!!)
                    noMatch -> SubjectBindContentState.Empty
                    candidates.isNotEmpty() -> SubjectBindContentState.Results(candidates)
                    else -> SubjectBindContentState.Idle
                }
                val activeContent = contentState.takeIf { it != SubjectBindContentState.Idle }
                val shownContent = rememberLastNonNull(activeContent)
                ExpandVisibility(
                    visible = activeContent != null,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).clipToBounds(),
                    label = "subjectBindExpand",
                ) {
                    BlurCrossfade(
                        targetState = shownContent ?: SubjectBindContentState.Idle,
                        modifier = Modifier.fillMaxWidth(),
                        label = "subjectBindContent",
                    ) { state ->
                        when (state) {
                            SubjectBindContentState.Idle -> Unit
                            SubjectBindContentState.Searching -> Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp))
                            }
                            is SubjectBindContentState.Error -> Text(
                                state.error.coverErrorMessage(context),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            SubjectBindContentState.Empty -> Text(
                                stringResource(R.string.game_bind_subject_no_match),
                                style = MaterialTheme.typography.bodyMedium,
                                color = appDialogSecondaryTextColor(),
                            )
                            is SubjectBindContentState.Results -> LazyColumn(
                                modifier = Modifier.fillMaxWidth().dialogListHeight(320.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                lazyItems(
                                    state.candidates,
                                    key = { it.source + ":" + it.id },
                                    contentType = { "bind_candidate" },
                                ) { candidate ->
                                    AppNavItem(
                                        title = candidate.title,
                                        titleMaxLines = 2,
                                        summary = candidate.detail.ifBlank { candidate.subtitle },
                                        onClick = if (searching || binding) null else ({ bind(candidate) }),
                                        leadingIcon = R.drawable.ic_cover_source,
                                        // 弹窗条目自足禁用按压反馈（AGENTS.md 弹窗条目约定）
                                        indication = null,
                                        // 点选即绑定的「执行动作」条目：隐藏跳转箭头（AGENTS.md 功能跳转条目规范）
                                        showArrow = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        actions = listOf(
            DialogActionButton(
                text = stringResource(if (searching) R.string.game_searching else R.string.game_search),
                role = DialogActionRole.Primary,
                animateLabel = true,
                enabled = keyword.trim().isNotEmpty() && !searching && !binding,
                onClick = { search() },
            ),
            // 绑定无法中途取消，和遮罩/返回键采用相同的关闭规则。
            DialogActionButton(
                text = stringResource(R.string.common_cancel),
                role = DialogActionRole.Cancel,
                enabled = !binding,
                onClick = { if (!binding) onDismiss() },
            ),
        ),
    )
}

/**
 * 合并 Hikarinagi 回读结果：
 * 仅当回读携带已确认的时长证据（`timeToFinishConfirmed == true`，含显式 `null` 或 `0` 清空）时
 * 替换分钟值；若回读返回未确认的畸形 `time_to_finish_minutes`（`timeToFinishConfirmed == false`），
 * 保留最近已知的分钟值并维持 `timeToFinishConfirmed = false`，避免来源摘要丢失最近已知耗时。
 */
internal fun mergeHikarinagiStatusRead(
    previous: PlayStatusService.HikarinagiStatus?,
    loaded: PlayStatusService.HikarinagiStatus,
): PlayStatusService.HikarinagiStatus = if (!loaded.timeToFinishConfirmed && previous?.timeToFinishMinutes != null) {
    loaded.copy(timeToFinishMinutes = previous.timeToFinishMinutes)
} else {
    loaded
}

internal data class HikarinagiStatusWriteFallback(
    val timeToFinishMinutes: Int?,
    val timeToFinishConfirmed: Boolean,
)

/**
 * 计算 Hikarinagi 五态写入响应未携带可确认时长时的回退状态：
 * 仅当当前已有已确认的远端回读结果（含「已确认空值」）时沿用其确认态；
 * 若初次 GET 未完成、读取失败或先前时长本身未确认，必须保持 `timeToFinishConfirmed = false`，
 * 避免把未知远端耗时误当作已确认空值放行后续覆盖写入。
 */
internal fun resolveHikarinagiStatusWriteFallback(
    livePrevious: PlayStatusService.HikarinagiStatus?,
    preservedMinutes: Int?,
): HikarinagiStatusWriteFallback = if (livePrevious != null) {
    HikarinagiStatusWriteFallback(
        timeToFinishMinutes = livePrevious.timeToFinishMinutes,
        timeToFinishConfirmed = livePrevious.timeToFinishConfirmed,
    )
} else {
    HikarinagiStatusWriteFallback(
        timeToFinishMinutes = preservedMinutes,
        timeToFinishConfirmed = false,
    )
}

/**
 * 构造未萌游玩时长写入成功后的乐观状态：
 * 跨应用聚合值按 `maxOf(previous, written)` 乐观展示，同时保留写入前已知的
 * `playtimeMalformed` / `playtimeConfirmed` 标记；若在途确认回读已失败（[liveReadFailed]），
 * 则显式置 `playtimeConfirmed = false`，避免在新的确认回读返回前错误放行上传门控。
 */
internal fun applyNextMoeOptimisticPlaytime(
    previous: PlayStatusService.NextMoeStatus,
    writtenMinutes: Int,
    liveReadFailed: Boolean = false,
): PlayStatusService.NextMoeStatus {
    val optimisticMinutes = previous.playtimeMinutes?.let { maxOf(it, writtenMinutes) } ?: writtenMinutes
    return previous.copy(
        playtimeMinutes = optimisticMinutes,
        playtimeConfirmed = previous.playtimeConfirmed && !liveReadFailed,
    )
}

/**
 * 判定时长写/删失败是否属于「服务端可能已提交但响应丢失/畸形」的歧义故障：
 * 此类故障须立即失效抽屉摘要缓存并触发确认回读，避免保留陈旧的 `Ready` 值或缓存摘要。
 */
internal fun isAmbiguousPlaytimeMutationError(error: PlayStatusError): Boolean = when (error) {
    PlayStatusError.NEXTMOE_NETWORK,
    PlayStatusError.HIKARINAGI_NETWORK,
    PlayStatusError.UNKNOWN,
    -> true
    else -> false
}

/**
 * 写操作回落到 UI 时的状态决策：
 * - [applyOptimisticResult]：目标绑定与登录会话代次（区别于后台刷新递增的 credentialEpoch）均仍一致时为 true；
 * - [triggerBangumiReread]：同登录会话期间 Bangumi 发生了令牌轮换时为 true，写后追加一次确认回读；
 * - [triggerHikarinagiReread]：同登录会话期间 Hikarinagi 发生了令牌轮换时为 true，写后追加一次确认回读；
 * - [triggerNextMoeReread]：同登录会话期间未萌 NextMoe 发生了令牌轮换时为 true，写后追加一次确认回读。
 */
internal data class PlayStatusWriteDecision(
    val applyOptimisticResult: Boolean,
    val triggerHikarinagiReread: Boolean,
    val triggerNextMoeReread: Boolean = false,
    val triggerBangumiReread: Boolean = false,
)

internal fun evaluatePlayStatusWriteDecision(
    source: String,
    targetUri: String,
    boundId: String,
    sourceSessionEpoch: Long,
    sourceCredentialEpoch: Long,
    latestGame: ScanGame,
    liveBangumiSessionEpoch: Long = BangumiAuthStore.sessionEpoch.value,
    liveVndbSessionEpoch: Long = VndbAuthStore.sessionEpoch.value,
    liveHikarinagiSessionEpoch: Long = HikarinagiAuthStore.sessionEpoch.value,
    liveHikarinagiCredentialEpoch: Long = HikarinagiAuthStore.credentialEpoch.value,
    liveNextMoeSessionEpoch: Long = NextMoeAuthStore.sessionEpoch.value,
    liveNextMoeCredentialEpoch: Long = NextMoeAuthStore.credentialEpoch.value,
    liveBangumiCredentialEpoch: Long = BangumiAuthStore.credentialEpoch.value,
): PlayStatusWriteDecision {
    val stillSameSession = latestGame.uri == targetUri && when (source) {
        AppSettingsStore.COVER_SOURCE_BANGUMI ->
            latestGame.bangumiId == boundId && liveBangumiSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_VNDB ->
            latestGame.vndbId == boundId && liveVndbSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
            latestGame.hikarinagiId == boundId && liveHikarinagiSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_NEXTMOE ->
            latestGame.nextmoeId == boundId && liveNextMoeSessionEpoch == sourceSessionEpoch
        else -> false
    }
    val triggerBangumiReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_BANGUMI &&
        liveBangumiCredentialEpoch != sourceCredentialEpoch
    val triggerHikarinagiReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
        liveHikarinagiCredentialEpoch != sourceCredentialEpoch
    val triggerNextMoeReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
        liveNextMoeCredentialEpoch != sourceCredentialEpoch
    return PlayStatusWriteDecision(
        applyOptimisticResult = stillSameSession,
        triggerHikarinagiReread = triggerHikarinagiReread,
        triggerNextMoeReread = triggerNextMoeReread,
        triggerBangumiReread = triggerBangumiReread,
    )
}
