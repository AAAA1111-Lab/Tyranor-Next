package com.tyranor.next.ui.game

import android.content.Context
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.R
import com.tyranor.next.core.auth.BangumiAuthStore
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.auth.NextMoeAuthStore
import com.tyranor.next.core.auth.SecureAuthStore
import com.tyranor.next.core.auth.VndbAuthStore
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.theme.TyranorNextTheme
import com.tyranor.next.ui.common.formatPlaytimeMinutesWithTotal
import com.tyranor.next.ui.cover.CredentialDialogOutcome
import com.tyranor.next.ui.cover.CredentialTokenDialog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `PlayStatusDialog` 与 `CredentialTokenDialog` 交互写流程真机 Compose UI 回归：
 * 1. 未绑定来源搜索候选并点击绑定；
 * 2. 已绑定来源回读失败展示内联报错 + 重试按钮，点击重试恢复「当前」状态标记；
 * 3. 状态写入期间禁用返回和解绑，完成后关闭选择弹窗；
 * 4. 解绑条目同步回调清空绑定 ID；
 * 5. `CredentialTokenDialog` 无效令牌服务端失败保留弹窗并内联展示错误。
 */
@RunWith(AndroidJUnit4::class)
class PlayStatusDialogUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val memoryTokens = ConcurrentHashMap<String, String>()
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        memoryTokens.clear()
        SecureAuthStore.testCipherDelegate = { field, plain ->
            if (plain != null) {
                if (plain.isEmpty()) memoryTokens.remove(field) else memoryTokens[field] = plain
                null
            } else {
                memoryTokens[field]
            }
        }
        GameLibraryFacade.skipPersistForTest = true
        PlayStatusSummaryCache.clearForTest()
        runCatching { BangumiAuthStore.clear(context) }
        runCatching { VndbAuthStore.clear(context) }
        runCatching { HikarinagiAuthStore.clear(context) }
        runCatching { NextMoeAuthStore.clear(context) }
    }

    @After
    fun tearDown() {
        try {
            runCatching { testHttpRoundTrip = null }
            runCatching { PlayStatusSummaryCache.clearForTest() }
            runCatching { BangumiAuthStore.clear(context) }
            runCatching { VndbAuthStore.clear(context) }
            runCatching { HikarinagiAuthStore.clear(context) }
            runCatching { NextMoeAuthStore.clear(context) }
            runCatching { GameLibraryFacade.seedGamesForTest(null) }
            runCatching { GameLibraryFacade.skipPersistForTest = false }
        } finally {
            SecureAuthStore.testCipherDelegate = null
            SecureAuthStore.clearKeyCacheForTest()
            memoryTokens.clear()
        }
    }

    @Test
    fun playStatusDialogCoversBindSearchRetryWriteLockAndUnbind() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()

        val baseGame = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_flow_1",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            vndbId = "v17",
        )
        GameLibraryFacade.seedGamesForTest(listOf(baseGame))
        assertTrue(VndbAuthStore.saveToken(context, "vndb_tok", "u1", "alice", listOf("listread", "listwrite")))
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_tok", "", 0L))
        BangumiAuthStore.saveUserIdentity(context, 1L, "alice")

        var currentGame by mutableStateOf(baseGame)
        val vndbReads = AtomicInteger(0)
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val dismissCount = AtomicInteger(0)

        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.bgm.tv/v0/search/subjects") && method == "POST" ->
                    HttpJsonResult(
                        200,
                        JSONObject().put(
                            "data",
                            JSONArray().put(
                                JSONObject()
                                    .put("id", 4154)
                                    .put("name", "CLANNAD")
                                    .put("name_cn", "CLANNAD")
                                    .put("type", 4)
                                    .put("date", "2004-04-28"),
                            ),
                        ),
                    )
                url.contains("api.vndb.org/kana/ulist") && method == "POST" -> {
                    if (vndbReads.getAndIncrement() == 0) {
                        HttpJsonResult(500, null)
                    } else {
                        HttpJsonResult(
                            200,
                            JSONObject().put(
                                "results",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", "v17")
                                        .put("labels", JSONArray().put(JSONObject().put("id", 1))),
                                ),
                            ),
                        )
                    }
                }
                url.contains("api.vndb.org/kana/ulist/v17") && method == "PATCH" -> {
                    writeStarted.countDown()
                    allowWriteFinish.await(15, TimeUnit.SECONDS)
                    HttpJsonResult(204, null)
                }
                else -> HttpJsonResult(404, null)
            }
        }

        try {
            composeRule.setContent {
                TyranorNextTheme {
                    PlayStatusDialog(
                        game = currentGame,
                        onDismiss = { dismissCount.incrementAndGet() },
                        onBindingUpdated = { _, updated -> currentGame = updated },
                    )
                }
            }

            val cancelText = context.getString(R.string.common_cancel)
            composeRule.onNodeWithText(cancelText).assertDoesNotExist()

            // 1) 未绑定 Bangumi：替换搜索词并绑定候选条目
            composeRule.onNodeWithText("Bangumi").performClick()
            composeRule.onNodeWithText(context.getString(R.string.game_bind_subject_title, "Bangumi")).assertIsDisplayed()
            composeRule.onNode(hasSetTextAction()).performTextReplacement("CLANNAD")
            composeRule.onNodeWithText(context.getString(R.string.game_search)).performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText("CLANNAD", substring = true))
                    .fetchSemanticsNodes().size >= 2
            }
            composeRule.onAllNodes(hasText("CLANNAD", substring = true))[1].performClick()
            composeRule.waitUntil(5_000) { currentGame.bangumiId == "4154" }

            // 2) 已绑定 VNDB：首次回读 500 展示内联报错 + 重试；点击重试后显示「当前」
            composeRule.onNodeWithText("VNDB").performClick()
            val pickerTitle = context.getString(R.string.game_play_status_pick_title, "VNDB")
            composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()
            composeRule.onNodeWithText(cancelText).assertDoesNotExist()
            val retryLabel = context.getString(R.string.common_retry)
            val errorLabel = AppLocaleController.wrap(context).getString(R.string.play_error_vndb_network)
            val unbindText = context.getString(R.string.game_play_status_unbind)
            val statusList = composeRule.onNode(hasScrollToIndexAction())
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(errorLabel)).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(errorLabel).assertIsDisplayed()
            val retry = composeRule.onNodeWithText(retryLabel).assertIsDisplayed()
            val unbind = composeRule.onNodeWithText(unbindText).assertIsDisplayed()
            val retryBounds = retry.fetchSemanticsNode().boundsInRoot
            val unbindBounds = unbind.fetchSemanticsNode().boundsInRoot
            assertTrue(retryBounds.bottom < unbindBounds.top)
            val vndbDropped = context.getString(R.string.play_status_vndb_dropped)
            statusList.performScrollToNode(hasText(vndbDropped))
            assertEquals(retryBounds, retry.fetchSemanticsNode().boundsInRoot)
            assertEquals(unbindBounds, unbind.fetchSemanticsNode().boundsInRoot)
            retry.performClick()
            val currentLabel = context.getString(R.string.game_play_status_current)
            val vndbPlaying = context.getString(R.string.play_status_vndb_playing)
            statusList.performScrollToNode(hasText(vndbPlaying))
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(currentLabel))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // 3) 写入期间确认返回和解绑均被阻止，放行后完成写入并退出选择弹窗
            val vndbFinished = context.getString(R.string.play_status_vndb_finished)
            statusList.performScrollToNode(hasText(vndbFinished))
            composeRule.onNodeWithText(vndbFinished).performClick()
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))
            unbind.assertIsNotEnabled()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            composeRule.onNodeWithText(pickerTitle).assertIsDisplayed()
        } finally {
            allowWriteFinish.countDown()
        }

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(context.getString(R.string.game_play_status_pick_title, "VNDB")))
                .fetchSemanticsNodes().isEmpty()
        }

        // 4) 直接点击底部解绑 VNDB，回调清空 vndbId
        composeRule.onNodeWithText("VNDB").performClick()
        val unbindText = context.getString(R.string.game_play_status_unbind)
        composeRule.onNodeWithText(unbindText).performClick()
        composeRule.waitUntil(5_000) { currentGame.vndbId == null }
        assertNull(currentGame.vndbId)
        assertEquals(0, dismissCount.get())
        composeRule.onNode(isDialog()).performTouchInput { click(Offset(width * 0.1f, height * 0.1f)) }
        composeRule.waitUntil(5_000) { dismissCount.get() == 1 }
    }

    @Test
    fun credentialTokenDialogShowsInlineErrorOnFailedOutcomeAndPreservesDialog() {
        val dismissCount = AtomicInteger(0)
        val confirmCalls = AtomicInteger(0)
        composeRule.setContent {
            TyranorNextTheme {
                CredentialTokenDialog(
                    titleRes = R.string.auth_vndb_token_title,
                    instructionsRes = R.string.auth_vndb_token_instructions,
                    missingRes = R.string.auth_vndb_token_missing,
                    savedRes = R.string.auth_vndb_token_saved,
                    authVersion = 1L,
                    readStoredToken = { "" },
                    hasStoredCredential = { false },
                    clearCredential = {},
                    confirmToken = { _, token ->
                        confirmCalls.incrementAndGet()
                        assertEquals("bad_tok_123", token)
                        CredentialDialogOutcome.Failed("Invalid token test error")
                    },
                    onDismiss = { dismissCount.incrementAndGet() },
                )
            }
        }
        composeRule.onNode(hasSetTextAction()).performTextInput("bad_tok_123")
        composeRule.onNodeWithText(context.getString(R.string.common_confirm)).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("Invalid token test error")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, confirmCalls.get())
        assertEquals(0, dismissCount.get())
    }

    @Test
    fun playtimeSyncDialogCoversNextMoeLocalFillValidationSubmitClearAndLoadingGate() {
        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_playtime_nextmoe",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        var readState by mutableStateOf<PlaytimeRemoteReadState>(PlaytimeRemoteReadState.Loading)
        val submitted = mutableListOf<Int>()
        val clearCalls = AtomicInteger(0)

        composeRule.setContent {
            TyranorNextTheme {
                PlaytimeSyncDialog(
                    game = game,
                    source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                    boundId = "207379",
                    sessionEpoch = 1L,
                    readState = readState,
                    localPlaytimeMinutes = 65_000,
                    writing = false,
                    canDismiss = { true },
                    onDismiss = {},
                    onSubmit = { submitted.add(it) },
                    onClearNextMoe = { clearCalls.incrementAndGet() },
                )
            }
        }

        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val clearLabel = context.getString(R.string.game_playtime_nextmoe_clear)
        val fillLocalLabel = context.getString(R.string.game_playtime_fill_local)

        // 读回未就绪时，写入禁用且不展示清除按钮
        composeRule.onNodeWithText(submitLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(clearLabel).assertDoesNotExist()

        // 读回就绪（12h = 720 分钟）：校验非法输入拦截、本地超上限截断填入、合法提交与清除
        readState = PlaytimeRemoteReadState.Ready(720)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(clearLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasSetTextAction()).performTextReplacement("60001")
        composeRule.onNodeWithText(submitLabel).performClick()
        val invalidHint = AppLocaleController.wrap(context).getString(R.string.game_playtime_input_invalid, 0, 60_000)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(invalidHint)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(submitted.isEmpty())

        composeRule.onNodeWithText(fillLocalLabel).performClick()
        composeRule.onNodeWithText(submitLabel).performClick()
        assertEquals(listOf(60_000), submitted)

        composeRule.onNodeWithText(clearLabel).performClick()
        assertEquals(1, clearCalls.get())
    }

    @Test
    fun playtimeSyncDialogCoversHikarinagiZeroClearPreviewAndSubmit() {
        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_playtime_hikarinagi",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            hikarinagiId = "hkn-42",
        )
        val submitted = mutableListOf<Int>()

        composeRule.setContent {
            TyranorNextTheme {
                PlaytimeSyncDialog(
                    game = game,
                    source = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
                    boundId = "hkn-42",
                    sessionEpoch = 1L,
                    readState = PlaytimeRemoteReadState.Ready(600),
                    localPlaytimeMinutes = 930,
                    writing = false,
                    canDismiss = { true },
                    onDismiss = {},
                    onSubmit = { submitted.add(it) },
                    onClearNextMoe = null,
                )
            }
        }

        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val zeroPreview = context.getString(R.string.game_playtime_hikarinagi_zero_preview)
        composeRule.onNodeWithText(context.getString(R.string.game_playtime_nextmoe_clear)).assertDoesNotExist()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("0")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(zeroPreview)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(submitLabel).performClick()
        assertEquals(listOf(0), submitted)
    }

    @Test
    fun playStatusDialogShowsRemotePlaytimeAndOpensEntryInsideScrollablePickList() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_playtime_entry",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        testHttpRoundTrip = { url, method, _, _ ->
            if (url.contains("api.nextmoe.dev/v2/me/work-records/207379") && method == "GET") {
                HttpJsonResult(
                    200,
                    JSONObject()
                        .put("object", "work_record")
                        .put("work_id", "207379")
                        .put("work_state", JSONObject().put("state", "doing"))
                        .put("playtime", JSONObject().put("object", "playtime").put("minutes", 720)),
                )
            } else {
                HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val nextmoeTitle = context.getString(R.string.cover_source_nextmoe)
        val nextmoePlaytimeRow = context.getString(R.string.game_playtime_row_nextmoe_title)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("12h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nextmoeTitle).performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(nextmoePlaytimeRow))
        composeRule.onNodeWithText(nextmoePlaytimeRow).assertIsDisplayed().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(context.getString(R.string.game_playtime_sync_nextmoe_title)))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun playtimeSyncDialogShowsMalformedRemotePlaytimeHint() {
        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_playtime_malformed",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        var readState by mutableStateOf<PlaytimeRemoteReadState>(PlaytimeRemoteReadState.Loading)

        composeRule.setContent {
            TyranorNextTheme {
                PlaytimeSyncDialog(
                    game = game,
                    source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                    boundId = "207379",
                    sessionEpoch = 1L,
                    readState = readState,
                    localPlaytimeMinutes = 120,
                    writing = false,
                    canDismiss = { true },
                    onDismiss = {},
                    onSubmit = {},
                    onClearNextMoe = {},
                    remotePlaytimeMalformed = true,
                )
            }
        }

        val wrapped = AppLocaleController.wrap(context)
        val malformedHint = wrapped.getString(R.string.game_playtime_remote_malformed_hint)
        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val clearLabel = context.getString(R.string.game_playtime_nextmoe_clear)
        // 未就绪时不展示异常提示
        composeRule.onNodeWithText(malformedHint).assertDoesNotExist()

        readState = PlaytimeRemoteReadState.Ready(null)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(malformedHint)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(malformedHint).assertIsDisplayed()
        // 畸形聚合回读不得放行上传，但保留本应用清除入口
        composeRule.onNodeWithText(submitLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(clearLabel).assertIsDisplayed()
    }

    @Test
    fun playStatusDialogShowsConfirmRereadFailedSubtitleWhenRereadFails() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_playtime_reread_failed",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        val readCount = AtomicInteger(0)
        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.nextmoe.dev/v2/me/work-records/207379") && method == "GET" -> {
                    if (readCount.getAndIncrement() == 0) {
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("object", "work_record")
                                .put("work_id", "207379")
                                .put("work_state", JSONObject().put("state", "doing"))
                                .put("playtime", JSONObject().put("object", "playtime").put("minutes", 720)),
                        )
                    } else {
                        HttpJsonResult(500, null)
                    }
                }
                url.contains("api.nextmoe.dev/v2/me/playtimes/207379") && method == "DELETE" ->
                    HttpJsonResult(204, null)
                else -> HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val nextmoeTitle = context.getString(R.string.cover_source_nextmoe)
        val nextmoePlaytimeRow = context.getString(R.string.game_playtime_row_nextmoe_title)
        val clearLabel = context.getString(R.string.game_playtime_nextmoe_clear)
        val lockedSubtitle = context.getString(R.string.game_playtime_confirm_reread_failed)

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("12h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nextmoeTitle).performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(nextmoePlaytimeRow))
        composeRule.onNodeWithText(nextmoePlaytimeRow).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(clearLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(lockedSubtitle)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(lockedSubtitle).assertIsDisplayed()
    }

    @Test
    fun hikarinagiStatusWriteBeforeInitialGetKeepsPlaytimeLockedUntilConfirmRereadSucceeds() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_tok", "hkn_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_hikarinagi_unconfirmed_status_write",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            hikarinagiId = "hkn-88",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        val getCount = AtomicInteger(0)
        val confirmGetStarted = CountDownLatch(1)
        val allowConfirmGet = CountDownLatch(1)
        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.hikarinagi.org/v3/user/me/rates/galgames/hkn-88") && method == "GET" -> {
                    if (getCount.getAndIncrement() == 0) {
                        // 初次 GET 失败：尚未获得任何时长证据
                        HttpJsonResult(500, null)
                    } else {
                        confirmGetStarted.countDown()
                        allowConfirmGet.await(15, TimeUnit.SECONDS)
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("success", true)
                                .put(
                                    "data",
                                    JSONObject()
                                        .put("status", "GOING")
                                        .put("time_to_finish_minutes", 540),
                                ),
                        )
                    }
                }
                url.contains("api.hikarinagi.org/v3/user/me/rates/galgames/hkn-88") && method == "PUT" ->
                    // 五态写成功，但响应 data 非对象，不提供时长确认证据
                    HttpJsonResult(200, JSONObject().put("success", true).put("data", true))
                else -> HttpJsonResult(404, null)
            }
        }

        try {
            composeRule.setContent {
                TyranorNextTheme {
                    PlayStatusDialog(
                        game = game,
                        onDismiss = {},
                        onBindingUpdated = { _, _ -> },
                    )
                }
            }

            val wrapped = AppLocaleController.wrap(context)
            val hknGoing = context.getString(R.string.play_status_hikarinagi_going)
            val playtimeRowTitle = context.getString(R.string.game_playtime_row_hikarinagi_title)
            val unrecordedText = context.getString(R.string.game_playtime_row_unrecorded)
            val errorText = wrapped.getString(R.string.play_error_hikarinagi_network)

            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(errorText, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Hikarinagi").performClick()
            composeRule.onNodeWithText(hknGoing).performClick()

            // 等待补读 GET 进入在途状态；此时重开选择弹窗，时长入口必须被锁定且不得伪装为「未记录」
            composeRule.waitUntil(5_000) { confirmGetStarted.count == 0L }
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(context.getString(R.string.game_play_status_pick_title, "Hikarinagi")))
                    .fetchSemanticsNodes().isEmpty()
            }
            composeRule.onNodeWithText("Hikarinagi").performClick()
            val statusList = composeRule.onNode(hasScrollToIndexAction())
            statusList.performScrollToNode(hasText(playtimeRowTitle))
            composeRule.onNodeWithText(playtimeRowTitle).assertIsNotEnabled()
            composeRule.onNodeWithText(unrecordedText).assertDoesNotExist()
        } finally {
            allowConfirmGet.countDown()
        }

        // 放行补读后，时长行更新为真实远端 9h 并解锁
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("9h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun nextMoeAmbiguousWriteFailureInvalidatesCacheAndRereadsLatestServerPlaytime() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_nextmoe_ambiguous_write",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))
        val cacheKey = PlayStatusSummaryCache.key(
            uri = game.uri,
            bangumiId = null,
            vndbId = null,
            hikarinagiId = null,
            bangumiReady = false,
            vndbReady = false,
            hikarinagiReady = false,
            localeTag = "zh",
            nextmoeId = "207379",
            nextmoeReady = true,
        )
        PlayStatusSummaryCache.put(cacheKey, "stale_cached_12h")

        val readCount = AtomicInteger(0)
        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.nextmoe.dev/v2/me/work-records/207379") && method == "GET" -> {
                    val mins = if (readCount.getAndIncrement() == 0) 720 else 960
                    HttpJsonResult(
                        200,
                        JSONObject()
                            .put("object", "work_record")
                            .put("work_id", "207379")
                            .put("work_state", JSONObject().put("state", "doing"))
                            .put("playtime", JSONObject().put("object", "playtime").put("minutes", mins)),
                    )
                }
                url.contains("api.nextmoe.dev/v2/me/playtimes/207379") && method == "PUT" ->
                    // 服务端已接受写入但返回缺少 minutes 的畸形 200 JSON
                    HttpJsonResult(200, JSONObject())
                else -> HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val wrapped = AppLocaleController.wrap(context)
        val nextmoeTitle = context.getString(R.string.cover_source_nextmoe)
        val nextmoePlaytimeRow = context.getString(R.string.game_playtime_row_nextmoe_title)
        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val expectedRemoteLine = wrapped.getString(
            R.string.game_playtime_sync_remote_value,
            formatPlaytimeMinutesWithTotal(context, 960),
        )

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("12h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nextmoeTitle).performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(nextmoePlaytimeRow))
        composeRule.onNodeWithText(nextmoePlaytimeRow).performClick()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("900")
        composeRule.onNodeWithText(submitLabel).performClick()

        // 畸形 200 失败后必须失效抽屉缓存并触发确认回读，使远端当前时长展示更新为服务端真实值 960 分钟（区别于输入 900）
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(expectedRemoteLine)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedRemoteLine).assertIsDisplayed()
        assertEquals(2, readCount.get())
        assertNull(PlayStatusSummaryCache.get(cacheKey))
    }

    @Test
    fun nextMoeDeleteFollowedByMalformedAggregateStillAllowsReenteringClearFlow() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_nextmoe_malformed_after_delete",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        val readCount = AtomicInteger(0)
        val deleteCount = AtomicInteger(0)
        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.nextmoe.dev/v2/me/work-records/207379") && method == "GET" -> {
                    if (readCount.getAndIncrement() == 0) {
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("object", "work_record")
                                .put("work_id", "207379")
                                .put("work_state", JSONObject().put("state", "doing"))
                                .put("playtime", JSONObject().put("object", "playtime").put("minutes", 720)),
                        )
                    } else {
                        // 删除本应用上报后的回读：五态有效，但跨应用聚合时长子块畸形
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("object", "work_record")
                                .put("work_id", "207379")
                                .put("work_state", JSONObject().put("state", "doing"))
                                .put("playtime", JSONObject().put("minutes", "bad")),
                        )
                    }
                }
                url.contains("api.nextmoe.dev/v2/me/playtimes/207379") && method == "DELETE" -> {
                    deleteCount.incrementAndGet()
                    HttpJsonResult(204, null)
                }
                else -> HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val wrapped = AppLocaleController.wrap(context)
        val nextmoeTitle = context.getString(R.string.cover_source_nextmoe)
        val nextmoePlaytimeRow = context.getString(R.string.game_playtime_row_nextmoe_title)
        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val clearLabel = context.getString(R.string.game_playtime_nextmoe_clear)
        val outerMalformedHint = context.getString(R.string.game_playtime_remote_malformed_hint)
        val dialogMalformedHint = wrapped.getString(R.string.game_playtime_remote_malformed_hint)
        val remoteEmptyText = wrapped.getString(R.string.game_playtime_sync_remote_empty)

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("12h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nextmoeTitle).performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(nextmoePlaytimeRow))
        composeRule.onNodeWithText(nextmoePlaytimeRow).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(clearLabel)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.waitUntil(5_000) {
            deleteCount.get() == 1 &&
                composeRule.onAllNodes(hasText(outerMalformedHint)).fetchSemanticsNodes().isNotEmpty()
        }

        // 回读为畸形聚合后：外层展示格式异常提示与重试入口，进入时长弹窗仍保留清除入口但禁止上传覆盖，且再次清除实际发起 DELETE
        composeRule.onNodeWithText(nextmoePlaytimeRow).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(clearLabel)).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodes(hasText(dialogMalformedHint)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(submitLabel).assertIsNotEnabled()
        composeRule.onNodeWithText(remoteEmptyText).assertDoesNotExist()
        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.waitUntil(5_000) { deleteCount.get() == 2 }
        assertEquals(2, deleteCount.get())
    }

    @Test
    fun hikarinagiUnconfirmedRereadPreservesLastKnownMinutesAndKeepsGateLocked() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_tok", "hkn_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_hikarinagi_preserve_known_minutes",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            hikarinagiId = "hkn-99",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        val getCount = AtomicInteger(0)
        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.contains("api.hikarinagi.org/v3/user/me/rates/galgames/hkn-99") && method == "GET" -> {
                    if (getCount.getAndIncrement() == 0) {
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("success", true)
                                .put(
                                    "data",
                                    JSONObject()
                                        .put("status", "COMPLETED")
                                        .put("time_to_finish_minutes", 360),
                                ),
                        )
                    } else {
                        // 确认回读返回畸形分钟：必须保留先前已知的 360 分钟并维持确认门禁锁定
                        HttpJsonResult(
                            200,
                            JSONObject()
                                .put("success", true)
                                .put(
                                    "data",
                                    JSONObject()
                                        .put("status", "COMPLETED")
                                        .put("time_to_finish_minutes", "bad"),
                                ),
                        )
                    }
                }
                url.contains("api.hikarinagi.org/v3/user/me/rates/galgames/hkn-99") && method == "PUT" ->
                    HttpJsonResult(200, JSONObject().put("success", true).put("data", true))
                else -> HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val playtimeRowTitle = context.getString(R.string.game_playtime_row_hikarinagi_title)
        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val lockedSubtitle = context.getString(R.string.game_playtime_confirm_reread_failed)

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("6h", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Hikarinagi").performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(playtimeRowTitle))
        composeRule.onNodeWithText(playtimeRowTitle).performClick()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("420")
        composeRule.onNodeWithText(submitLabel).performClick()

        // 畸形回读完成后：时长入口保持锁定且展示确认失败提示，来源摘要仍保留最近已知的 6h
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(lockedSubtitle)).fetchSemanticsNodes().isNotEmpty() &&
                getCount.get() >= 2
        }
        composeRule.onNodeWithText(playtimeRowTitle).assertIsNotEnabled()
        composeRule.onNode(hasText("6h", substring = true)).assertIsDisplayed()
    }

    @Test
    fun nextMoePlaytimeDialogDoesNotAutoPrefillRemoteAggregateWithoutLocalStats() {
        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_nextmoe_no_aggregate_prefill",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        val submitted = mutableListOf<Int>()

        composeRule.setContent {
            TyranorNextTheme {
                PlaytimeSyncDialog(
                    game = game,
                    source = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                    boundId = "207379",
                    sessionEpoch = 1L,
                    readState = PlaytimeRemoteReadState.Ready(1800),
                    localPlaytimeMinutes = null,
                    writing = false,
                    canDismiss = { true },
                    onDismiss = {},
                    onSubmit = { submitted.add(it) },
                    onClearNextMoe = {},
                    refreshRuntimePlaytime = false,
                )
            }
        }

        val wrapped = AppLocaleController.wrap(context)
        val submitLabel = context.getString(R.string.game_playtime_sync_submit)
        val invalidHint = wrapped.getString(R.string.game_playtime_input_invalid, 0, 60_000)
        // 未编辑直接点击写入时，不应自动提交跨应用聚合值 1800，而是拦截为空输入校验失败
        composeRule.onNodeWithText(submitLabel).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(invalidHint)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(submitted.isEmpty())
    }

    @Test
    fun nextMoeWorkRecordsFallbackRestoresFiveStateWhileKeepingPlaytimeLocked() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))

        val game = ScanGame(
            title = "Sakura",
            uri = "content://games/ui_nextmoe_fallback_work_states",
            engine = EngineType.KIRIKIRI,
            launchTarget = "data.xp3",
            nextmoeId = "207379",
        )
        GameLibraryFacade.seedGamesForTest(listOf(game))

        val writtenBody = java.util.concurrent.atomic.AtomicReference<String?>(null)
        testHttpRoundTrip = { url, method, body, _ ->
            when {
                url.contains("api.nextmoe.dev/v2/me/work-records/207379") && method == "GET" ->
                    HttpJsonResult(503, null)
                url.contains("api.nextmoe.dev/v2/me/work-states/207379") && method == "GET" ->
                    HttpJsonResult(200, JSONObject().put("state", "doing").put("completion", "main"))
                url.contains("api.nextmoe.dev/v2/me/work-states/207379") && method == "PUT" -> {
                    writtenBody.set(body)
                    HttpJsonResult(204, null)
                }
                else -> HttpJsonResult(404, null)
            }
        }

        composeRule.setContent {
            TyranorNextTheme {
                PlayStatusDialog(
                    game = game,
                    onDismiss = {},
                    onBindingUpdated = { _, _ -> },
                )
            }
        }

        val nextmoeTitle = context.getString(R.string.cover_source_nextmoe)
        val nextmoePlaytimeRow = context.getString(R.string.game_playtime_row_nextmoe_title)
        val nextmoeDone = context.getString(R.string.play_status_nextmoe_done)
        val lockedSubtitle = context.getString(R.string.game_playtime_confirm_reread_failed)
        val retryLabel = context.getString(R.string.common_retry)

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(nextmoeTitle)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nextmoeTitle).performClick()
        val statusList = composeRule.onNode(hasScrollToIndexAction())
        statusList.performScrollToNode(hasText(nextmoePlaytimeRow))
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(lockedSubtitle)).fetchSemanticsNodes().isNotEmpty()
        }
        // 时长入口保持禁用且提供重试，同时五态修改仍可用并透传 completion
        composeRule.onNodeWithText(nextmoePlaytimeRow).assertIsNotEnabled()
        composeRule.onNodeWithText(retryLabel).assertIsDisplayed()
        statusList.performScrollToNode(hasText(nextmoeDone))
        composeRule.onNodeWithText(nextmoeDone).performClick()
        composeRule.waitUntil(5_000) { writtenBody.get() != null }
        val sent = JSONObject(writtenBody.get()!!)
        assertEquals("done", sent.getString("state"))
        assertEquals("main", sent.getString("completion"))
    }
}
