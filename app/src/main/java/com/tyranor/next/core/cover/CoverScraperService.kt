package com.tyranor.next.core.cover

import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import android.content.Context
import android.net.Uri
import android.util.Log
import com.tyranor.next.core.auth.HikarinagiAccessTokenResult
import com.tyranor.next.core.auth.HikarinagiAuthError
import com.tyranor.next.core.auth.HikarinagiAuthService
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.net.httpJson
import com.tyranor.next.core.net.httpJsonResult
import com.tyranor.next.core.net.optNonBlankString
import com.tyranor.next.core.net.urlEncode
import com.tyranor.next.core.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

data class CoverScrapeResult(
    val games: List<ScanGame>,
    val updatedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val titleCount: Int = 0,
)

enum class ScrapeMode { LIBRARY, MISSING_TITLES, REFRESH_TITLES }

data class CoverSearchCandidate(
    val source: String,
    val id: String,
    val title: String,
    val subtitle: String,
    val detail: String,
    val score: Int? = null,
    /** 预览地址：搜索结果卡片加载用（VNDB 固定为缩略图）。 */
    val coverUrl: String,
    /** 落库下载地址；为 null 时回退 [coverUrl]（VNDB 大图开关开启时这里是原图）。 */
    val downloadUrl: String? = null,
    /** VNDB 候选携带的元数据（绑定后可写入游戏库）；带 `vndb:v…` ref 的未萌 NextMoe 候选同样携带。 */
    val vndbId: String? = null,
    /** Bangumi 候选携带的条目 id（绑定后可写入游戏库）。 */
    val bangumiId: String? = null,
    /** Hikarinagi 候选携带的条目 id（绑定后可写入游戏库）。 */
    val hikarinagiId: String? = null,
    /** 未萌 NextMoe 候选携带的作品 id（catalog work id，绑定后可写入游戏库）。 */
    val nextmoeId: String? = null,
    val metadataTitle: String? = null,
    val names: TitleNames = emptyMap(),
)

sealed interface CoverSearchResult {
    data class Success(val candidates: List<CoverSearchCandidate>) : CoverSearchResult

    /** 失败只带错误码，文案由 UI 映射（`ui/cover/CoverErrorMessages.kt`）。 */
    data class Failure(val error: CoverErrorCode) : CoverSearchResult
}

object CoverScraperService {
    suspend fun scrapeLibraryCovers(
        context: Context,
        games: List<ScanGame>,
        mode: ScrapeMode = ScrapeMode.LIBRARY,
        onCoverUpdated: suspend (original: ScanGame, updated: ScanGame) -> Unit = { _, _ -> },
    ): CoverScrapeResult = scrapeGames(context, games, onCoverUpdated, mode) { code, count ->
        AppDiagnostics.record(AppDiagnosticOperation.COVER, "BATCH_SOURCE", code.name, count = count)
    }

    internal suspend fun scrapeGames(
        context: Context,
        games: List<ScanGame>,
        onCoverUpdated: suspend (original: ScanGame, updated: ScanGame) -> Unit,
        mode: ScrapeMode = ScrapeMode.LIBRARY,
        recordSourceError: (CoverErrorCode, Int) -> Unit,
    ): CoverScrapeResult {
        val onlyMissing = AppSettingsStore.isCoverScraperOnlyMissing(context)
        val includeCovers = mode == ScrapeMode.LIBRARY
        val includeNames = !includeCovers || AppSettingsStore.scrapeTitles(context)
        val refresh = mode == ScrapeMode.REFRESH_TITLES || (includeCovers && !AppSettingsStore.onlyMissingTitles(context))
        val preference = AppSettingsStore.effectiveTitleLanguage(context)
        val sources = AppSettingsStore.getCoverScraperSourceOrder(context)
            .filter { AppSettingsStore.isCoverScraperSourceEnabled(context, it) }

        var updatedCount = 0
        var titleCount = 0
        var skippedCount = 0
        var failedCount = 0
        val sourceErrors = mutableMapOf<CoverErrorCode, Int>()

        try {
            val updatedGames = games.map { game ->
                coroutineContext.ensureActive()
                val local = if (includeCovers) {
                    val base = if (Xs4IconCover.isIconCoverUri(game.coverUri)) game.copy(coverUri = null) else game
                    runCatchingCancellable { EngineScanner.applyLocalCover(context, base) }.getOrDefault(base)
                } else game
                val requestCover = includeCovers && !keepsLocalCover(onlyMissing, local.coverUri)
                val names = TitleCollection(game, refresh)
                val target = (game.titles.language ?: preference)?.takeIf { it in GameTitleLanguage.translations }
                val requestedLanguages = if (!includeCovers && target == null) GameTitleLanguage.translations else listOfNotNull(target)
                // 本地显示不禁用译名。常规批量读完整个命中响应，但不为凑齐五种语言遍历所有来源。
                fun needNames() = includeNames && when {
                    target != null -> names.needs(target)
                    !includeCovers -> GameTitleLanguage.translations.any(names::needs)
                    else -> !names.hasResult && (refresh || game.titles.localized.values.none { it.scraped != null }) &&
                        GameTitleLanguage.translations.any(names::needs)
                }
                val requested = requestCover || needNames()
                var cover: ScanGame? = null
                for (source in sources) {
                    val download = requestCover && cover == null
                    if (!download && !needNames()) break
                    coroutineContext.ensureActive()
                    val result = runCatchingCancellable {
                        scrapeWithSource(context, local.copy(coverUri = null), source, download,
                            if (includeNames) names else null, requestedLanguages, needNames())
                    }.onFailure { failure ->
                        val code = failure.toCoverErrorCode()
                        sourceErrors[code] = (sourceErrors[code] ?: 0) + 1
                    }.getOrNull()
                    if (download && !result?.coverUri.isNullOrBlank()) cover = result.asCoverOnlyUpdateFrom(local)
                }
                val resolved = cover ?: if (requestCover) {
                    applyXs4IconCover(context, local).takeIf { !it.coverUri.isNullOrBlank() } ?: game
                } else local
                val updated = resolved.copy(titles = names.result())
                val changedCover = resolved.coverUri != game.coverUri || resolved.coverSource != game.coverSource
                val changedNames = updated.titles != game.titles
                if (changedCover) updatedCount++
                if (changedNames) titleCount++
                if (!changedCover && !changedNames) {
                    if (requested && sources.isNotEmpty() && !names.hasResult) failedCount++ else skippedCount++
                }
                if (updated != game) onCoverUpdated(game, updated)
                updated
            }
            return CoverScrapeResult(updatedGames, updatedCount, skippedCount, failedCount, titleCount)
        } finally {
            // 取消或持久化回调中断时，仍汇总此前已捕获的来源故障；不把中断自身算作来源失败。
            sourceErrors.forEach { (code, count) ->
                runCatching { recordSourceError(code, count) }
            }
        }
    }

