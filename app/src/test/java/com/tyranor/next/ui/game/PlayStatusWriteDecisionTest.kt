package com.tyranor.next.ui.game

import com.tyranor.next.core.auth.BangumiAuthService
import com.tyranor.next.core.auth.BangumiAuthStore
import com.tyranor.next.core.auth.HikarinagiAuthService
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.auth.NextMoeAuthError
import com.tyranor.next.core.auth.NextMoeAuthService
import com.tyranor.next.core.auth.NextMoeAuthStore
import com.tyranor.next.core.auth.VndbAuthStore
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.status.BangumiCollectTypes
import com.tyranor.next.core.status.HikarinagiStatuses
import com.tyranor.next.core.status.NextMoeWorkStates
import com.tyranor.next.core.status.PlayStatusError
import com.tyranor.next.core.status.PlayStatusException
import com.tyranor.next.core.status.PlayStatusService
import com.tyranor.next.core.status.VndbLabels
import com.tyranor.next.testing.AuthAndCoverTestStubsRule
import com.tyranor.next.testing.InMemoryPreferencesContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * 游玩状态写后 UI 决策回归：
 * 1. 同账号刷新令牌仅递增 credentialEpoch，不改变 sessionEpoch —— Bangumi / Hikarinagi 写入成功后
 *    仍应应用乐观结果并关闭选择弹窗；
 * 2. Hikarinagi 写入期间若发生后台刷新（可能伴随中间回读返回旧状态），写后应额外触发确认回读；
 * 3. 若发生显式重登、登出或换绑（sessionEpoch / boundId 变化），写入结果不得污染新状态。
 */
class PlayStatusWriteDecisionTest {

    @get:Rule
    val stubsRule = AuthAndCoverTestStubsRule(installInMemoryCipher = true)

    private lateinit var context: InMemoryPreferencesContext

    private val baseGame = ScanGame(
        title = "Demo",
        uri = "content://games/demo",
        engine = EngineType.KIRIKIRI,
        launchTarget = "/games/demo",
        bangumiId = "4154",
        hikarinagiId = "hkn-1",
    )

    @Before
    fun setUp() {
        context = InMemoryPreferencesContext()
    }

    @Test
    fun bangumiSameSessionRefreshKeepsSessionEpochAndAppliesWriteResult() {
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_a1", "bgm_r1", 100L))
        val (refreshToken, startCredEpoch) = BangumiAuthStore.readRefreshSnapshot(context)
        val startSessionEpoch = BangumiAuthStore.sessionEpoch.value

        // 模拟写入在途期间 Bangumi 同账号刷新令牌：credentialEpoch 递增，sessionEpoch 保持不变
        assertTrue(
            BangumiAuthStore.saveTokensIfMatching(
                context,
                startCredEpoch,
                refreshToken,
                "bgm_a2",
                "bgm_r2",
                999_999L,
            ),
        )
        assertTrue(BangumiAuthStore.credentialEpoch.value > startCredEpoch)
        assertEquals(startSessionEpoch, BangumiAuthStore.sessionEpoch.value)

        val decision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_BANGUMI,
            targetUri = baseGame.uri,
            boundId = "4154",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame,
        )
        assertTrue(decision.applyOptimisticResult)
        assertFalse(decision.triggerHikarinagiReread)

