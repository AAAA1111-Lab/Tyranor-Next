package com.tyranor.next.core.status

import com.tyranor.next.core.auth.BangumiAccessTokenResult
import com.tyranor.next.core.auth.BangumiAuthService
import com.tyranor.next.core.auth.BangumiAuthStore
import com.tyranor.next.core.auth.HikarinagiAuthError
import com.tyranor.next.core.auth.HikarinagiAuthService
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.auth.NextMoeAuthService
import com.tyranor.next.core.auth.NextMoeAuthStore
import com.tyranor.next.core.auth.SecureAuthStore
import com.tyranor.next.core.auth.VndbAuthError
import com.tyranor.next.core.auth.VndbAuthStore
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.testHttpRoundTrip
import com.tyranor.next.testing.AuthAndCoverTestStubsRule
import com.tyranor.next.testing.InMemoryPreferencesContext
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * PlayStatusService HTTP 与解析矩阵回归（Gap 4 + 个人令牌 401 短路）：
 * 1. Bangumi 写路径 401 置位 needsReauth 且保留已存令牌、个人令牌后续调用零网络短路；403 不置 needsReauth；
 * 2. Hikarinagi/NextMoe 读路径 403 只置位 permissionDenied、不锁死 needsReauth；
 * 3. Hikarinagi/NextMoe 写路径 401/403 均不回写授权态（单侧约束）；
 * 4. writeNextMoeStatus 透传合法 completion，切到 wish 时剥离 completion；
 * 5. parseVndbUlistStatus 过滤 null / 非正整数，保留自定义 (>=10) 标签 id。
 */
class PlayStatusServiceHttpTest {

    @get:Rule
    val stubsRule = AuthAndCoverTestStubsRule(installInMemoryCipher = true)

    private lateinit var context: InMemoryPreferencesContext

    @Before
    fun setUp() {
        context = InMemoryPreferencesContext()
    }

    private data class OAuthStatusCase(
        val networkError: PlayStatusError,
        val expiredError: PlayStatusError,
        val read: () -> Any,
        val write: () -> Unit,
    )