    /** XSYS4 图标兜底（调用方须已确认本地与在线来源都无封面）；用户已有封面不覆盖，不写游戏目录。 */
    private fun applyXs4IconCover(context: Context, game: ScanGame): ScanGame {
        if (!Xs4IconCover.needsFallback(game.engine, game.coverUri)) return game
        val cover = runCatchingCancellable { Xs4IconCover.resolveCoverUri(context, game) }.getOrNull()
            ?: return game
        return game.copy(coverUri = cover, coverSource = AppSettingsStore.COVER_SOURCE_LOCAL)
    }

    /**
     * 一级候选：[vndbId] 非空时部分来源（未萌 NextMoe）会走精确反查而非关键词模糊匹配，
     * 由调用方决定是否传（交互式搜索仅在关键词未被改动、即等于游戏自身标题时传）。
     */
    fun searchCoverCandidates(
        context: Context,
        source: String,
        keyword: String,
        limit: Int = 8,
        vndbId: String? = null,
    ): CoverSearchResult {
        val query = keyword.trim()
        if (query.isBlank()) return CoverSearchResult.Success(emptyList())
        if (source !in AppSettingsStore.DEFAULT_COVER_SCRAPER_SOURCES) {
            return CoverSearchResult.Failure(CoverErrorCode.INVALID_SOURCE)
        }
        if (!AppSettingsStore.isCoverScraperSourceEnabled(context, source)) {
            return CoverSearchResult.Failure(CoverErrorCode.SOURCE_DISABLED)
        }
        return runCatchingCancellable {
            searchWithSource(context, source, query, limit.coerceIn(1, 10),
                vndbId?.takeIf { source == AppSettingsStore.COVER_SOURCE_NEXTMOE && it.isNotBlank() })
        }
            .fold(
                onSuccess = { CoverSearchResult.Success(it) },
                onFailure = { failure -> coverFailure("SEARCH", failure) },
            )
    }

    /**
     * 二级候选：部分来源（未萌 NextMoe）一个作品有多张封面，按一级候选 [work] 拉取其可获取的封面（单页上限 100）。
     * 不支持二级的来源返回空列表（见 [supportsCoverDrillDown]）；来源有效性与启用态校验与一级一致。
     */
    fun searchWorkCovers(
        context: Context,
        source: String,
        work: CoverSearchCandidate,
        limit: Int = 100,
    ): CoverSearchResult {
        if (source !in AppSettingsStore.DEFAULT_COVER_SCRAPER_SOURCES) {
            return CoverSearchResult.Failure(CoverErrorCode.INVALID_SOURCE)
        }
        if (!AppSettingsStore.isCoverScraperSourceEnabled(context, source)) {
            return CoverSearchResult.Failure(CoverErrorCode.SOURCE_DISABLED)
        }
        if (!supportsCoverDrillDown(source)) return CoverSearchResult.Success(emptyList())
        return runCatchingCancellable { searchWorkCoversWithSource(context, source, work, limit) }
            .fold(
                onSuccess = { CoverSearchResult.Success(it) },
                onFailure = { failure -> coverFailure("DETAIL", failure) },
            )
    }