        // 若期间完成了显式重新登录或登出（sessionEpoch 变更），必须拒绝提交旧写入结果
        BangumiAuthStore.clear(context)
        assertTrue(BangumiAuthStore.sessionEpoch.value > startSessionEpoch)
        val superseded = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_BANGUMI,
            targetUri = baseGame.uri,
            boundId = "4154",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame,
        )
        assertFalse(superseded.applyOptimisticResult)
    }

    @Test
    fun bangumiSameSessionTokenRotationRequestsConfirmationReread() {
        // Bangumi 读回接入后与 Hikarinagi/NextMoe 同构：写入在途期间发生同账号令牌刷新
        // （credentialEpoch 递增、sessionEpoch 不变）→ 提交乐观结果并追加一次写后确认回读，
        // 覆盖在途旧读；换号/解绑则既不提交也不触发回读
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_a1", "bgm_r1", 100L))
        val (refreshToken, startCredEpoch) = BangumiAuthStore.readRefreshSnapshot(context)
        val startSessionEpoch = BangumiAuthStore.sessionEpoch.value
        assertTrue(
            BangumiAuthStore.saveTokensIfMatching(
                context,
                startCredEpoch,
                refreshToken,
                "bgm_a2",
                "bgm_r2",
                999_999L,
            ),
        )
        val decision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_BANGUMI,
            targetUri = baseGame.uri,
            boundId = "4154",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame,
        )
        assertTrue(decision.applyOptimisticResult)
        assertTrue(decision.triggerBangumiReread)

        val unboundDecision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_BANGUMI,
            targetUri = baseGame.uri,
            boundId = "4154",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame.copy(bangumiId = null),
        )
        assertFalse(unboundDecision.applyOptimisticResult)
        assertFalse(unboundDecision.triggerBangumiReread)
    }

    @Test
    fun hikarinagiRefreshFollowedByStaleReadAllowsWriteUpdateAndRequestsConfirmationReread() {
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hika_a1", "hika_r1", 100L))
        val (refreshToken, startCredEpoch) = HikarinagiAuthStore.readRefreshSnapshot(context)
        val startSessionEpoch = HikarinagiAuthStore.sessionEpoch.value

        // 步骤 1：写入期间 Hikarinagi 令牌刷新（credentialEpoch 递增、sessionEpoch 不变），
        // 可触发一次回读先返回旧状态
        assertTrue(
            HikarinagiAuthStore.saveTokensIfMatching(
                context,
                startCredEpoch,
                refreshToken,
                "hika_a2",
                "hika_r2",
                999_999L,
            ),
        )
        assertTrue(HikarinagiAuthStore.credentialEpoch.value > startCredEpoch)
        assertEquals(startSessionEpoch, HikarinagiAuthStore.sessionEpoch.value)

        // 步骤 2：写入完成后判定——同一会话下仍提交刚写入的状态，并触发写后确认回读覆盖在途旧读
        val decision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
            targetUri = baseGame.uri,
            boundId = "hkn-1",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame,
        )
        assertTrue(decision.applyOptimisticResult)
        assertTrue(decision.triggerHikarinagiReread)

        // 步骤 3：若期间已切换账号或解绑，既不提交乐观结果也不触发多余回读
        val unboundDecision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
            targetUri = baseGame.uri,
            boundId = "hkn-1",
            sourceSessionEpoch = startSessionEpoch,
            sourceCredentialEpoch = startCredEpoch,
            latestGame = baseGame.copy(hikarinagiId = null),
        )
        assertFalse(unboundDecision.applyOptimisticResult)
        assertFalse(unboundDecision.triggerHikarinagiReread)
    }

    @Test
    fun writeBangumiHikarinagiAndVndbRejectSupersededSessionEpochBeforeHttp() {
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_a1", "bgm_r1", 3600L))
        val bgmEpoch = BangumiAuthStore.sessionEpoch.value
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_a2", "bgm_r2", 3600L))
        val bgmEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeBangumiStatus(
                context,
                "4154",
                BangumiCollectTypes.DONE,
                expectedSessionEpoch = bgmEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, bgmEx.error)

        assertTrue(HikarinagiAuthStore.saveTokens(context, "hika_a1", "hika_r1", 3600L))
        val hikaEpoch = HikarinagiAuthStore.sessionEpoch.value
        HikarinagiAuthStore.clear(context)
        val hikaEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeHikarinagiStatus(
                context,
                "hkn-1",
                HikarinagiStatuses.GOING,
                expectedSessionEpoch = hikaEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, hikaEx.error)

        assertTrue(VndbAuthStore.saveToken(context, "vndb_t1", "u1", "user1", listOf("listwrite")))
        val vndbEpoch = VndbAuthStore.sessionEpoch.value
        assertTrue(VndbAuthStore.saveToken(context, "vndb_t2", "u2", "user2", listOf("listwrite")))
        val vndbEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeVndbStatus(
                context,
                "v17",
                VndbLabels.PLAYING,
                expectedSessionEpoch = vndbEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, vndbEx.error)
    }

    @Test
    fun writeBangumiAndHikarinagiRejectMidRefreshAccountSwitch() {
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_old_a", "bgm_old_r", 1L))
        val bgmStartEpoch = BangumiAuthStore.sessionEpoch.value
        BangumiAuthService.testClientCredentials = "cid" to "csecret"
        BangumiAuthService.testRefreshHttpRoundTrip = { _, _ ->
            // 模拟刷新往返期间用户完成新账号登录，sessionEpoch 递增
            BangumiAuthStore.saveTokens(context, "bgm_new_a", "bgm_new_r", 3600L)
            200 to """{"access_token":"stale_refreshed","refresh_token":"stale_r2","expires_in":3600}"""
        }
        val bgmEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeBangumiStatus(
                context,
                "4154",
                BangumiCollectTypes.DONE,
                expectedSessionEpoch = bgmStartEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, bgmEx.error)

        assertTrue(HikarinagiAuthStore.saveTokens(context, "hika_old_a", "hika_old_r", 1L))
        val hikaStartEpoch = HikarinagiAuthStore.sessionEpoch.value
        HikarinagiAuthService.testClientId = "cid"
        HikarinagiAuthService.testRefreshHttpRoundTrip = { _, _ ->
            HikarinagiAuthStore.saveTokens(context, "hika_new_a", "hika_new_r", 3600L)
            200 to """{"access_token":"stale_refreshed","refresh_token":"stale_r2","expires_in":3600}"""
        }
        val hikaEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeHikarinagiStatus(
                context,
                "hkn-1",
                HikarinagiStatuses.GOING,
                expectedSessionEpoch = hikaStartEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, hikaEx.error)
    }

    @Test
    fun readAccessTokenIfSessionMatchesAllowsSameSessionRefreshAndRejectsAccountSwitch() {
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_a1", "bgm_r1", 100L))
        val (bgmRefresh, bgmCredEpoch) = BangumiAuthStore.readRefreshSnapshot(context)
        val bgmSession = BangumiAuthStore.sessionEpoch.value
        assertTrue(
            BangumiAuthStore.saveTokensIfMatching(
                context,
                bgmCredEpoch,
                bgmRefresh,
                "bgm_a2",
                "bgm_r2",
                3600L,
            ),
        )
        assertEquals("bgm_a2", BangumiAuthStore.readAccessTokenIfSessionMatches(context, bgmSession))
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_other", "bgm_r3", 3600L))
        assertNull(BangumiAuthStore.readAccessTokenIfSessionMatches(context, bgmSession))

        assertTrue(HikarinagiAuthStore.saveTokens(context, "hika_a1", "hika_r1", 100L))
        val (hikaRefresh, hikaCredEpoch) = HikarinagiAuthStore.readRefreshSnapshot(context)
        val hikaSession = HikarinagiAuthStore.sessionEpoch.value
        assertTrue(
            HikarinagiAuthStore.saveTokensIfMatching(
                context,
                hikaCredEpoch,
                hikaRefresh,
                "hika_a2",
                "hika_r2",
                3600L,
            ),
        )
        assertEquals("hika_a2", HikarinagiAuthStore.readAccessTokenIfSessionMatches(context, hikaSession))
        HikarinagiAuthStore.clear(context)
        assertNull(HikarinagiAuthStore.readAccessTokenIfSessionMatches(context, hikaSession))

        assertTrue(VndbAuthStore.saveToken(context, "vndb_t1", "u1", "user1", listOf("listwrite")))
        val vndbSession = VndbAuthStore.sessionEpoch.value
        assertEquals("vndb_t1", VndbAuthStore.readTokenIfSessionMatches(context, vndbSession))
        VndbAuthStore.clear(context)
        assertNull(VndbAuthStore.readTokenIfSessionMatches(context, vndbSession))

        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_a1", "nm_r1", 100L))
        val (nmRefresh, nmCredEpoch) = NextMoeAuthStore.readRefreshSnapshot(context)
        val nmSession = NextMoeAuthStore.sessionEpoch.value
        assertTrue(
            NextMoeAuthStore.saveTokensIfMatching(
                context,
                nmCredEpoch,
                nmRefresh,
                "nm_a2",
                "nm_r2",
                3600L,
            ),
        )
        assertEquals("nm_a2", NextMoeAuthStore.readAccessTokenIfSessionMatches(context, nmSession))
        val decision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            targetUri = baseGame.uri,
            boundId = "207379",
            sourceSessionEpoch = nmSession,
            sourceCredentialEpoch = nmCredEpoch,
            latestGame = baseGame.copy(nextmoeId = "207379"),
        )
        assertTrue(decision.applyOptimisticResult)
        assertTrue(decision.triggerNextMoeReread)

        NextMoeAuthStore.clear(context)
        assertNull(NextMoeAuthStore.readAccessTokenIfSessionMatches(context, nmSession))
        val staleDecision = evaluatePlayStatusWriteDecision(
            source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            targetUri = baseGame.uri,
            boundId = "207379",
            sourceSessionEpoch = nmSession,
            sourceCredentialEpoch = nmCredEpoch,
            latestGame = baseGame.copy(nextmoeId = "207379"),
        )
        assertFalse(staleDecision.applyOptimisticResult)
        assertFalse(staleDecision.triggerNextMoeReread)
    }

    @Test
    fun writeNextMoeStatusRejectsSupersededSessionEpochBeforeHttpAndMidRefresh() {
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_a1", "nm_r1", 3600L))
        val nmEpoch = NextMoeAuthStore.sessionEpoch.value
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_a2", "nm_r2", 3600L))
        val preHttpEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeNextMoeStatus(
                context,
                "207379",
                NextMoeWorkStates.DOING,
                expectedSessionEpoch = nmEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, preHttpEx.error)

        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_old_a", "nm_old_r", 1L))
        val startEpoch = NextMoeAuthStore.sessionEpoch.value
        NextMoeAuthService.testClientId = "nm_cid"
        NextMoeAuthService.testRefreshHttpRoundTrip = { _, _ ->
            NextMoeAuthStore.saveTokens(context, "nm_new_a", "nm_new_r", 3600L)
            200 to """{"access_token":"stale_refreshed","refresh_token":"stale_r2","expires_in":900}"""
        }
        val midRefreshEx = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeNextMoeStatus(
                context,
                "207379",
                NextMoeWorkStates.DONE,
                preservedCompletion = "main",
                expectedSessionEpoch = startEpoch,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, midRefreshEx.error)
    }

    @Test
    fun finishNextMoeStatusReadGuardsErrorClearsByAccessToken() {
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok_new", "nm_ref_new", System.currentTimeMillis() + 3_600_000L))
        NextMoeAuthStore.markNeedsReauth(context, NextMoeAuthError.EXPIRED.name)
        NextMoeAuthStore.markPermissionDenied(context, NextMoeAuthError.PERMISSION.name)

        val okJson = JSONObject()
            .put("object", "work_record")
            .put("work_state", JSONObject().put("state", NextMoeWorkStates.DOING).put("completion", "one_route"))
            .put("playtime", JSONObject().put("minutes", 180))
        val emptyJson = JSONObject()
            .put("object", "work_record")
            .put("work_state", JSONObject.NULL)
            .put("playtime", JSONObject.NULL)
        PlayStatusService.finishNextMoeStatusRead(context, "nm_tok_old", okJson)
        assertTrue(NextMoeAuthStore.getStatus(context).needsReauth)
        assertTrue(NextMoeAuthStore.getStatus(context).permissionDenied)

        PlayStatusService.finishNextMoeStatusRead(context, "nm_tok_old", emptyJson)
        assertTrue(NextMoeAuthStore.getStatus(context).needsReauth)
        assertTrue(NextMoeAuthStore.getStatus(context).permissionDenied)

        val notFound = PlayStatusService.finishNextMoeStatusRead(context, "nm_tok_new", emptyJson)
        assertFalse(notFound.exists)
        assertNull(notFound.playtimeMinutes)
        assertFalse(NextMoeAuthStore.getStatus(context).needsReauth)
        assertFalse(NextMoeAuthStore.getStatus(context).permissionDenied)

        NextMoeAuthStore.markNeedsReauth(context, NextMoeAuthError.EXPIRED.name)
        NextMoeAuthStore.markPermissionDenied(context, NextMoeAuthError.PERMISSION.name)
        val loaded = PlayStatusService.finishNextMoeStatusRead(context, "nm_tok_new", okJson)
        assertTrue(loaded.exists)
        assertEquals(NextMoeWorkStates.DOING, loaded.state)
        assertEquals("one_route", loaded.completion)
        assertEquals(180, loaded.playtimeMinutes)
        assertFalse(NextMoeAuthStore.getStatus(context).needsReauth)
        assertFalse(NextMoeAuthStore.getStatus(context).permissionDenied)
    }

    @Test
    fun playtimeInputParsingAndSubDialogReconciliationValidateBounds() {
        assertEquals(0, parsePlaytimeMinutesInput("0", 0, 60_000))
        assertEquals(720, parsePlaytimeMinutesInput(" 720 ", 0, 60_000))
        assertEquals(60_000, parsePlaytimeMinutesInput("60000", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("-50", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("12.5", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("1:30", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("１２３", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("60001", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("00123456", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("99999999999999999999", 0, 60_000))

        // 输入截断不切裂 UTF-16 代理对
        val emoji = "\uD83D\uDE00"
        val atSurrogateBoundary = "1".repeat(31) + emoji
        val clamped = clampPlaytimeInputChars(atSurrogateBoundary, 32)
        assertEquals(31, clamped.length)
        assertFalse(Character.isHighSurrogate(clamped.last()))
        assertEquals("1".repeat(32), clampPlaytimeInputChars("1".repeat(40), 32))

        // 读回未就绪时不预填本地值防闪变；Hikarinagi 优先远端、其次本地上限截断；
        // 未萌 NextMoe 跨应用聚合值仅展示不预填，仅采用本地统计或留空防误把其他应用最大值写成 Tyranor Next 上报
        assertEquals("", preferredPlaytimeInputText(readReady = false, remoteMinutes = null, localPlaytimeMinutes = 90, maxMinutes = 60_000))
        assertEquals("720", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 90, maxMinutes = 60_000, preferRemoteValue = true))
        assertEquals("90", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 90, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = null, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("90", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = 90, maxMinutes = 60_000))
        assertEquals("60000", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 75_000, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("60000", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = 75_000, maxMinutes = 60_000))
        assertEquals("", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = null, maxMinutes = 60_000))

        assertTrue(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_NEXTMOE))
        assertTrue(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_HIKARINAGI))
        assertFalse(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_BANGUMI))
        assertFalse(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_VNDB))

        val boundGame = baseGame.copy(nextmoeId = "207379", hikarinagiId = "hkn-1", bangumiId = "4154")
        assertEquals(
            AppSettingsStore.COVER_SOURCE_NEXTMOE,
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        // 二级弹窗关闭或切换来源时，三级时长弹窗同步失效
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = null,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                playtimeSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                baseGame.copy(nextmoeId = null),
                pickSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
    }

    @Test
    fun reconcilePlayStatusSubDialogSourcesDropsStalePickAndBindSourcesAfterRotation() {
        val boundGame = baseGame.copy(bangumiId = "4154", vndbId = null)
        assertEquals(
            AppSettingsStore.COVER_SOURCE_BANGUMI to AppSettingsStore.COVER_SOURCE_VNDB,
            reconcilePlayStatusSubDialogSources(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                bindSource = AppSettingsStore.COVER_SOURCE_VNDB,
            ),
        )
        // 异步解绑落库并旋转后，bangumiId 已清空 -> 状态选择子窗必须自动关闭
        // 异步绑定落库并旋转后，vndbId 已存在 -> 搜索绑定子窗必须自动关闭
        val afterMutation = baseGame.copy(bangumiId = null, vndbId = "v562")
        assertEquals(
            null to null,
            reconcilePlayStatusSubDialogSources(
                afterMutation,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                bindSource = AppSettingsStore.COVER_SOURCE_VNDB,
            ),
        )
    }

    @Test
    fun hikarinagiStatusWriteFallbackDistinguishesConfirmedEmptyFromNeverRead() {
        // 初次 GET 尚未完成或失败（livePrevious == null）：绝不能把缺失的先前结果构造成 timeToFinishConfirmed = true
        val neverRead = resolveHikarinagiStatusWriteFallback(livePrevious = null, preservedMinutes = null)
        assertNull(neverRead.timeToFinishMinutes)
        assertFalse(neverRead.timeToFinishConfirmed)

        // 先前存在读结果但并发重试失败（livePrevious == null）：保留展示分钟但确认位必须为 false
        val rereadFailed = resolveHikarinagiStatusWriteFallback(livePrevious = null, preservedMinutes = 360)
        assertEquals(360, rereadFailed.timeToFinishMinutes)
        assertFalse(rereadFailed.timeToFinishConfirmed)

        // 已确认空值（livePrevious != null 且 timeToFinishConfirmed == true, minutes == null）：保留已确认空值
        val confirmedEmpty = resolveHikarinagiStatusWriteFallback(
            livePrevious = PlayStatusService.HikarinagiStatus(
                exists = true,
                status = HikarinagiStatuses.PLAN,
                timeToFinishMinutes = null,
                timeToFinishConfirmed = true,
            ),
            preservedMinutes = null,
        )
        assertNull(confirmedEmpty.timeToFinishMinutes)
        assertTrue(confirmedEmpty.timeToFinishConfirmed)

        // 先前 GET 返回畸形时长（timeToFinishConfirmed == false）：保留未确认门禁
        val malformed = resolveHikarinagiStatusWriteFallback(
            livePrevious = PlayStatusService.HikarinagiStatus(
                exists = true,
                status = HikarinagiStatuses.GOING,
                timeToFinishMinutes = null,
                timeToFinishConfirmed = false,
            ),
            preservedMinutes = null,
        )
        assertNull(malformed.timeToFinishMinutes)
        assertFalse(malformed.timeToFinishConfirmed)

        // 歧义写/删错误仅涵盖网络/响应解析失败与未知异常，明确拒绝类错误不触发多余回读
        assertTrue(isAmbiguousPlaytimeMutationError(PlayStatusError.NEXTMOE_NETWORK))
        assertTrue(isAmbiguousPlaytimeMutationError(PlayStatusError.HIKARINAGI_NETWORK))
        assertTrue(isAmbiguousPlaytimeMutationError(PlayStatusError.UNKNOWN))
        assertFalse(isAmbiguousPlaytimeMutationError(PlayStatusError.NEXTMOE_VALIDATION_FAILED))
        assertFalse(isAmbiguousPlaytimeMutationError(PlayStatusError.NEXTMOE_RATE_LIMITED))
        assertFalse(isAmbiguousPlaytimeMutationError(PlayStatusError.HIKARINAGI_VALIDATION_FAILED))
        assertFalse(isAmbiguousPlaytimeMutationError(PlayStatusError.HIKARINAGI_TOKEN_PERMISSION))
        assertFalse(isAmbiguousPlaytimeMutationError(PlayStatusError.AUTH_SESSION_CHANGED))
    }

    @Test
    fun mergeHikarinagiStatusReadPreservesLastKnownMinutesOnlyOnUnconfirmedRead() {
        val known = PlayStatusService.HikarinagiStatus(
            exists = true,
            status = HikarinagiStatuses.COMPLETED,
            timeToFinishMinutes = 360,
            timeToFinishConfirmed = true,
        )

        // 未确认/畸形回读：保留最近已知 360 分钟并维持 timeToFinishConfirmed = false（不解锁门禁）
        val unconfirmedRead = PlayStatusService.HikarinagiStatus(
            exists = true,
            status = HikarinagiStatuses.GOING,
            timeToFinishMinutes = null,
            timeToFinishConfirmed = false,
        )
        val preserved = mergeHikarinagiStatusRead(previous = known, loaded = unconfirmedRead)
        assertEquals(HikarinagiStatuses.GOING, preserved.status)
        assertEquals(360, preserved.timeToFinishMinutes)
        assertFalse(preserved.timeToFinishConfirmed)

        // 有效回读显式清空（null/0）：正常清空分钟值并保持已确认
        val confirmedClear = PlayStatusService.HikarinagiStatus(
            exists = true,
            status = HikarinagiStatuses.COMPLETED,
            timeToFinishMinutes = null,
            timeToFinishConfirmed = true,
        )
        val cleared = mergeHikarinagiStatusRead(previous = known, loaded = confirmedClear)
        assertNull(cleared.timeToFinishMinutes)
        assertTrue(cleared.timeToFinishConfirmed)

        // 有效回读更新新时长：正常替换
        val confirmedUpdated = PlayStatusService.HikarinagiStatus(
            exists = true,
            status = HikarinagiStatuses.COMPLETED,
            timeToFinishMinutes = 540,
            timeToFinishConfirmed = true,
        )
        val updated = mergeHikarinagiStatusRead(previous = known, loaded = confirmedUpdated)
        assertEquals(540, updated.timeToFinishMinutes)
        assertTrue(updated.timeToFinishConfirmed)

        // 初次读即为畸形（无先前已知值）：保持 null 与未确认
        val firstMalformed = mergeHikarinagiStatusRead(previous = null, loaded = unconfirmedRead)
        assertNull(firstMalformed.timeToFinishMinutes)
        assertFalse(firstMalformed.timeToFinishConfirmed)
    }

    @Test
    fun applyNextMoeOptimisticPlaytimePreservesDegradedAndMalformedConfirmationFlags() {
        // 正常已确认态：沿用 playtimeConfirmed = true / playtimeMalformed = false，展示取 maxOf
        val confirmed = PlayStatusService.NextMoeStatus(
            exists = true,
            state = NextMoeWorkStates.DOING,
            completion = "one_route",
            playtimeMinutes = 300,
            playtimeMalformed = false,
            playtimeConfirmed = true,
        )
        val normalHigher = applyNextMoeOptimisticPlaytime(confirmed, writtenMinutes = 420)
        assertEquals(420, normalHigher.playtimeMinutes)
        assertFalse(normalHigher.playtimeMalformed)
        assertTrue(normalHigher.playtimeConfirmed)
        assertEquals("one_route", normalHigher.completion)

        val normalLower = applyNextMoeOptimisticPlaytime(confirmed, writtenMinutes = 120)
        assertEquals(300, normalLower.playtimeMinutes)
        assertTrue(normalLower.playtimeConfirmed)

        // 并发确认回读已降级走 work-states（playtimeConfirmed = false, playtimeMalformed = false）：
        // 乐观写入展示新分钟值，但必须保留 playtimeConfirmed = false，不得被默认值覆盖为 true
        val degradedWorkState = PlayStatusService.NextMoeStatus(
            exists = true,
            state = NextMoeWorkStates.DOING,
            completion = "main",
            playtimeMinutes = null,
            playtimeMalformed = false,
            playtimeConfirmed = false,
        )
        val afterDegraded = applyNextMoeOptimisticPlaytime(degradedWorkState, writtenMinutes = 180)
        assertEquals(180, afterDegraded.playtimeMinutes)
        assertFalse(afterDegraded.playtimeMalformed)
        assertFalse(afterDegraded.playtimeConfirmed)
        assertEquals("main", afterDegraded.completion)

        // 并发确认回读命中畸形 playtime 子块（playtimeMalformed = true, playtimeConfirmed = false）：
        // 两个标记均须保留，避免新确认回读返回前错误放行上传门控
        val malformed = PlayStatusService.NextMoeStatus(
            exists = true,
            state = NextMoeWorkStates.DOING,
            completion = null,
            playtimeMinutes = null,
            playtimeMalformed = true,
            playtimeConfirmed = false,
        )
        val afterMalformed = applyNextMoeOptimisticPlaytime(malformed, writtenMinutes = 240)
        assertEquals(240, afterMalformed.playtimeMinutes)
        assertTrue(afterMalformed.playtimeMalformed)
        assertFalse(afterMalformed.playtimeConfirmed)

        // 若并发确认回读彻底失败（liveReadFailed = true）而回退到初始快照，亦须保持 playtimeConfirmed = false
        val afterLiveFailure = applyNextMoeOptimisticPlaytime(confirmed, writtenMinutes = 420, liveReadFailed = true)
        assertEquals(420, afterLiveFailure.playtimeMinutes)
        assertFalse(afterLiveFailure.playtimeMalformed)
        assertFalse(afterLiveFailure.playtimeConfirmed)
    }
}