    private fun oauthStatusCases() = listOf(
        OAuthStatusCase(
            PlayStatusError.BANGUMI_NETWORK,
            PlayStatusError.BANGUMI_TOKEN_EXPIRED,
            { PlayStatusService.readBangumiStatus(context, "4154") },
            { PlayStatusService.writeBangumiStatus(context, "4154", BangumiCollectTypes.DOING) },
        ),
        OAuthStatusCase(
            PlayStatusError.HIKARINAGI_NETWORK,
            PlayStatusError.HIKARINAGI_TOKEN_EXPIRED,
            { PlayStatusService.readHikarinagiStatus(context, "gal-1") },
            { PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.GOING) },
        ),
        OAuthStatusCase(
            PlayStatusError.NEXTMOE_NETWORK,
            PlayStatusError.NEXTMOE_TOKEN_EXPIRED,
            { PlayStatusService.readNextMoeStatus(context, "207379") },
            { PlayStatusService.writeNextMoeStatus(context, "207379", NextMoeWorkStates.DOING) },
        ),
    )

    private fun saveOAuthTokens(expiresAt: Long) {
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_access", "bgm_refresh", expiresAt))
        BangumiAuthStore.saveUserIdentity(context, 42L, "tester")
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_access", "hkn_refresh", expiresAt))
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_access", "nm_refresh", expiresAt))
    }

    private fun stubOAuthRefresh(refresh: (String, String) -> Pair<Int, String>) {
        BangumiAuthService.testClientCredentials = "test-client" to "test-secret"
        HikarinagiAuthService.testClientId = "test-client"
        NextMoeAuthService.testClientId = "test-client"
        BangumiAuthService.testRefreshHttpRoundTrip = refresh
        HikarinagiAuthService.testRefreshHttpRoundTrip = refresh
        NextMoeAuthService.testRefreshHttpRoundTrip = refresh
    }

    @Test
    fun oauthRefreshTranslationAndNeedsReauthShortCircuitLeaveDiagnosticsToAuth() {
        testHttpRoundTrip = { _, _, _, _ -> error("collection request must not run after refresh failure") }
        for (site in oauthStatusCases()) {
            for (request in listOf(site.read, site.write)) {
                for (rejected in listOf(false, true)) {
                    saveOAuthTokens(expiresAt = 1_000L)
                    var refreshCalls = 0
                    stubOAuthRefresh { _, _ ->
                        refreshCalls++
                        if (rejected) 400 to """{"error":"invalid_grant"}""" else 503 to ""
                    }
                    val failure = assertThrows(PlayStatusException::class.java) { request() }
                    assertEquals(if (rejected) site.expiredError else site.networkError, failure.error)
                    assertTrue(failure.diagnosticOwnedByAuth)
                    assertNull(PlayStatusService.diagnosticFailureCode(failure))
                    assertEquals(1, refreshCalls)

                    if (rejected) {
                        // 已需重授权：没有新的刷新请求，也不应新增游玩状态故障。
                        val shortCircuit = assertThrows(PlayStatusException::class.java) { request() }
                        assertEquals(site.expiredError, shortCircuit.error)
                        assertTrue(shortCircuit.diagnosticOwnedByAuth)
                        assertNull(PlayStatusService.diagnosticFailureCode(shortCircuit))
                        assertEquals(1, refreshCalls)
                    }
                }
            }
        }
    }

    @Test
    fun oauthConfigMissingKeepsExistingDiagnosticAndErrorMapping() {
        saveOAuthTokens(expiresAt = 1_000L)
        stubOAuthRefresh { _, _ -> error("unconfigured refresh must not run") }
        BangumiAuthService.testClientCredentials = "" to ""
        HikarinagiAuthService.testClientId = ""
        NextMoeAuthService.testClientId = ""
        testHttpRoundTrip = { _, _, _, _ -> error("collection request must not run without config") }
        for (site in oauthStatusCases()) {
            for (request in listOf(site.read, site.write)) {
                val failure = assertThrows(PlayStatusException::class.java) { request() }
                assertEquals(site.expiredError, failure.error)
                assertFalse(failure.diagnosticOwnedByAuth)
                assertEquals(site.expiredError.name, PlayStatusService.diagnosticFailureCode(failure))
            }
        }
    }

    @Test
    fun collectionTransportHttpAndParsingFailuresRemainOwnedByPlayStatus() {
        saveOAuthTokens(expiresAt = System.currentTimeMillis() + 3_600_000L)
        for (site in oauthStatusCases()) {
            for (request in listOf(site.read, site.write)) {
                for (status in listOf(0, 503)) {
                    testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(status, null) }
                    val failure = assertThrows(PlayStatusException::class.java) { request() }
                    assertEquals(site.networkError, failure.error)
                    assertFalse(failure.diagnosticOwnedByAuth)
                    assertEquals(site.networkError.name, PlayStatusService.diagnosticFailureCode(failure))
                }
            }
            // GET 2xx 非 JSON 不得静默成功；写路径允许 204 空体，保持各自语义。
            testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(200, null) }
            val parseFailure = assertThrows(PlayStatusException::class.java) { site.read() }
            assertEquals(site.networkError, parseFailure.error)
            assertFalse(parseFailure.diagnosticOwnedByAuth)
            assertEquals(site.networkError.name, PlayStatusService.diagnosticFailureCode(parseFailure))
        }
    }

    @Test
    fun cancellationDuringOAuthRefreshOrCollectionRequestPropagatesWithoutDiagnostic() {
        val cancelled = CancellationException("cancelled")
        stubOAuthRefresh { _, _ -> throw cancelled }
        testHttpRoundTrip = { _, _, _, _ -> throw cancelled }
        for (expiresAt in listOf(1_000L, System.currentTimeMillis() + 3_600_000L)) {
            saveOAuthTokens(expiresAt)
            for (site in oauthStatusCases()) {
                for (request in listOf(site.read, site.write)) {
                    val failure = assertThrows(CancellationException::class.java) { request() }
                    assertSame(cancelled, failure)
                    assertNull(PlayStatusService.diagnosticFailureCode(failure))
                }
            }
        }
    }

    @Test
    fun bangumiWrite403DoesNotMarkNeedsReauthWhile401MarksNeedsReauthAndShortCircuitsPersonalToken() {
        // 个人令牌（expiresAt = 0L, refreshToken = ""）
        assertTrue(BangumiAuthStore.saveTokens(context, "bgm_personal_pat", "", expiresAtMillis = 0L))

        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(403, null) }
        try {
            PlayStatusService.writeBangumiStatus(context, "4154", BangumiCollectTypes.DOING)
            fail("expected BANGUMI_TOKEN_PERMISSION on 403")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.BANGUMI_TOKEN_PERMISSION, e.error)
        }
        assertFalse(BangumiAuthStore.getStatus(context).needsReauth)

        val httpCalls = AtomicInteger(0)
        testHttpRoundTrip = { _, _, _, _ ->
            httpCalls.incrementAndGet()
            HttpJsonResult(401, null)
        }
        try {
            PlayStatusService.writeBangumiStatus(context, "4154", BangumiCollectTypes.DOING)
            fail("expected BANGUMI_TOKEN_EXPIRED on 401")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.BANGUMI_TOKEN_EXPIRED, e.error)
        }
        assertEquals(1, httpCalls.get())
        val statusAfter401 = BangumiAuthStore.getStatus(context)
        assertTrue(statusAfter401.authorized)
        assertTrue(statusAfter401.needsReauth)
        assertEquals("bgm_personal_pat", BangumiAuthStore.readAccessSnapshot(context).accessToken)

        // 后续读写/取令牌均被 needsReauth 短路，零网络重试
        assertEquals(BangumiAccessTokenResult.RefreshFailed, BangumiAuthService.getValidAccessTokenResult(context))
        try {
            PlayStatusService.writeBangumiStatus(context, "4154", BangumiCollectTypes.DONE)
            fail("expected BANGUMI_TOKEN_EXPIRED short-circuit")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.BANGUMI_TOKEN_EXPIRED, e.error)
        }
        assertEquals(1, httpCalls.get())
    }

    @Test
    fun hikarinagiRead403SetsPermissionDeniedOnlyAndWrite401Or403NeverMutatesAuthState() {
        assertTrue(
            HikarinagiAuthStore.saveTokens(
                context,
                accessToken = "hkn_valid",
                refreshToken = "hkn_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )

        // 写路径 401 / 403 均保持单侧约束，不写 needsReauth / permissionDenied
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(401, null) }
        try {
            PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.GOING)
            fail("expected HIKARINAGI_TOKEN_EXPIRED")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_TOKEN_EXPIRED, e.error)
        }
        assertFalse(HikarinagiAuthStore.getStatus(context).needsReauth)

        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(403, null) }
        try {
            PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.GOING)
            fail("expected HIKARINAGI_TOKEN_PERMISSION")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_TOKEN_PERMISSION, e.error)
        }
        assertFalse(HikarinagiAuthStore.getStatus(context).permissionDenied)
        assertFalse(HikarinagiAuthStore.getStatus(context).needsReauth)

        // 读路径 403 仅置位 permissionDenied，不置位 needsReauth
        try {
            PlayStatusService.readHikarinagiStatus(context, "gal-1")
            fail("expected HIKARINAGI_TOKEN_PERMISSION")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_TOKEN_PERMISSION, e.error)
        }
        val status = HikarinagiAuthStore.getStatus(context)
        assertTrue(status.permissionDenied)
        assertFalse(status.needsReauth)
    }

    @Test
    fun nextMoeRead403Write401And403AndBodyPreservationMatchProtocol() {
        assertTrue(
            NextMoeAuthStore.saveTokens(
                context,
                accessToken = "nm_valid",
                refreshToken = "nm_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )

        val sentBodies = mutableListOf<String?>()
        testHttpRoundTrip = { _, _, body, _ ->
            sentBodies.add(body)
            HttpJsonResult(204, null)
        }
        PlayStatusService.writeNextMoeStatus(context, "207379", NextMoeWorkStates.DOING, preservedCompletion = "all")
        PlayStatusService.writeNextMoeStatus(context, "207379", NextMoeWorkStates.WISH, preservedCompletion = "all")
        assertEquals("all", JSONObject(sentBodies[0]!!).getString("completion"))
        assertFalse(JSONObject(sentBodies[1]!!).has("completion"))

        // 写路径 401/403 不修改授权状态
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(401, null) }
        try {
            PlayStatusService.writeNextMoeStatus(context, "207379", NextMoeWorkStates.DONE)
            fail("expected NEXTMOE_TOKEN_EXPIRED")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.NEXTMOE_TOKEN_EXPIRED, e.error)
        }
        assertFalse(NextMoeAuthStore.getStatus(context).needsReauth)

        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(403, null) }
        try {
            PlayStatusService.writeNextMoeStatus(context, "207379", NextMoeWorkStates.DONE)
            fail("expected NEXTMOE_TOKEN_PERMISSION")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.NEXTMOE_TOKEN_PERMISSION, e.error)
        }
        assertFalse(NextMoeAuthStore.getStatus(context).permissionDenied)

        // 读路径 403 仅置位 permissionDenied
        try {
            PlayStatusService.readNextMoeStatus(context, "207379")
            fail("expected NEXTMOE_TOKEN_PERMISSION")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.NEXTMOE_TOKEN_PERMISSION, e.error)
        }
        val status = NextMoeAuthStore.getStatus(context)
        assertTrue(status.permissionDenied)
        assertFalse(status.needsReauth)
    }

    @Test
    fun parseVndbUlistStatusFiltersNonPositiveNullAndCustomLabelIds() {
        val json = JSONObject().put(
            "results",
            JSONArray().put(
                JSONObject()
                    .put("id", "v562")
                    .put(
                        "labels",
                        JSONArray()
                            .put(JSONObject().put("id", JSONObject.NULL))
                            .put(JSONObject().put("id", 0))
                            .put(JSONObject().put("id", -3))
                            .put(JSONObject().put("id", 7))
                            .put(JSONObject().put("id", 15))
                            .put(JSONObject().put("id", VndbLabels.FINISHED)),
                    ),
            ),
        )

        val parsed = parseVndbUlistStatus(json, "v562")
        assertEquals(setOf(VndbLabels.FINISHED, 7, 15), parsed.labelIds)

        val onlyInvalid = JSONObject().put(
            "results",
            JSONArray().put(
                JSONObject()
                    .put("id", "v562")
                    .put(
                        "labels",
                        JSONArray()
                            .put(JSONObject().put("id", 0))
                            .put(JSONObject().put("id", -1))
                            .put(JSONObject().put("id", JSONObject.NULL)),
                    ),
            ),
        )
        val cleared = parseVndbUlistStatus(onlyInvalid, "v562")
        assertTrue(cleared.labelIds.isEmpty())
    }

    @Test
    fun vndbBlocksTokenInvalidAndSecureStorageErrorPreRequestAndAllowsPermissionRetry() {
        assertTrue(
            com.tyranor.next.core.auth.VndbAuthStore.saveToken(
                context = context,
                token = "vndb_pat_1",
                userId = "u123",
                username = "tester",
                permissions = listOf("listread", "listwrite"),
            ),
        )
        var calls = 0
        testHttpRoundTrip = { _, _, _, _ ->
            calls++
            HttpJsonResult(200, JSONObject().put("results", JSONArray()))
        }

        // 1. TOKEN_INVALID 与 SECURE_STORAGE_ERROR 均在请求前阻断，零网络且不覆盖 SECURE_STORAGE_ERROR
        for (reason in listOf(
            com.tyranor.next.core.auth.VndbAuthError.TOKEN_INVALID.name,
            com.tyranor.next.core.auth.SecureAuthStore.SECURE_STORAGE_ERROR,
        )) {
            com.tyranor.next.core.auth.VndbAuthStore.markLastError(context, reason)

            for (action in listOf(
                { PlayStatusService.readVndbStatus(context, "v562") },
                { PlayStatusService.writeVndbStatus(context, "v562", VndbLabels.FINISHED) },
            )) {
                try {
                    action()
                    fail("expected VNDB_TOKEN_INVALID pre-request block for $reason")
                } catch (e: PlayStatusException) {
                    assertEquals(PlayStatusError.VNDB_TOKEN_INVALID, e.error)
                }
            }
            org.junit.Assert.assertNull(PlayStatusService.checkVndbPermissions(context))
            assertEquals(reason, com.tyranor.next.core.auth.VndbAuthStore.getStatus(context).lastError)
        }
        assertEquals(0, calls)

        // 空 reason 不得抹除 SECURE_STORAGE_ERROR 哨兵
        com.tyranor.next.core.auth.VndbAuthStore.markLastErrorIfTokenMatches(context, "vndb_pat_1", "")
        assertEquals(
            com.tyranor.next.core.auth.SecureAuthStore.SECURE_STORAGE_ERROR,
            com.tyranor.next.core.auth.VndbAuthStore.getStatus(context).lastError,
        )

        // 2. PERMISSION 是唯一允许直接重试的路径：成功重新保存新令牌清哨兵后，模拟 403 写入 PERMISSION 并重试自愈
        assertTrue(
            com.tyranor.next.core.auth.VndbAuthStore.saveToken(
                context = context,
                token = "vndb_pat_1",
                userId = "u123",
                username = "tester",
                permissions = listOf("listread", "listwrite"),
            ),
        )
        com.tyranor.next.core.auth.VndbAuthStore.markLastError(
            context,
            com.tyranor.next.core.auth.VndbAuthError.PERMISSION.name,
        )
        val status = PlayStatusService.readVndbStatus(context, "v562")
        assertTrue(status.labelIds.isEmpty())
        assertEquals(1, calls)
        assertEquals("", com.tyranor.next.core.auth.VndbAuthStore.getStatus(context).lastError)
    }

    @Test
    fun nextMoeNonJson404ThrowsNetworkErrorAndPathSegmentsPercentEncodeSpaces() {
        assertTrue(
            NextMoeAuthStore.saveTokens(
                context = context,
                accessToken = "nm_valid",
                refreshToken = "nm_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )
        assertTrue(
            HikarinagiAuthStore.saveTokens(
                context = context,
                accessToken = "hkn_valid",
                refreshToken = "hkn_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )

        val seenUrls = mutableListOf<String>()
        val seenAuths = mutableListOf<Pair<String, String?>>()
        testHttpRoundTrip = { url, _, _, headers ->
            seenUrls.add(url)
            seenAuths.add(url to headers["Authorization"])
            when {
                url.contains("nextmoe") -> HttpJsonResult(404, null)
                else -> HttpJsonResult(
                    200,
                    JSONObject().put("success", true).put("data", JSONObject().put("status", 0)),
                )
            }
        }

        try {
            PlayStatusService.readNextMoeStatus(context, "id 1")
            fail("expected NEXTMOE_NETWORK on non-JSON 404")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.NEXTMOE_NETWORK, e.error)
        }
        PlayStatusService.readHikarinagiStatus(context, "id 1")
        assertTrue(seenUrls.any { it.contains("nextmoe") && it.endsWith("/id%201") })
        assertTrue(seenUrls.any { !it.contains("nextmoe") && it.endsWith("/id%201") })
        assertEquals("Bearer nm_valid", seenAuths.first { it.first.contains("nextmoe") }.second)
        assertEquals("Bearer hkn_valid", seenAuths.first { !it.first.contains("nextmoe") }.second)
    }

    @Test
    fun secureStorageSentinelIsPreservedAcrossConcurrentReadClearsAndVndbErrors() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_tok", "hkn_ref", future))
        HikarinagiAuthStore.markNeedsReauth(context, SecureAuthStore.SECURE_STORAGE_ERROR)
        assertFalse(HikarinagiAuthStore.clearLastErrorIfAccessTokenMatches(context, "hkn_tok"))
        assertEquals(SecureAuthStore.SECURE_STORAGE_ERROR, HikarinagiAuthStore.getStatus(context).lastError)
        PlayStatusService.finishHikarinagiStatusRead(
            context,
            "hkn_tok",
            JSONObject().put("success", true).put("data", JSONObject.NULL),
        )
        assertEquals(SecureAuthStore.SECURE_STORAGE_ERROR, HikarinagiAuthStore.getStatus(context).lastError)

        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_tok", "nm_ref", future))
        NextMoeAuthStore.markNeedsReauth(context, SecureAuthStore.SECURE_STORAGE_ERROR)
        assertFalse(NextMoeAuthStore.clearLastErrorIfAccessTokenMatches(context, "nm_tok"))
        assertEquals(SecureAuthStore.SECURE_STORAGE_ERROR, NextMoeAuthStore.getStatus(context).lastError)
        PlayStatusService.finishNextMoeStatusRead(
            context,
            "nm_tok",
            JSONObject().put("state", NextMoeWorkStates.DOING),
        )
        assertEquals(SecureAuthStore.SECURE_STORAGE_ERROR, NextMoeAuthStore.getStatus(context).lastError)

        assertTrue(VndbAuthStore.saveToken(context, "vndb_pat_2", "u1", "tester", listOf("listread")))
        VndbAuthStore.markLastError(context, SecureAuthStore.SECURE_STORAGE_ERROR)
        VndbAuthStore.markLastErrorIfTokenMatches(context, "vndb_pat_2", VndbAuthError.PERMISSION.name)
        VndbAuthStore.markLastErrorIfTokenMatches(context, "vndb_pat_2", VndbAuthError.TOKEN_INVALID.name)
        VndbAuthStore.markLastErrorIfTokenMatches(context, "vndb_pat_2", "")
        assertEquals(SecureAuthStore.SECURE_STORAGE_ERROR, VndbAuthStore.getStatus(context).lastError)
    }

    @Test
    fun hikarinagiRead404DistinguishesGatewayHtmlFromStructuredNotFound() {
        assertTrue(
            HikarinagiAuthStore.saveTokens(
                context,
                accessToken = "hkn_valid",
                refreshToken = "hkn_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )
        HikarinagiAuthStore.markPermissionDenied(context, HikarinagiAuthError.PERMISSION.name)

        // 非 JSON 404（网关 HTML 错误页）-> 网络错，且不清除既有的权限标记
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(404, null) }
        try {
            PlayStatusService.readHikarinagiStatus(context, "gal-404")
            fail("expected HIKARINAGI_NETWORK on non-JSON 404")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_NETWORK, e.error)
        }
        assertTrue(HikarinagiAuthStore.getStatus(context).permissionDenied)

        // 结构化 JSON 404（GALGAME_NOT_FOUND）-> 条目不存在，且不清除既有的权限标记
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(404, JSONObject().put("success", false).put("err", "GALGAME_NOT_FOUND"))
        }
        try {
            PlayStatusService.readHikarinagiStatus(context, "gal-404")
            fail("expected HIKARINAGI_SUBJECT_NOT_FOUND on JSON 404")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_SUBJECT_NOT_FOUND, e.error)
        }
        assertTrue(HikarinagiAuthStore.getStatus(context).permissionDenied)
    }

    @Test
    fun nextmoe2xxProblemRateLimitCodesMapToNextmoeRateLimited() {
        assertTrue(
            NextMoeAuthStore.saveTokens(
                context,
                accessToken = "nm_valid",
                refreshToken = "nm_refresh",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L,
            ),
        )
        for (code in listOf("RATE_LIMITED", "QUOTA_EXCEEDED")) {
            testHttpRoundTrip = { _, _, _, _ ->
                HttpJsonResult(200, JSONObject().put("code", code))
            }
            try {
                PlayStatusService.readNextMoeStatus(context, "work-1")
                fail("expected NEXTMOE_RATE_LIMITED for 2xx code=$code")
            } catch (e: PlayStatusException) {
                assertEquals(PlayStatusError.NEXTMOE_RATE_LIMITED, e.error)
            }
        }
    }

    @Test
    fun readPathConcurrentLogoutDuringRefreshMapsToAuthMissing() {
        assertTrue(
            HikarinagiAuthStore.saveTokens(
                context,
                accessToken = "hkn_expired",
                refreshToken = "hkn_refresh",
                expiresAtMillis = 1_000L,
            ),
        )
        HikarinagiAuthService.testClientId = "test-client"
        HikarinagiAuthService.testRefreshHttpRoundTrip = { _, _ ->
            HikarinagiAuthStore.clear(context)
            400 to """{"error":"invalid_grant"}"""
        }
        try {
            PlayStatusService.readHikarinagiStatus(context, "gal-logout")
            fail("expected HIKARINAGI_AUTH_MISSING on concurrent logout during read refresh")
        } catch (e: PlayStatusException) {
            assertEquals(PlayStatusError.HIKARINAGI_AUTH_MISSING, e.error)
            assertFalse(e.diagnosticOwnedByAuth)
            assertNull(PlayStatusService.diagnosticFailureCode(e))
        }
    }

    @Test
    fun writeSessionChangeDuringRefreshIsNotReportedAsFailure() {
        saveOAuthTokens(expiresAt = 1_000L)
        val session = HikarinagiAuthStore.sessionEpoch.value
        stubOAuthRefresh { _, _ ->
            HikarinagiAuthStore.clear(context)
            400 to """{"error":"invalid_grant"}"""
        }
        testHttpRoundTrip = { _, _, _, _ -> error("stale session must not send collection request") }
        val failure = assertThrows(PlayStatusException::class.java) {
            PlayStatusService.writeHikarinagiStatus(
                context, "gal-1", HikarinagiStatuses.GOING, expectedSessionEpoch = session,
            )
        }
        assertEquals(PlayStatusError.AUTH_SESSION_CHANGED, failure.error)
        assertFalse(failure.diagnosticOwnedByAuth)
        assertNull(PlayStatusService.diagnosticFailureCode(failure))
    }

    @Test
    fun nextMoePlaytimeReadWriteDeleteAndErrorSemanticsMatchSpec() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_valid", "nm_refresh", future))

        val seen = mutableListOf<Triple<String, String, String?>>()
        testHttpRoundTrip = { url, method, body, _ ->
            seen.add(Triple(method, url, body))
            when {
                method == "GET" && url.contains("/v2/me/work-records/207379") -> HttpJsonResult(
                    200,
                    JSONObject()
                        .put("object", "work_record")
                        .put("work_id", "207379")
                        .put("work_state", JSONObject().put("state", "doing").put("completion", "main"))
                        .put("playtime", JSONObject().put("object", "playtime").put("minutes", 720)),
                )
                method == "PUT" && url.contains("/v2/me/playtimes/207379") -> HttpJsonResult(
                    200,
                    JSONObject().put("object", "playtime").put("work_id", "207379").put("minutes", JSONObject(body!!).getInt("minutes")),
                )
                method == "DELETE" && url.contains("/v2/me/playtimes/207379") -> HttpJsonResult(204, null)
                else -> HttpJsonResult(404, JSONObject().put("code", "NOT_FOUND"))
            }
        }

        val record = PlayStatusService.readNextMoeStatus(context, "207379")
        assertEquals(
            PlayStatusService.NextMoeStatus(exists = true, state = "doing", completion = "main", playtimeMinutes = 720),
            record,
        )
        assertEquals(900, PlayStatusService.writeNextMoePlaytime(context, "207379", 900))
        assertEquals(900, JSONObject(seen.first { it.first == "PUT" }.third!!).getInt("minutes"))
        assertEquals(0, PlayStatusService.writeNextMoePlaytime(context, "207379", 0))
        PlayStatusService.deleteNextMoePlaytime(context, "207379")
        assertTrue(seen.any { it.first == "DELETE" && it.second.endsWith("/v2/me/playtimes/207379") })

        // PUT 204 放行空体并返回写入值；GET 204 与 200 非 JSON 劫持页/畸形 JSON 均按网络档拒绝
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(204, null) }
        assertEquals(120, PlayStatusService.writeNextMoePlaytime(context, "207379", 120))
        assertEquals(
            PlayStatusError.NEXTMOE_NETWORK,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.readNextMoeStatus(context, "207379")
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(200, null) }
        assertEquals(
            PlayStatusError.NEXTMOE_NETWORK,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 120)
            }.error,
        )
        assertEquals(
            PlayStatusError.NEXTMOE_NETWORK,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(200, JSONObject()) }
        assertEquals(
            PlayStatusError.NEXTMOE_NETWORK,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 120)
            }.error,
        )

        // DELETE 404 NOT_FOUND 按幂等清除成功；404 ENTITY_DELETED / 410 / 429 正确分档
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(404, JSONObject().put("code", "NOT_FOUND")) }
        PlayStatusService.deleteNextMoePlaytime(context, "207379")
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(404, JSONObject().put("code", "ENTITY_DELETED")) }
        assertEquals(
            PlayStatusError.NEXTMOE_SUBJECT_NOT_FOUND,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(410, null) }
        assertEquals(
            PlayStatusError.NEXTMOE_SUBJECT_NOT_FOUND,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(429, null) }
        assertEquals(
            PlayStatusError.NEXTMOE_RATE_LIMITED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )

        // PUT /v2/me/playtimes/{id} 422 VALIDATION_FAILED -> NEXTMOE_VALIDATION_FAILED
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(422, JSONObject().put("code", "VALIDATION_FAILED")) }
        assertEquals(
            PlayStatusError.NEXTMOE_VALIDATION_FAILED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 60_000)
            }.error,
        )

        // 写/删路径 401/403 均不回写授权态（needsReauth / permissionDenied 均保持 false）
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(401, null) }
        assertEquals(
            PlayStatusError.NEXTMOE_TOKEN_EXPIRED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 100)
            }.error,
        )
        assertEquals(
            PlayStatusError.NEXTMOE_TOKEN_EXPIRED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(403, null) }
        assertEquals(
            PlayStatusError.NEXTMOE_TOKEN_PERMISSION,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 100)
            }.error,
        )
        assertEquals(
            PlayStatusError.NEXTMOE_TOKEN_PERMISSION,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379")
            }.error,
        )
        assertFalse(NextMoeAuthStore.getStatus(context).needsReauth)
        assertFalse(NextMoeAuthStore.getStatus(context).permissionDenied)

        // 过期会话代次拦截写/删
        val staleEpoch = NextMoeAuthStore.sessionEpoch.value
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_other", "nm_refresh_2", future))
        assertEquals(
            PlayStatusError.AUTH_SESSION_CHANGED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeNextMoePlaytime(context, "207379", 100, expectedSessionEpoch = staleEpoch)
            }.error,
        )
        assertEquals(
            PlayStatusError.AUTH_SESSION_CHANGED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.deleteNextMoePlaytime(context, "207379", expectedSessionEpoch = staleEpoch)
            }.error,
        )
    }

    @Test
    fun hikarinagiPlaytimeReadWriteValidationRateLimitAndSingleSidedAuthConstraint() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_valid", "hkn_refresh", future))

        var capturedBody: String? = null
        testHttpRoundTrip = { url, method, body, _ ->
            assertTrue(url.endsWith("/v3/user/me/rates/galgames/gal-1"))
            assertEquals("PUT", method)
            capturedBody = body
            HttpJsonResult(
                200,
                JSONObject()
                    .put("success", true)
                    .put(
                        "data",
                        JSONObject()
                            .put("status", HikarinagiStatuses.COMPLETED)
                            .put("time_to_finish_minutes", JSONObject(body!!).optInt("time_to_finish_minutes", 930)),
                    ),
            )
        }
        val written = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 930)
        assertEquals(930, JSONObject(capturedBody!!).getInt("time_to_finish_minutes"))
        assertFalse(JSONObject(capturedBody!!).has("status"))
        assertEquals(
            PlayStatusService.HikarinagiStatus(
                exists = true,
                status = HikarinagiStatuses.COMPLETED,
                timeToFinishMinutes = 930,
            ),
            written,
        )

        // 0 分钟清零解析为 null
        val cleared = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 0)
        assertNull(cleared.timeToFinishMinutes)

        // writeHikarinagiStatus 解析响应 data 返回权威状态与耗时
        val statusWithData = PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.COMPLETED)
        assertEquals(930, statusWithData?.timeToFinishMinutes)

        // 服务端返回非对象 data（如 {"success":true,"data":true}）时不得误抛网络错
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(200, JSONObject().put("success", true).put("data", true))
        }
        assertNull(PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.GOING))
        val nonObjectPlaytime = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 180)
        assertEquals(
            PlayStatusService.HikarinagiStatus(
                exists = true,
                status = null,
                timeToFinishMinutes = null,
                timeToFinishConfirmed = false,
            ),
            nonObjectPlaytime,
        )
        assertNull(PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 0).timeToFinishMinutes)

        // 服务端返回局部 data 对象（省略 time_to_finish_minutes）：writeHikarinagiStatus 返回 null 避免误清空已有耗时
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                200,
                JSONObject()
                    .put("success", true)
                    .put("data", JSONObject().put("status", HikarinagiStatuses.COMPLETED)),
            )
        }
        assertNull(PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.COMPLETED))
        val partialPlaytime = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 180)
        assertEquals(HikarinagiStatuses.COMPLETED, partialPlaytime.status)
        assertNull(partialPlaytime.timeToFinishMinutes)

        // 200 success=false -> HIKARINAGI_NETWORK；带结构化错误码时按错误码分档
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(200, JSONObject().put("success", false)) }
        assertEquals(
            PlayStatusError.HIKARINAGI_NETWORK,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                200,
                JSONObject()
                    .put("success", false)
                    .put("error", JSONObject().put("code", "COMMON_RATE_LIMITED")),
            )
        }
        assertEquals(
            PlayStatusError.HIKARINAGI_RATE_LIMITED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                200,
                JSONObject()
                    .put("success", false)
                    .put("err", "COMMON_VALIDATION_FAILED"),
            )
        }
        assertEquals(
            PlayStatusError.HIKARINAGI_VALIDATION_FAILED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.GOING)
            }.error,
        )

        // 422 error.code 与顶层 err 均映射 HIKARINAGI_VALIDATION_FAILED
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                422,
                JSONObject()
                    .put("success", false)
                    .put("error", JSONObject().put("code", "COMMON_VALIDATION_FAILED")),
            )
        }
        assertEquals(
            PlayStatusError.HIKARINAGI_VALIDATION_FAILED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                400,
                JSONObject().put("success", false).put("err", "COMMON_VALIDATION_FAILED"),
            )
        }
        assertEquals(
            PlayStatusError.HIKARINAGI_VALIDATION_FAILED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )

        // 429 COMMON_RATE_LIMITED -> HIKARINAGI_RATE_LIMITED
        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                429,
                JSONObject()
                    .put("success", false)
                    .put("error", JSONObject().put("code", "COMMON_RATE_LIMITED")),
            )
        }
        assertEquals(
            PlayStatusError.HIKARINAGI_RATE_LIMITED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )

        // 写路径 401/403 均不回写授权态
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(401, null) }
        assertEquals(
            PlayStatusError.HIKARINAGI_TOKEN_EXPIRED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )
        testHttpRoundTrip = { _, _, _, _ -> HttpJsonResult(403, null) }
        assertEquals(
            PlayStatusError.HIKARINAGI_TOKEN_PERMISSION,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
            }.error,
        )
        assertFalse(HikarinagiAuthStore.getStatus(context).needsReauth)
        assertFalse(HikarinagiAuthStore.getStatus(context).permissionDenied)

        // 过期会话代次拦截写耗时
        val staleEpoch = HikarinagiAuthStore.sessionEpoch.value
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_other", "hkn_refresh_2", future))
        assertEquals(
            PlayStatusError.AUTH_SESSION_CHANGED,
            assertThrows(PlayStatusException::class.java) {
                PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60, expectedSessionEpoch = staleEpoch)
            }.error,
        )
    }

    @Test
    fun writeHikarinagiPlaytimeMarksUnconfirmedWhenTimeToFinishOmittedOrDataNonObject() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_valid", "hkn_refresh", future))

        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(
                200,
                JSONObject()
                    .put("success", true)
                    .put("data", JSONObject().put("status", HikarinagiStatuses.COMPLETED)),
            )
        }
        val partial = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 0)
        assertEquals(HikarinagiStatuses.COMPLETED, partial.status)
        assertNull(partial.timeToFinishMinutes)
        assertFalse(partial.timeToFinishConfirmed)

        testHttpRoundTrip = { _, _, _, _ ->
            HttpJsonResult(200, JSONObject().put("success", true).put("data", true))
        }
        val nonObject = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 180)
        assertNull(nonObject.status)
        assertNull(nonObject.timeToFinishMinutes)
        assertFalse(nonObject.timeToFinishConfirmed)

        for (malformed in listOf<Any>("bad", -5, 12.5)) {
            testHttpRoundTrip = { _, _, _, _ ->
                HttpJsonResult(
                    200,
                    JSONObject()
                        .put("success", true)
                        .put(
                            "data",
                            JSONObject()
                                .put("status", HikarinagiStatuses.COMPLETED)
                                .put("time_to_finish_minutes", malformed),
                        ),
                )
            }
            val result = PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 0)
            assertEquals(HikarinagiStatuses.COMPLETED, result.status)
            assertNull(result.timeToFinishMinutes)
            assertFalse(result.timeToFinishConfirmed)
            assertNull(PlayStatusService.writeHikarinagiStatus(context, "gal-1", HikarinagiStatuses.COMPLETED))
        }
    }

    @Test
    fun cancellationPropagatesFromPlaytimeWriteAndDeleteApis() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_valid", "hkn_refresh", future))
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_valid", "nm_refresh", future))

        val cancelled = CancellationException("cancelled playtime op")
        testHttpRoundTrip = { _, _, _, _ -> throw cancelled }

        val hknFailure = assertThrows(CancellationException::class.java) {
            PlayStatusService.writeHikarinagiPlaytime(context, "gal-1", 60)
        }
        assertSame(cancelled, hknFailure)

        val nmWriteFailure = assertThrows(CancellationException::class.java) {
            PlayStatusService.writeNextMoePlaytime(context, "207379", 60)
        }
        assertSame(cancelled, nmWriteFailure)

        val nmDeleteFailure = assertThrows(CancellationException::class.java) {
            PlayStatusService.deleteNextMoePlaytime(context, "207379")
        }
        assertSame(cancelled, nmDeleteFailure)
    }

    @Test
    fun sameTargetRemoteOperationsSerializeAcrossThreadsWhileDifferentTargetsStayConcurrent() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_valid", "nm_refresh", future))
        assertTrue(HikarinagiAuthStore.saveTokens(context, "hkn_valid", "hkn_refresh", future))

        val events = Collections.synchronizedList(mutableListOf<String>())
        val putEntered = CountDownLatch(1)
        val allowPutFinish = CountDownLatch(1)
        val otherWorkEntered = CountDownLatch(1)
        val sameTargetActive = AtomicInteger(0)
        val overlapDetected = AtomicInteger(0)

        testHttpRoundTrip = { url, method, _, _ ->
            when {
                url.endsWith("/v2/me/playtimes/207379") && method == "PUT" -> {
                    if (sameTargetActive.incrementAndGet() > 1) overlapDetected.incrementAndGet()
                    events.add("put_start")
                    putEntered.countDown()
                    assertTrue(allowPutFinish.await(5, TimeUnit.SECONDS))
                    events.add("put_end")
                    sameTargetActive.decrementAndGet()
                    HttpJsonResult(200, JSONObject().put("object", "playtime").put("minutes", 600))
                }
                url.endsWith("/v2/me/work-records/207379") && method == "GET" -> {
                    if (sameTargetActive.incrementAndGet() > 1) overlapDetected.incrementAndGet()
                    events.add("get_start")
                    events.add("get_end")
                    sameTargetActive.decrementAndGet()
                    HttpJsonResult(
                        200,
                        JSONObject()
                            .put("object", "work_record")
                            .put("work_state", JSONObject().put("state", "doing"))
                            .put("playtime", JSONObject().put("minutes", 600)),
                    )
                }
                url.endsWith("/v2/me/playtimes/207379") && method == "DELETE" -> {
                    if (sameTargetActive.incrementAndGet() > 1) overlapDetected.incrementAndGet()
                    events.add("delete_start")
                    events.add("delete_end")
                    sameTargetActive.decrementAndGet()
                    HttpJsonResult(204, null)
                }
                url.endsWith("/v2/me/work-records/999999") && method == "GET" -> {
                    otherWorkEntered.countDown()
                    HttpJsonResult(
                        200,
                        JSONObject()
                            .put("object", "work_record")
                            .put("work_state", JSONObject().put("state", "wish"))
                            .put("playtime", JSONObject.NULL),
                    )
                }
                else -> HttpJsonResult(404, null)
            }
        }

        val failure = AtomicReference<Throwable?>(null)
        val putThread = Thread {
            runCatching { PlayStatusService.writeNextMoePlaytime(context, "207379", 600) }
                .onFailure { failure.compareAndSet(null, it) }
        }
        putThread.start()
        assertTrue(putEntered.await(5, TimeUnit.SECONDS))

        // 不同作品 ID 的读取不得被同一来源的其它作品阻塞
        val otherThread = Thread {
            runCatching { PlayStatusService.readNextMoeStatus(context, "999999") }
                .onFailure { failure.compareAndSet(null, it) }
        }
        otherThread.start()
        assertTrue(otherWorkEntered.await(5, TimeUnit.SECONDS))
        otherThread.join(5_000)

        // 同一作品的 GET 与 DELETE 必须严格排在在途 PUT 完成之后，杜绝并发重排
        val getThread = Thread {
            runCatching { PlayStatusService.readNextMoeStatus(context, "207379") }
                .onFailure { failure.compareAndSet(null, it) }
        }
        val deleteThread = Thread {
            runCatching { PlayStatusService.deleteNextMoePlaytime(context, "207379") }
                .onFailure { failure.compareAndSet(null, it) }
        }
        getThread.start()
        deleteThread.start()
        // 等待两个等待线程进入锁队列，确认在 PUT 放行前均未发出 HTTP 请求
        val waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while ((getThread.state != Thread.State.WAITING || deleteThread.state != Thread.State.WAITING) &&
            System.nanoTime() < waitDeadline
        ) {
            Thread.sleep(10)
        }
        assertEquals(listOf("put_start"), events.toList())

        allowPutFinish.countDown()
        putThread.join(5_000)
        getThread.join(5_000)
        deleteThread.join(5_000)

        assertNull(failure.get())
        assertEquals(0, overlapDetected.get())
        assertEquals("put_start", events[0])
        assertEquals("put_end", events[1])
        assertEquals(6, events.size)
        // 验证每个操作均完整闭环（start 紧接同操作 end），不存在交错执行
        assertTrue(
            (events[2] == "get_start" && events[3] == "get_end" && events[4] == "delete_start" && events[5] == "delete_end") ||
                (events[2] == "delete_start" && events[3] == "delete_end" && events[4] == "get_start" && events[5] == "get_end"),
        )
    }

    @Test
    fun readNextMoeStatusFallsBackToWorkStatesOnMergeEndpointDegradationOnly() {
        val future = System.currentTimeMillis() + 3_600_000L
        assertTrue(NextMoeAuthStore.saveTokens(context, "nm_valid", "nm_refresh", future))

        // 1. work-records 返回 503 或 200 非 JSON 时，自动降级读取独立 work-states，保留五态与 completion，
        // 并置 playtimeConfirmed = false 保持无时长证据下的上传禁用
        for (degraded in listOf(HttpJsonResult(503, null), HttpJsonResult(200, null))) {
            val urls = mutableListOf<String>()
            testHttpRoundTrip = { url, method, _, _ ->
                urls.add("$method $url")
                when {
                    url.contains("/v2/me/work-records/207379") -> degraded
                    url.contains("/v2/me/work-states/207379") -> HttpJsonResult(
                        200,
                        JSONObject().put("state", "doing").put("completion", "main"),
                    )
                    else -> HttpJsonResult(404, null)
                }
            }
            val status = PlayStatusService.readNextMoeStatus(context, "207379")
            assertEquals(
                PlayStatusService.NextMoeStatus(
                    exists = true,
                    state = "doing",
                    completion = "main",
                    playtimeMinutes = null,
                    playtimeMalformed = false,
                    playtimeConfirmed = false,
                ),
                status,
            )
            assertEquals(2, urls.size)
            assertTrue(urls[0].contains("/v2/me/work-records/207379"))
            assertTrue(urls[1].contains("/v2/me/work-states/207379"))
        }

        // 2. work-records 503 且降级 work-states 返回 404 NOT_FOUND：归一未标记五态且 playtimeConfirmed = false
        testHttpRoundTrip = { url, _, _, _ ->
            when {
                url.contains("/v2/me/work-records/207379") -> HttpJsonResult(503, null)
                url.contains("/v2/me/work-states/207379") -> HttpJsonResult(404, JSONObject().put("code", "NOT_FOUND"))
                else -> HttpJsonResult(404, null)
            }
        }
        val unmarkedFallback = PlayStatusService.readNextMoeStatus(context, "207379")
        assertFalse(unmarkedFallback.exists)
        assertNull(unmarkedFallback.state)
        assertNull(unmarkedFallback.playtimeMinutes)
        assertFalse(unmarkedFallback.playtimeConfirmed)

        // 3. 离线传输错误（status = 0）或确定性业务错误（401/403/429/404 JSON NOT_FOUND）不得发多余降级请求
        for ((resp, expectedErr) in listOf(
            HttpJsonResult(0, null) to PlayStatusError.NEXTMOE_NETWORK,
            HttpJsonResult(404, JSONObject().put("code", "NOT_FOUND")) to PlayStatusError.NEXTMOE_SUBJECT_NOT_FOUND,
            HttpJsonResult(429, null) to PlayStatusError.NEXTMOE_RATE_LIMITED,
        )) {
            var calls = 0
            testHttpRoundTrip = { _, _, _, _ ->
                calls++
                resp
            }
            assertEquals(
                expectedErr,
                assertThrows(PlayStatusException::class.java) {
                    PlayStatusService.readNextMoeStatus(context, "207379")
                }.error,
            )
            assertEquals(1, calls)
        }
    }
}