    private fun coverFailure(stage: String, failure: Throwable): CoverSearchResult.Failure {
        val code = failure.toCoverErrorCode()
        if (failure !is CoverSearchException) Log.w(TAG, "cover source request failed", failure)
        AppDiagnostics.record(AppDiagnosticOperation.COVER, stage, code.name)
        return CoverSearchResult.Failure(code)
    }

    private fun searchWorkCoversWithSource(
        context: Context,
        source: String,
        work: CoverSearchCandidate,
        limit: Int,
    ): List<CoverSearchCandidate> = when (source) {
        AppSettingsStore.COVER_SOURCE_NEXTMOE -> NextMoeCoverService.listCovers(work, limit, context)
        else -> emptyList()
    }

    /**
     * 条目绑定搜索（游玩状态）：接受 VNDB/Bangumi/Hikarinagi/NextMoe 可绑定来源，与封面搜索共用候选
     * 清洗/映射，但不校验封面来源启用开关（绑定能力独立于封面刮削开关）。失败抛出
     * [CoverSearchException]，由 [PlayStatusService.searchBindingCandidates] 收敛为错误码。
     */
    internal fun searchCandidatesForBinding(
        context: Context,
        source: String,
        keyword: String,
        limit: Int,
    ): List<CoverSearchCandidate> {
        require(
            source == AppSettingsStore.COVER_SOURCE_VNDB ||
                source == AppSettingsStore.COVER_SOURCE_BANGUMI ||
                source == AppSettingsStore.COVER_SOURCE_HIKARINAGI ||
                source == AppSettingsStore.COVER_SOURCE_NEXTMOE,
        ) {
            "unsupported binding source: $source"
        }
        return searchWithSource(context, source, keyword, limit, requireCover = false)
    }

    /** 该来源是否支持「作品 → 多封面」的两级选择。 */
    fun supportsCoverDrillDown(source: String): Boolean =
        source == AppSettingsStore.COVER_SOURCE_NEXTMOE

    /** 手选封面时直接复用该作品的名称，只有同种语言有多个可用译名才需要确认。 */
    internal fun titleChoices(
        context: Context,
        game: ScanGame,
        candidate: CoverSearchCandidate,
    ): Map<GameTitleLanguage, List<String>> {
        if (candidate.source != AppSettingsStore.COVER_SOURCE_NEXTMOE || !titlesEnabled(context, candidate.source)) {
            return emptyMap()
        }
        return TitleCollection(game, refresh = !AppSettingsStore.onlyMissingTitles(context)).nextMoeChoices(candidate)
    }

    private fun titlesEnabled(context: Context, source: String) =
        AppSettingsStore.scrapeTitles(context) && AppSettingsStore.isCoverScraperSourceEnabled(context, source)

    /**
     * 手动绑定封面候选：下载新图后经 [GameLibraryFacade.commitCoverUpdate] 单行原子落库，
     * 旧封面文件只在落库成功后回收——「下载 → 落库 → 删旧图」收敛在同一同步段内，UI 协程
     * 在下载完成与回调之间被取消（旋转/关闭抽屉）不会再出现「旧封面已删 + DB 未更新 +
     * 新封面孤儿」的半持久化状态。只返回已提交的行；未入库、已删除或已重建均不采纳。
     */
    fun bindCoverCandidate(
        context: Context,
        game: ScanGame,
        candidate: CoverSearchCandidate,
        chosenTitles: TitleNames = emptyMap(),
        expectedGeneration: Long? = null,
    ): ScanGame? {
        val downloadUrl = candidate.downloadUrl?.takeIf { it.isNotBlank() } ?: candidate.coverUrl
        val (snapshot, revisions) = GameLibraryFacade.loadGamesWithBindingRevisions(context, listOf(game))
        val existing = snapshot.singleOrNull() ?: return null
        val generation = revisions.getValue(game.uri).entryGeneration
        if (expectedGeneration != null && generation != expectedGeneration) return null
        val cover = CoverImageCache.downloadForBinding(context, downloadUrl, game.uri, candidate.source)
            ?: if (candidate.source == AppSettingsStore.COVER_SOURCE_STEAM) {
                candidate.id.toIntOrNull()?.let { SteamCoverSource.downloadSteamHeader(context, game, it) }
            } else null
        if (cover == null) return null
        // 只查询玩家选中的作品。补查发生在库锁外，失败不能阻止已经下载好的封面落库。
        val refresh = !AppSettingsStore.onlyMissingTitles(context)
        val names = selectedTitles(context, existing, candidate, refresh)
        fun bind(current: ScanGame): ScanGame {
            val bound = current.mergeCoverBind(candidate).copy(coverUri = cover, coverSource = candidate.source)
            if (names.isEmpty()) return bound
            val collection = TitleCollection(current, refresh)
            // 下载期间可能改名；仅接受仍属于所选作品、仍可写入的选项。
            val options = if (chosenTitles.isEmpty()) emptyMap() else collection.nextMoeChoices(candidate)
            val valid = chosenTitles.filter { (lang, value) ->
                value in options[lang].orEmpty() && current.titles.localized[lang] == game.titles.localized[lang]
            }
            collection.add(candidate.source, names, valid)
            val metadata = valid[GameTitleLanguage.SIMPLIFIED]
                ?: valid[GameTitleLanguage.TRADITIONAL]?.takeIf { GameTitleLanguage.SIMPLIFIED !in names }
                ?: bound.metadataTitle
            return bound.copy(titles = collection.result(preferLegacyAlias = valid.isEmpty()), metadataTitle = metadata)
        }
        var replacedCoverUri: String? = game.coverUri
        val commit = GameLibraryFacade.commitCoverUpdate(context, game.uri, generation, confirmUnchanged = true) { current ->
            replacedCoverUri = current.coverUri
            bind(current)
        }
        val persisted = commit.game
        if (persisted == null) {
            if (commit.committedCoverUri != cover) discardUncommittedCover(context, cover, replacedCoverUri)
            if (commit.failed) throw CoverSearchException(CoverErrorCode.SAVE_FAILED)
            return null
        }
        GameLibraryFacade.notifyGamesChanged()
        CoverImageCache.deleteCachedCover(context, replacedCoverUri, exceptUri = persisted.coverUri)
        return persisted
    }

    private fun selectedTitles(
        context: Context,
        game: ScanGame,
        candidate: CoverSearchCandidate,
        refresh: Boolean,
    ): TitleNames {
        if (!titlesEnabled(context, candidate.source)) return emptyMap()
        if (candidate.names.isNotEmpty()) return candidate.names
        // Hikarinagi 搜索结果只有展示标题，Steam 商店名称也可能回退为其他语言。
        val needed = GameTitleLanguage.translations.filter { refresh || game.titles.localized[it]?.value == null }
        if (needed.isEmpty()) return emptyMap()
        return runCatchingCancellable {
            when (candidate.source) {
                AppSettingsStore.COVER_SOURCE_HIKARINAGI -> {
                    val token = HikarinagiAuthService.getValidAccessToken(context) ?: return@runCatchingCancellable emptyMap()
                    HikarinagiCoverSource.workDetail(token, candidate.id)?.let(LocalizedTitleResolver::hikari).orEmpty()
                }
                AppSettingsStore.COVER_SOURCE_STEAM -> SteamCoverSource.selectedTitles(
                    candidate, listOfNotNull(game.titles.language ?: AppSettingsStore.effectiveTitleLanguage(context)), needed,
                )
                else -> emptyMap()
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * 绑定候选落到库行上的绑定字段合并（以库行为基准）：仅候选来源自身 id 无条件更新，
     * 跨来源关联 ref（如 NextMoe 附带的 vndbId）只在本地尚未手工绑定时补缺，不静默覆写既有绑定。
     */
    private fun ScanGame.mergeCoverBind(candidate: CoverSearchCandidate): ScanGame = copy(
        vndbId = resolveBoundIdOnCoverBind(candidate.source, AppSettingsStore.COVER_SOURCE_VNDB, vndbId, candidate.vndbId),
        bangumiId = resolveBoundIdOnCoverBind(candidate.source, AppSettingsStore.COVER_SOURCE_BANGUMI, bangumiId, candidate.bangumiId),
        hikarinagiId = resolveBoundIdOnCoverBind(candidate.source, AppSettingsStore.COVER_SOURCE_HIKARINAGI, hikarinagiId, candidate.hikarinagiId),
        nextmoeId = resolveBoundIdOnCoverBind(candidate.source, AppSettingsStore.COVER_SOURCE_NEXTMOE, nextmoeId, candidate.nextmoeId),
        metadataTitle = candidate.metadataTitle?.takeIf { title -> title.isNotBlank() } ?: metadataTitle,
    )

    private fun scrapeWithSource(
        context: Context,
        game: ScanGame,
        source: String,
        download: Boolean,
        names: TitleCollection?,
        requestedLanguages: List<GameTitleLanguage>,
        lookupTitles: Boolean,
    ): ScanGame? {
        fun collect(hits: List<CoverSearchCandidate>): CoverSearchCandidate? {
            val match = LocalizedTitleResolver.match(game, hits) ?: return null
            names?.add(source, match.names)
            return match
        }
        return when (source) {
            AppSettingsStore.COVER_SOURCE_BANGUMI -> BangumiCoverService.fetchBestCover(context, game, download) { collect(it) }
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> {
                val candidates = NextMoeCoverService.batchCandidates(context, game)
                val exact = collect(candidates)
                if (download) NextMoeCoverService.fetchBestCover(context, game, exact?.let(::listOf) ?: candidates) else null
            }
            AppSettingsStore.COVER_SOURCE_VNDB -> {
                val hits = searchWithSource(context, source, game.title, 5, game.vndbId)
                val hit = collect(hits) ?: hits.firstOrNull() ?: return null
                if (!download || hit.coverUrl.isBlank()) return null
                val uri = CoverImageCache.downloadForBinding(context, hit.downloadUrl ?: hit.coverUrl, game.uri, source)
                    ?: return null
                game.copy(coverUri = uri, coverSource = source, vndbId = hit.id, metadataTitle = hit.metadataTitle)
            }
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> HikarinagiCoverSource.fetchBestCover(context, game, download, names.takeIf { lookupTitles })
            AppSettingsStore.COVER_SOURCE_STEAM -> SteamCoverSource.fetchBestCover(
                context, game, download, names, requestedLanguages, lookupTitles,
            )
            else -> null
        }
    }

    private fun searchWithSource(
        context: Context,
        source: String,
        keyword: String,
        limit: Int,
        vndbId: String? = null,
        requireCover: Boolean = true,
    ): List<CoverSearchCandidate> =
        when (source) {
            AppSettingsStore.COVER_SOURCE_HIKARINAGI -> HikarinagiCoverSource.searchCandidates(context, keyword, limit, requireCover)
            // 条目绑定搜索（requireCover=false）下 Bangumi 不丢弃无封面条目：绑定只消费
            // 条目 id 与标题（与 Hikarinagi 分支的 requireCover 透传一致）
            AppSettingsStore.COVER_SOURCE_BANGUMI -> BangumiCoverService.searchCandidates(keyword, limit, requireCover, context)
            AppSettingsStore.COVER_SOURCE_STEAM -> SteamCoverSource.searchCandidates(keyword, limit)
            AppSettingsStore.COVER_SOURCE_VNDB -> VndbCoverService.searchCandidates(context, keyword, limit, vndbId).map {
                CoverSearchCandidate(
                    source = AppSettingsStore.COVER_SOURCE_VNDB,
                    id = it.id,
                    title = it.title.ifBlank { it.originalTitle },
                    subtitle = it.originalTitle,
                    detail = detailText("VNDB", it.id, it.released, it.developer),
                    // 预览固定缩略图，落库按大图开关取原图（downloadUrl）
                    coverUrl = it.thumbnailUrl.ifBlank { it.coverUrl },
                    downloadUrl = it.coverUrl.takeIf { url -> url.isNotBlank() },
                    vndbId = it.id.takeIf { id -> id.isNotBlank() },
                    metadataTitle = it.title.ifBlank { it.originalTitle }.trim().ifBlank { null },
                    names = it.names,
                )
            }
            AppSettingsStore.COVER_SOURCE_NEXTMOE -> NextMoeCoverService.searchCandidates(keyword, vndbId, limit, context)
            else -> emptyList()
        }

    internal fun hikarinagiTokenFailureToCoverError(
        result: HikarinagiAccessTokenResult,
        needsReauth: Boolean,
    ): CoverErrorCode = when (result) {
        is HikarinagiAccessTokenResult.Success ->
            error("Success has no CoverErrorCode")
        HikarinagiAccessTokenResult.ConfigMissing -> CoverErrorCode.HIKARINAGI_AUTH_EXPIRED
        HikarinagiAccessTokenResult.RefreshFailed ->
            if (needsReauth) CoverErrorCode.HIKARINAGI_AUTH_EXPIRED else CoverErrorCode.HIKARINAGI_NETWORK
    }
}

private object HikarinagiCoverSource {
    private const val SEARCH_URL = "https://api.hikarinagi.org/v3/search"
    private const val IMAGE_BASE_URL = "https://imagesp.yurari.moe/"

    fun workDetail(token: String, id: String): JSONObject? {
        if (id.isEmpty() || !id.all(Char::isDigit)) return null
        return httpJson("https://api.hikarinagi.org/v3/galgames/$id", headers = mapOf("Authorization" to "Bearer $token"))
            ?.optJSONObject("data")?.takeIf { it.optNonBlankString("id") == id }
    }

    fun fetchBestCover(context: Context, game: ScanGame, download: Boolean, names: TitleCollection?): ScanGame? {
        val token = HikarinagiAuthService.getValidAccessToken(context) ?: return null
        val query = cleanTitle(game.title)
        val bound = game.hikarinagiId?.takeIf { it.isNotBlank() }
        val hits = if ((download || bound == null) && query.isNotBlank()) {
            searchRawCandidates(context, token, query, 5, requireCover = false)
        } else emptyList()
        val id = bound ?: hits.singleOrNull { it.title.equals(query, ignoreCase = true) }?.id
            ?: hits.singleOrNull()?.id
        if (names != null && id != null) {
            val detail = runCatchingCancellable { workDetail(token, id) }.getOrNull()
            if (detail != null) {
                val values = LocalizedTitleResolver.hikari(detail)
                if (id == bound || values.values.any { it.equals(query, true) } ||
                    detail.optNonBlankString("origin_title").equals(query, true)
                ) names.add(AppSettingsStore.COVER_SOURCE_HIKARINAGI, values)
            }
        }
        if (!download) return null
        // 已确认作品时，另一作品的高分封面不能成为该绑定的封面。
        val candidate = hits.filter { it.coverUrl.isNotBlank() && (id == null || it.id == id) }.maxByOrNull { it.score } ?: return null

        val cover = CoverImageCache.downloadForBinding(
            context,
            candidate.coverUrl,
            game.uri,
            source = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
        )
            ?: return null
        return game.copy(
            coverUri = cover,
            coverSource = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
            // 已有绑定优先：搜索首条命中可能与手工绑定不是同一条目，覆盖会让状态写入打到错误条目
            hikarinagiId = game.hikarinagiId?.takeIf { it.isNotBlank() } ?: candidate.id.takeIf { it.isNotBlank() },
            metadataTitle = game.metadataTitle?.takeIf { it.isNotBlank() }
                ?: candidate.title.trim().ifBlank { null },
        )
    }

    fun searchCandidates(
        context: Context,
        keyword: String,
        limit: Int,
        requireCover: Boolean = true,
    ): List<CoverSearchCandidate> {
        if (!HikarinagiAuthStore.getStatus(context).authorized) {
            throw CoverSearchException(CoverErrorCode.HIKARINAGI_AUTH_MISSING)
        }
        val token = when (val tokenResult = HikarinagiAuthService.getValidAccessTokenResult(context)) {
            is HikarinagiAccessTokenResult.Success -> tokenResult.accessToken
            else -> throw CoverSearchException(
                CoverScraperService.hikarinagiTokenFailureToCoverError(
                    tokenResult,
                    needsReauth = HikarinagiAuthStore.getStatus(context).needsReauth,
                ),
            )
        }
        val query = cleanTitle(keyword)
        if (query.isBlank()) return emptyList()
        return searchRawCandidates(context, token, query, limit, requireCover = requireCover).map {
            CoverSearchCandidate(
                source = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
                id = it.id,
                title = it.title,
                subtitle = firstNonEmpty(it.developer, it.subtitle),
                // 票数由 UI 依据 score 渲染（见 CoverCandidateOverlay），core 不组装本地化文案
                detail = detailText("Hikarinagi", it.id, it.subtitle, it.developer),
                score = it.score,
                coverUrl = it.coverUrl,
                hikarinagiId = it.id.takeIf { id -> id.isNotBlank() },
                metadataTitle = it.title.trim().ifBlank { null },
            )
        }
    }

    private fun searchRawCandidates(
        context: Context,
        token: String,
        query: String,
        limit: Int,
        requireCover: Boolean,
    ): List<CoverCandidate> {
        val url = "$SEARCH_URL?q=${query.urlEncode()}&types=galgame&page=1&page_size=${limit.coerceIn(1, 10)}"
        val result = httpJsonResult(url, headers = mapOf("Authorization" to "Bearer $token"))
        if (result.status == 401) {
            // 令牌失效与权限缺失分位：401 = 令牌被服务端明确拒绝，属令牌失效语义，在发起请求时
            // 所持令牌尚未被并发刷新/重登替换的前提下置位 needsReauth；权限缺失（403）不在
            // 搜索路径置位，与游玩状态读路径的独立 permission_error 位互不影响
            HikarinagiAuthStore.markNeedsReauthIfAccessTokenMatches(context, token, HikarinagiAuthError.EXPIRED.name)
            throw CoverSearchException(CoverErrorCode.HIKARINAGI_AUTH_EXPIRED)
        }
        if (result.status == 429) {
            throw CoverSearchException(CoverErrorCode.HIKARINAGI_RETRY)
        }
        val json = result.json?.takeIf { result.status in 200..299 }
            ?: throw CoverSearchException(CoverErrorCode.HIKARINAGI_NETWORK)
        if (!json.optBoolean("success", false)) throw CoverSearchException(CoverErrorCode.HIKARINAGI_RETRY)
        val items = json.optJSONObject("data")?.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).asSequence()
            .mapNotNull { items.optJSONObject(it) }
            .filter { it.optNonBlankString("type") == "galgame" }
            .mapNotNull { item ->
                val id = item.optNonBlankString("id").orEmpty()
                if (id.isBlank()) return@mapNotNull null
                val cover = item.optJSONObject("cover")
                val coverUrl = cover?.let { resolveHikarinagiImageUrl(it.optNonBlankString("url").orEmpty()) }.orEmpty()
                if (requireCover && coverUrl.isBlank()) return@mapNotNull null
                val subtitle = item.optNonBlankString("subtitle").orEmpty()
                val developer = item.optNonBlankString("developer").orEmpty()
                CoverCandidate(
                    id = id,
                    title = firstNonEmpty(item.optNonBlankString("title").orEmpty(), subtitle),
                    subtitle = subtitle,
                    developer = developer,
                    coverUrl = coverUrl,
                    score = cover?.optInt("votes", 0) ?: 0,
                )
            }
            .toList()
    }

    private fun resolveHikarinagiImageUrl(raw: String): String {
        val value = raw.trim()
        if (value.isBlank() || value.equals("null", ignoreCase = true)) return ""
        val parsed = runCatching { Uri.parse(value) }.getOrNull() ?: return ""
        if (parsed.isAbsolute) return parsed.toString()
        return Uri.parse(IMAGE_BASE_URL).buildUpon().appendEncodedPath(value.trimStart('/')).build().toString()
    }
}

private object SteamCoverSource {
    private const val SEARCH_URL = "https://store.steampowered.com/api/storesearch/"
    private const val DETAILS_URL = "https://store.steampowered.com/api/appdetails"

    private fun storeLanguage(target: GameTitleLanguage?) = when (target) {
        GameTitleLanguage.ENGLISH -> "english"
        GameTitleLanguage.SIMPLIFIED -> "schinese"
        GameTitleLanguage.TRADITIONAL -> "tchinese"
        else -> null
    }

    private fun details(appId: Int, language: String): JSONObject? =
        httpJson("$DETAILS_URL?appids=$appId&l=$language&cc=CN")?.optJSONObject(appId.toString())?.optJSONObject("data")

    /** 手选和自动匹配均按同一 appId 查日文原文，商店搜索结果可能已本地化。 */
    fun selectedTitles(
        candidate: CoverSearchCandidate,
        requestedLanguages: List<GameTitleLanguage>,
        needed: List<GameTitleLanguage>,
        simplifiedSearch: Boolean = true,
        simplifiedDetails: () -> JSONObject? = { details(candidate.id.toInt(), "schinese") },
    ): TitleNames {
        val appId = candidate.id.toIntOrNull()?.takeIf { it > 0 } ?: return emptyMap()
        val targets = requestedLanguages.filter { it in needed }.mapNotNull { lang ->
            storeLanguage(lang)?.let { lang to it }
        }
        if (targets.isEmpty() && GameTitleLanguage.JAPANESE !in needed && GameTitleLanguage.SIMPLIFIED !in needed) {
            return emptyMap()
        }
        val original = details(appId, "japanese")?.optNonBlankString("name") ?: return emptyMap()
        val verified = LocalizedTitleResolver.steam(original, GameTitleLanguage.JAPANESE, null)
        // 无法确认日文原名时，其他语言也无法通过对照校验，无需继续请求商店详情。
        if (verified.isEmpty()) return emptyMap()
        return buildMap {
            putAll(verified)
            if (simplifiedSearch) putAll(LocalizedTitleResolver.steam(candidate.title, GameTitleLanguage.SIMPLIFIED, original))
            for ((target, language) in targets) {
                if (target in this) continue
                val name = runCatchingCancellable {
                    val data = if (language == "schinese") simplifiedDetails() else details(appId, language)
                    data?.optNonBlankString("name")
                }.getOrNull()
                if (name != null) putAll(LocalizedTitleResolver.steam(name, target, original))
            }
        }
    }

    fun fetchBestCover(
        context: Context, game: ScanGame, download: Boolean, names: TitleCollection?,
        requestedLanguages: List<GameTitleLanguage>, lookupTitles: Boolean,
    ): ScanGame? {
        val query = cleanTitle(game.title)
        if (query.isBlank()) return null
        val hasSteamTitle = game.titles.localized.values.any { it.source == AppSettingsStore.COVER_SOURCE_STEAM }
        // 关闭名称获取后只搜索一次。已知本地名是 Steam 日文名时直接查询对应商店。
        val japanese = game.titles.localized[GameTitleLanguage.JAPANESE]
        val searchJapanese = names == null && japanese?.source == AppSettingsStore.COVER_SOURCE_STEAM &&
            japanese.scraped?.let(LocalizedTitleResolver::matchKey) == LocalizedTitleResolver.matchKey(query)
        val primary = runCatchingCancellable { searchCandidates(query, 3, if (searchJapanese) "japanese" else "schinese") }
        val candidates = primary.getOrDefault(emptyList())
        val firstMatch = LocalizedTitleResolver.match(game, candidates)
        val match = firstMatch ?: if (names != null && (lookupTitles || hasSteamTitle)) runCatchingCancellable {
            LocalizedTitleResolver.match(game, searchCandidates(query, 3, "japanese"))
        }.getOrNull() else null
        if (match == null) primary.exceptionOrNull()?.let { throw it }
        val simplifiedDetails by lazy {
            match?.id?.toIntOrNull()?.let { details(it, "schinese") }
        }
        if (lookupTitles && names != null && match != null) {
            val titles = runCatchingCancellable {
                selectedTitles(match, requestedLanguages, GameTitleLanguage.translations.filter(names::needs),
                    simplifiedSearch = firstMatch != null) { simplifiedDetails }
            }.getOrDefault(emptyMap())
            names.add(AppSettingsStore.COVER_SOURCE_STEAM, titles)
        }
        if (!download) return null
        // 仅取封面时按匹配优先逐项尝试备用图；已匹配译名时只使用同一 appId 的图片。
        val covers = when {
            hasSteamTitle -> listOfNotNull(match)
            match == null -> candidates
            lookupTitles -> listOf(match)
            else -> listOf(match) + candidates.filterNot { it.id == match.id }
        }
        for (candidate in covers) {
            val appId = candidate.id.toIntOrNull() ?: continue
            val cover = CoverImageCache.downloadForBinding(context, candidate.coverUrl, game.uri, AppSettingsStore.COVER_SOURCE_STEAM)
                ?: runCatchingCancellable {
                    if (candidate.id == match?.id) downloadHeader(context, game, simplifiedDetails)
                    else downloadSteamHeader(context, game, appId)
                }.getOrNull()
            if (cover != null) {
                return game.copy(
                    coverUri = cover,
                    coverSource = AppSettingsStore.COVER_SOURCE_STEAM,
                )
            }
        }
        return null
    }

    fun searchCandidates(keyword: String, limit: Int, language: String = "schinese"): List<CoverSearchCandidate> {
        val query = cleanTitle(keyword)
        if (query.isBlank()) return emptyList()
        val search = httpJson("$SEARCH_URL?term=${query.urlEncode()}&l=$language&cc=CN")
            ?: throw CoverSearchException(CoverErrorCode.STEAM_NETWORK)
        val items = search.optJSONArray("items") ?: return emptyList()
        return (0 until minOf(items.length(), limit.coerceIn(1, 10))).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val appId = item.optInt("id", 0)
            if (appId <= 0) return@mapNotNull null
            CoverSearchCandidate(
                source = AppSettingsStore.COVER_SOURCE_STEAM,
                id = appId.toString(),
                title = item.optNonBlankString("name").orEmpty(),
                subtitle = "",
                detail = detailText("Steam", appId.toString()),
                coverUrl = "https://cdn.akamai.steamstatic.com/steam/apps/$appId/library_600x900.jpg",
            )
        }
    }

    fun downloadSteamHeader(context: Context, game: ScanGame, appId: Int): String? {
        return downloadHeader(context, game, details(appId, "schinese"))
    }

    private fun downloadHeader(context: Context, game: ScanGame, data: JSONObject?): String? {
        val header = data?.optNonBlankString("header_image").orEmpty()
        if (header.isBlank()) return null
        return CoverImageCache.downloadForBinding(context, header, game.uri, AppSettingsStore.COVER_SOURCE_STEAM)
    }
}

/** 独占文件名只能隔离图片创建，其他已排队的资料写入仍可能持有它。读库失败时保留文件。 */
internal fun discardUncommittedCover(context: Context, cover: String?, previous: String?) {
    if (cover.isNullOrBlank() || cover == previous) return
    runCatchingCancellable {
        GameLibraryFacade.evictUnusedCover(context, cover) {
            CoverImageCache.deleteCachedCover(context, cover, exceptUri = previous)
        }
    }
}

private data class CoverCandidate(
    val id: String,
    val title: String,
    val subtitle: String,
    val developer: String,
    val coverUrl: String,
    val score: Int,
)

/** 协程内 runCatching：透传取消信号，避免取消被当作来源/IO 失败吞掉（m9 同类修复）。 */
private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        Result.failure(t)
    }

private const val TAG = "CoverScraper"

private fun Throwable.toCoverErrorCode(): CoverErrorCode =
    (this as? CoverSearchException)?.error ?: CoverErrorCode.UNKNOWN

/**
 * 批量刮削对单个游戏的分支判定（纯函数，JVM 可测）：仅「只补缺失」且本地已有封面时保留本地封面，
 * 其余情况都先走在线来源；图标兜底只能排在在线来源之后。
 */
internal fun keepsLocalCover(onlyMissing: Boolean, localCoverUri: String?): Boolean =
    onlyMissing && !localCoverUri.isNullOrBlank()

/** 手动绑定封面时的单字段合并判定：当前候选来源自身无条件更新（非空优先），跨来源关联仅补缺。 */
private fun resolveBoundIdOnCoverBind(
    candidateSource: String,
    targetSource: String,
    existingId: String?,
    candidateId: String?,
): String? {
    val cleanExisting = existingId?.takeIf { it.isNotBlank() }
    val cleanCandidate = candidateId?.takeIf { it.isNotBlank() }
    return if (candidateSource == targetSource) {
        cleanCandidate ?: cleanExisting
    } else {
        cleanExisting ?: cleanCandidate
    }
}

/** 批量刮削单游戏结果（纯函数，JVM 可测）：已有绑定优先，仅在为空时以刮削命中填充。 */
internal fun ScanGame.asCoverOnlyUpdateFrom(base: ScanGame): ScanGame =
    base.copy(
        coverUri = coverUri,
        coverSource = coverSource,
        // 已有绑定优先：刮削命中可能与手工绑定不是同一条目，覆盖会让状态写入打到错误条目
        vndbId = base.vndbId?.takeIf { it.isNotBlank() } ?: vndbId?.takeIf { it.isNotBlank() },
        bangumiId = base.bangumiId?.takeIf { it.isNotBlank() } ?: bangumiId?.takeIf { it.isNotBlank() },
        hikarinagiId = base.hikarinagiId?.takeIf { it.isNotBlank() } ?: hikarinagiId?.takeIf { it.isNotBlank() },
        nextmoeId = base.nextmoeId?.takeIf { it.isNotBlank() } ?: nextmoeId?.takeIf { it.isNotBlank() },
        metadataTitle = base.metadataTitle?.takeIf { it.isNotBlank() }
            ?: metadataTitle?.takeIf { it.isNotBlank() },
    )
