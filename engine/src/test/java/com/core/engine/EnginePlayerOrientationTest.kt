package com.core.engine

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EnginePlayerOrientationTest {
    private class StubActivity : Activity()

    private class StubMultiWindowActivity(private val multiWindow: Boolean) : Activity() {
        override fun isInMultiWindowMode(): Boolean = multiWindow
    }

    private class StubContextWrapper(private val wrapped: Context?) : ContextWrapper(null) {
        override fun getBaseContext(): Context? = wrapped
    }

    private class SelfLoopContextWrapper : ContextWrapper(null) {
        override fun getBaseContext(): Context = this
    }

    @Test
    fun normalizeLandscapeOrientationAcceptsOnlyConcreteLandscapeValues() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.normalizeLandscapeOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.normalizeLandscapeOrientation(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.normalizeLandscapeOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.normalizeLandscapeOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.normalizeLandscapeOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED),
        )
    }

    @Test
    fun landscapeOrientationForDisplayMapsBothPhoneAndTabletRotations() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.landscapeOrientationForDisplay(
                Configuration.ORIENTATION_LANDSCAPE,
                Surface.ROTATION_90,
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.landscapeOrientationForDisplay(
                Configuration.ORIENTATION_LANDSCAPE,
                Surface.ROTATION_270,
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.landscapeOrientationForDisplay(
                Configuration.ORIENTATION_LANDSCAPE,
                Surface.ROTATION_0,
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.landscapeOrientationForDisplay(
                Configuration.ORIENTATION_LANDSCAPE,
                Surface.ROTATION_180,
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.landscapeOrientationForDisplay(
                Configuration.ORIENTATION_PORTRAIT,
                Surface.ROTATION_270,
            ),
        )
    }

    @Test
    fun resolveLockedTargetPinsFourLevelPriority() {
        // 恢复 > 缓存 > Intent extra > 显示兜底；命中高优先档时不查询显示（惰性兜底）。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                cached = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when restored exists") },
            ),
        )
        // 恢复值同样归一化：非具体反向横屏一律落标准横屏（实例重建不得丢方向）。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                cached = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when restored exists") },
            ),
        )
        // 缓存 > extra：同一实例会话期保持已锁定方向。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = null,
                cached = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when cached exists") },
            ),
        )
        // extra > 显示兜底：extra 归一化（非反向值落标准横屏）。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = null,
                cached = null,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when intent extra exists") },
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = null,
                cached = null,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when intent extra exists") },
            ),
        )
        // 全缺 → 显示兜底（如未透传 extra 的直接拉起路径）。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLockedTarget(
                restored = null,
                cached = null,
                intentValue = null,
                displayFallback = { ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE },
            ),
        )
    }

    @Test
    fun resolveLockedCachesSessionAndIgnoresSubsequentExtrasOrDisplay() {
        val hostA = Any()
        val applied = mutableListOf<Int>()
        val locked = EnginePlayerOrientation.lockOnCreate(
            key = hostA,
            restored = null,
            intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            displayFallback = { error("displayFallback must not be consulted when intent extra exists") },
            applySetter = { applied += it },
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, locked)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE), applied)

        // 同一实例再次解析时优先读缓存，忽略后续变化的 extra 与显示方向。
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(
                key = hostA,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when session is cached") },
            ),
        )

        // 首次直接走 resolveLocked 也会写入缓存并保持会话一致。
        val hostB = Any()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(
                key = hostB,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { error("displayFallback must not be consulted when intent extra exists") },
            ),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(
                key = hostB,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                displayFallback = { ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE },
            ),
        )
    }

    @Test
    fun saveLockedStateRoundTripsThroughLockOnCreateOverIntentExtra() {
        val originalHost = Any()
        EnginePlayerOrientation.lockOnCreate(
            key = originalHost,
            restored = null,
            intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            displayFallback = { ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE },
            applySetter = {},
        )
        val savedBundle = mutableMapOf<String, Int>()
        val savedOrientation = EnginePlayerOrientation.saveLockedState(
            key = originalHost,
            intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            displayFallback = { error("displayFallback must not be consulted when cached exists") },
            writeState = { k, v -> savedBundle[k] = v },
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, savedOrientation)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            savedBundle[EnginePlayerOrientation.STATE_LOCKED_ORIENTATION],
        )

        // 模拟配置变更后新 Activity 实例恢复：恢复态优先于 Intent extra。
        val recreatedHost = Any()
        val appliedAfterRestore = mutableListOf<Int>()
        val restored = EnginePlayerOrientation.lockOnCreate(
            key = recreatedHost,
            restored = savedBundle[EnginePlayerOrientation.STATE_LOCKED_ORIENTATION],
            intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            displayFallback = { error("displayFallback must not be consulted when restored exists") },
            applySetter = { appliedAfterRestore += it },
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, restored)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE), appliedAfterRestore)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(
                key = recreatedHost,
                intentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                displayFallback = { ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE },
            ),
        )
    }

    @Test
    fun syncAndRefreshOnNewIntentMutateRealCacheOnlyWhenRelaunching() {
        val host = Any()
        EnginePlayerOrientation.lockOnCreate(
            key = host,
            restored = null,
            intentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            displayFallback = { ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE },
            applySetter = {},
        )

        // 同会话再派发（relaunchNeeded=false）：保留旧锁并透传给 incoming Intent，不覆写缓存。
        val forwardedExtras = mutableMapOf<String, Int>()
        val kept = EnginePlayerOrientation.syncOnNewIntent(
            key = host,
            relaunchNeeded = false,
            activeIntentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            newIntentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            displayFallback = { error("displayFallback must not be consulted when cached exists") },
            forwardExtra = { k, v -> forwardedExtras[k] = v },
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, kept)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            forwardedExtras[LaunchContract.ORIENTATION],
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(host, null) { ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE },
        )

        // 切换游戏需重建（relaunchNeeded=true）：真实改写缓存为新 Intent extra 归一化值，不依赖旧缓存。
        val switchedExtras = mutableMapOf<String, Int>()
        val refreshed = EnginePlayerOrientation.syncOnNewIntent(
            key = host,
            relaunchNeeded = true,
            activeIntentValue = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            newIntentValue = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            displayFallback = { error("displayFallback must not be consulted when new extra exists") },
            forwardExtra = { k, v -> switchedExtras[k] = v },
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, refreshed)
        assertTrue(switchedExtras.isEmpty())
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(host, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            },
        )

        // 新 Intent 非具体横屏值落标准横屏；缺 extra 时忽略旧缓存并走显示兜底刷新缓存。
        EnginePlayerOrientation.refreshOnNewIntent(
            key = host,
            intentValue = null,
            displayFallback = { ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE },
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(host, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            },
        )
        EnginePlayerOrientation.refreshOnNewIntent(
            key = host,
            intentValue = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            displayFallback = { error("displayFallback must not be consulted when new extra exists") },
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            EnginePlayerOrientation.resolveLocked(host, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            },
        )
    }

    @Test
    fun applyOrientationSafelyFallsBackToStandardLandscapeBeforeGivingUp() {
        // 反向横屏锁定抛 RuntimeException 时，二次退回标准横屏锁定，避免窗口留在清单 locked 状态。
        val attempts = mutableListOf<Int>()
        val swallowed = mutableListOf<Pair<Int, RuntimeException>>()
        val exhausted = mutableListOf<Int>()
        val reverseFailure = IllegalStateException("reverse rejected")
        val applied = EnginePlayerOrientation.applyOrientationSafely(
            orientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            setter = { target ->
                attempts += target
                if (target == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                    throw reverseFailure
                }
            },
            onSwallowed = { orientation, failure -> swallowed += orientation to failure },
            onAllAttemptsFailed = { target -> exhausted += target },
        )
        assertTrue(applied)
        assertTrue(exhausted.isEmpty())
        assertEquals(
            listOf(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ),
            attempts,
        )
        assertEquals(1, swallowed.size)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, swallowed[0].first)
        assertSame(reverseFailure, swallowed[0].second)
    }

    @Test
    fun applyOrientationSafelySwallowsOnlyRuntimeExceptions() {
        // 反向与兜底均因受限窗口抛 RuntimeException 时都吞掉且触发全失败回调，不阻断启动；标准横屏失败不重复自试。
        val bothAttempts = mutableListOf<Int>()
        val bothSwallowed = mutableListOf<Int>()
        val bothExhausted = mutableListOf<Int>()
        val bothApplied = EnginePlayerOrientation.applyOrientationSafely(
            orientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            setter = { target ->
                bothAttempts += target
                throw IllegalStateException("restricted window: $target")
            },
            onSwallowed = { orientation, _ -> bothSwallowed += orientation },
            onAllAttemptsFailed = { target -> bothExhausted += target },
        )
        assertFalse(bothApplied)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE), bothExhausted)
        assertEquals(
            listOf(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ),
            bothAttempts,
        )
        assertEquals(
            listOf(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ),
            bothSwallowed,
        )

        val landscapeAttempts = mutableListOf<Int>()
        val runtime = IllegalStateException("restricted window")
        var landscapeSwallowed: Throwable? = null
        val landscapeExhausted = mutableListOf<Int>()
        val landscapeApplied = EnginePlayerOrientation.applyOrientationSafely(
            orientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            setter = { target ->
                landscapeAttempts += target
                throw runtime
            },
            onSwallowed = { orientation, failure ->
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, orientation)
                landscapeSwallowed = failure
            },
            onAllAttemptsFailed = { target -> landscapeExhausted += target },
        )
        assertFalse(landscapeApplied)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE), landscapeExhausted)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE), landscapeAttempts)
        assertSame(runtime, landscapeSwallowed)

        // Error（包括回退尝试中抛出的 Error）必须原样传播，不掩盖进程级错误。
        var consulted = false
        val fatal = OutOfMemoryError("do not swallow")
        try {
            EnginePlayerOrientation.applyOrientationSafely(
                orientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                setter = { throw fatal },
                onSwallowed = { _, _ -> consulted = true },
            )
            fail("Expected OutOfMemoryError to propagate")
        } catch (caught: OutOfMemoryError) {
            assertSame(fatal, caught)
            assertFalse(consulted)
        }

        val fallbackFatal = OutOfMemoryError("fatal on fallback")
        try {
            EnginePlayerOrientation.applyOrientationSafely(
                orientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                setter = { target ->
                    if (target == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                        throw IllegalStateException("primary runtime")
                    }
                    throw fallbackFatal
                },
                onSwallowed = { _, _ -> },
            )
            fail("Expected OutOfMemoryError from fallback to propagate")
        } catch (caught: OutOfMemoryError) {
            assertSame(fallbackFatal, caught)
        }
    }

    @Test
    fun displayAlignmentAndTrampolineSelectionMatchPhoneAndTabletRotations() {
        assertFalse(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = false,
                displayRotation = Surface.ROTATION_0,
            ),
        )
        assertFalse(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_90,
            ),
        )
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_270,
            ),
        )
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_90,
            ),
        )
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_180,
            ),
        )
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_0,
            ),
        )
        assertFalse(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                isDisplayLandscape = false,
                displayRotation = Surface.ROTATION_90,
            ),
        )
        assertFalse(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = true,
                displayRotation = Surface.ROTATION_0,
            ),
        )

        assertEquals(
            LandscapeLaunchActivity::class.java,
            PlayerOrientationTrampolineActivity.trampolineClassForOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
        )
        assertEquals(
            ReverseLandscapeLaunchActivity::class.java,
            PlayerOrientationTrampolineActivity.trampolineClassForOrientation(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
        )
        assertEquals(
            LandscapeLaunchActivity::class.java,
            PlayerOrientationTrampolineActivity.trampolineClassForOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
        )
        assertNull(EnginePlayerOrientation.isLandscapeDimensions(0, 0))
        assertEquals(false, EnginePlayerOrientation.isLandscapeDimensions(1080, 2400))
        assertEquals(true, EnginePlayerOrientation.isLandscapeDimensions(1080, 1080))
        assertEquals(true, EnginePlayerOrientation.isLandscapeDimensions(2400, 1080))
    }

    @Test
    fun pendingHandoffTracksInFlightTrampolineAndExpiresAfterGraceWindow() {
        val token = "ethornell-handoff-test"
        val startNanos = 10_000_000_000L
        try {
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos))
            PlayerOrientationTrampolineActivity.markPendingHandoff(token, startNanos)
            assertTrue(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 500_000_000L))
            assertFalse(
                PlayerOrientationTrampolineActivity.hasPendingHandoff(
                    startNanos + PlayerOrientationTrampolineActivity.PENDING_START_GRACE_NS,
                ),
            )
            PlayerOrientationTrampolineActivity.markPendingHandoff(token, startNanos)
            PlayerOrientationTrampolineActivity.clearPendingHandoff(token)
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))
        } finally {
            PlayerOrientationTrampolineActivity.clearPendingHandoff(token)
        }
    }

    @Test
    fun activeHandoffTokensTrackExpiryCleanupAndRefreshPendingGraceWindow() {
        val token = "ethornell-active-handoff-test"
        val startNanos = 20_000_000_000L
        try {
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos))
            PlayerOrientationTrampolineActivity.markActiveHandoff(token, startNanos)
            assertTrue(
                PlayerOrientationTrampolineActivity.hasPendingHandoff(
                    startNanos + PlayerOrientationTrampolineActivity.ACTIVE_HANDOFF_MAX_NS - 1L,
                ),
            )
            // 超过 ACTIVE_HANDOFF_MAX_NS 后自动过期并清理，避免非终止 onPause 永久锁死门禁。
            assertFalse(
                PlayerOrientationTrampolineActivity.hasPendingHandoff(
                    startNanos + PlayerOrientationTrampolineActivity.ACTIVE_HANDOFF_MAX_NS,
                ),
            )
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))

            // 主动清理立即生效。
            PlayerOrientationTrampolineActivity.markActiveHandoff(token, startNanos)
            PlayerOrientationTrampolineActivity.clearActiveHandoff(token)
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))

            // 模拟 forwardNow() 成功：先刷新 pendingHandoffs 再移除 active，消除双表空窗并维持完整宽限窗口。
            val forwardNanos = startNanos + 300_000_000L
            PlayerOrientationTrampolineActivity.markActiveHandoff(token, startNanos)
            PlayerOrientationTrampolineActivity.markPendingHandoff(token, forwardNanos)
            PlayerOrientationTrampolineActivity.clearActiveHandoff(token)
            assertTrue(
                PlayerOrientationTrampolineActivity.hasPendingHandoff(
                    forwardNanos + PlayerOrientationTrampolineActivity.PENDING_START_GRACE_NS - 1L,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.hasPendingHandoff(
                    forwardNanos + PlayerOrientationTrampolineActivity.PENDING_START_GRACE_NS,
                ),
            )
        } finally {
            PlayerOrientationTrampolineActivity.clearPendingHandoff(token)
        }
    }

    @Test
    fun clearPendingHandoffRemovesBothActiveAndPendingEntriesForTargetToken() {
        val tokenA = "handoff-clear-a"
        val tokenB = "handoff-clear-b"
        val startNanos = 30_000_000_000L
        try {
            PlayerOrientationTrampolineActivity.markActiveHandoff(tokenA, startNanos)
            PlayerOrientationTrampolineActivity.markPendingHandoff(tokenA, startNanos)
            PlayerOrientationTrampolineActivity.markPendingHandoff(tokenB, startNanos)

            PlayerOrientationTrampolineActivity.clearPendingHandoff(tokenA)
            // tokenB 仍保留，tokenA 已被双表清除。
            assertTrue(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))

            PlayerOrientationTrampolineActivity.clearPendingHandoff(tokenB)
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))

            // 仅存在 activeHandoffTokens 时，clearPendingHandoff 同样清除。
            PlayerOrientationTrampolineActivity.markActiveHandoff(tokenA, startNanos)
            assertTrue(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))
            PlayerOrientationTrampolineActivity.clearPendingHandoff(tokenA)
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))
        } finally {
            PlayerOrientationTrampolineActivity.clearPendingHandoff(tokenA)
            PlayerOrientationTrampolineActivity.clearPendingHandoff(tokenB)
        }
    }

    @Test
    fun findActivityUnwrapsContextWrappersStopsAtCyclesDepthLimitAndNonActivities() {
        val activity = StubActivity()
        assertSame(activity, EnginePlayerOrientation.findActivity(activity))

        // 多层 ContextWrapper 解包。
        val wrappedThree = StubContextWrapper(StubContextWrapper(StubContextWrapper(activity)))
        assertSame(activity, EnginePlayerOrientation.findActivity(wrappedThree))

        // 自环 base === current 必须立即终止并返回 null。
        assertNull(EnginePlayerOrientation.findActivity(SelfLoopContextWrapper()))

        // 恰好 16 层包装仍可解出 Activity；超过 16 层（17 层）截断返回 null。
        var exactlySixteen: Context = activity
        repeat(16) { exactlySixteen = StubContextWrapper(exactlySixteen) }
        assertSame(activity, EnginePlayerOrientation.findActivity(exactlySixteen))

        val seventeen = StubContextWrapper(exactlySixteen)
        assertNull(EnginePlayerOrientation.findActivity(seventeen))

        // 非 Activity 与 null 返回 null。
        assertNull(EnginePlayerOrientation.findActivity(StubContextWrapper(null)))
        assertNull(EnginePlayerOrientation.findActivity(null))
    }

    @Test
    fun squareDisplayDimensionsAlignConsistentlyAcrossEngineAndTrampoline() {
        assertNull(EnginePlayerOrientation.isLandscapeDimensions(0, 0))
        assertNull(EnginePlayerOrientation.isLandscapeDimensions(1080, 0))
        assertEquals(false, EnginePlayerOrientation.isLandscapeDimensions(1080, 2400))
        assertEquals(true, EnginePlayerOrientation.isLandscapeDimensions(2400, 1080))
        assertEquals(true, EnginePlayerOrientation.isLandscapeDimensions(1080, 1080))
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                isDisplayLandscape = EnginePlayerOrientation.isLandscapeDimensions(1080, 1080) == true,
                displayRotation = Surface.ROTATION_0,
            ),
        )
        assertTrue(
            EnginePlayerOrientation.isDisplayAlignedWithTarget(
                targetOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                isDisplayLandscape = EnginePlayerOrientation.isLandscapeDimensions(1080, 1080) == true,
                displayRotation = Surface.ROTATION_180,
            ),
        )
    }

    @Test
    fun shouldSkipWrappingGuardsSelfRecursionPackageAndSelector() {
        val appPackage = "com.tyranor.next"
        val normalHost = "com.core.tyrano.TyranoActivity"

        // 自递归：三个蹦床类名均命中跳过。
        val trampolineTargets = listOf(
            PlayerOrientationTrampolineActivity::class.java.name,
            LandscapeLaunchActivity::class.java.name,
            ReverseLandscapeLaunchActivity::class.java.name,
        )
        trampolineTargets.forEach { className ->
            assertTrue(PlayerOrientationTrampolineActivity.isTrampolineClassName(className))
            assertTrue(
                PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                    targetClassName = className,
                    targetPackageName = appPackage,
                    expectedPackageName = appPackage,
                    hasSelector = false,
                ),
            )
        }
        assertFalse(PlayerOrientationTrampolineActivity.isTrampolineClassName(normalHost))
        assertFalse(PlayerOrientationTrampolineActivity.isTrampolineClassName(null))

        // 正常同包宿主且无 selector：允许继续写入方向 extra 并评估是否包装蹦床。
        assertFalse(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = appPackage,
                expectedPackageName = appPackage,
                hasSelector = false,
            ),
        )

        // 跨包与空包名均跳过包装（与 extractTargetIntent 对称）。
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = "com.other.app",
                expectedPackageName = appPackage,
                hasSelector = false,
            ),
        )
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = null,
                expectedPackageName = appPackage,
                hasSelector = false,
            ),
        )
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = "",
                expectedPackageName = appPackage,
                hasSelector = false,
            ),
        )
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = null,
                expectedPackageName = null,
                hasSelector = false,
            ),
        )
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = null,
                targetPackageName = appPackage,
                expectedPackageName = appPackage,
                hasSelector = false,
            ),
        )

        // 携带 selector 跳过包装。
        assertTrue(
            PlayerOrientationTrampolineActivity.shouldSkipWrapping(
                targetClassName = normalHost,
                targetPackageName = appPackage,
                expectedPackageName = appPackage,
                hasSelector = true,
            ),
        )
    }

    @Test
    fun resolveInMultiWindowModePrefersExplicitValueOverContextFallback() {
        val nonActivityContext = StubContextWrapper(null)
        assertTrue(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(nonActivityContext, true))
        assertFalse(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(nonActivityContext, false))
        assertFalse(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(nonActivityContext, null))

        // 显式参数优先于宿主 Activity 的 isInMultiWindowMode；缺省（null）时回退解包 Activity 判定多窗口跳过。
        val inMultiWindowActivity = StubMultiWindowActivity(multiWindow = true)
        val fullscreenActivity = StubMultiWindowActivity(multiWindow = false)
        assertTrue(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(fullscreenActivity, true))
        assertFalse(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(inMultiWindowActivity, false))
        assertTrue(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(inMultiWindowActivity, null))
        assertTrue(
            PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(
                StubContextWrapper(inMultiWindowActivity),
                null,
            ),
        )
        assertFalse(PlayerOrientationTrampolineActivity.resolveInMultiWindowMode(fullscreenActivity, null))
    }

    @Test
    fun forwardFailureListenerReceivesParameterlessNotificationsUntilCleared() {
        var count = 0
        try {
            PlayerOrientationTrampolineActivity.setForwardFailureListener {
                count += 1
            }
            PlayerOrientationTrampolineActivity.notifyForwardFailed()
            PlayerOrientationTrampolineActivity.notifyForwardFailed()
            assertEquals(2, count)

            PlayerOrientationTrampolineActivity.setForwardFailureListener(null)
            PlayerOrientationTrampolineActivity.notifyForwardFailed()
            assertEquals(2, count)
        } finally {
            PlayerOrientationTrampolineActivity.setForwardFailureListener(null)
        }
    }

    @Test
    fun forwardOutcomeListenerDeliversOnceUnregistersCleanlyAndSwallowsCallbackErrors() {
        val tokenSuccess = "outcome-success-token"
        val tokenFailure = "outcome-failure-token"
        val tokenCancelled = "outcome-cancelled-token"
        val tokenUnregistered = "outcome-unregistered-token"
        val tokenThrowing = "outcome-throwing-token"
        val successOutcomes = mutableListOf<PlayerOrientationTrampolineActivity.ForwardOutcome>()
        val failureOutcomes = mutableListOf<PlayerOrientationTrampolineActivity.ForwardOutcome>()
        val cancelledOutcomes = mutableListOf<PlayerOrientationTrampolineActivity.ForwardOutcome>()
        val unregisteredOutcomes = mutableListOf<PlayerOrientationTrampolineActivity.ForwardOutcome>()
        try {
            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(tokenSuccess) { outcome ->
                successOutcomes += outcome
            }
            assertTrue(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenSuccess,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                ),
            )
            // 触发一次后即自动移除，重复通知不再回调且返回 false。
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenSuccess,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertEquals(listOf(PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED), successOutcomes)

            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(tokenFailure) { outcome ->
                failureOutcomes += outcome
            }
            assertTrue(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenFailure,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenFailure,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                ),
            )
            assertEquals(listOf(PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED), failureOutcomes)

            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(tokenCancelled) { outcome ->
                cancelledOutcomes += outcome
            }
            assertTrue(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenCancelled,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.CANCELLED,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenCancelled,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertEquals(listOf(PlayerOrientationTrampolineActivity.ForwardOutcome.CANCELLED), cancelledOutcomes)

            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(tokenUnregistered) { outcome ->
                unregisteredOutcomes += outcome
            }
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenUnregistered)
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenUnregistered,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                ),
            )
            assertTrue(unregisteredOutcomes.isEmpty())

            // 未注册、空串与 null token 均返回 false 且安全无副作用。
            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener("") {
                fail("Empty token listener must not be registered")
            }
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    "never-registered-token",
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    "",
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    null,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.CANCELLED,
                ),
            )

            // 监听回调同步抛异常时不得向外传播，仍视为已消费返回 true（避免重复走全局失败提示），且监听已被移除。
            var throwCalls = 0
            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(tokenThrowing) {
                throwCalls += 1
                throw IllegalStateException("listener boom")
            }
            assertTrue(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenThrowing,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertFalse(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    tokenThrowing,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FAILED,
                ),
            )
            assertEquals(1, throwCalls)
        } finally {
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenSuccess)
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenFailure)
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenCancelled)
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenUnregistered)
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(tokenThrowing)
        }
    }

    @Test
    fun outcomeTokenIsDecoupledFromHandoffTokenAndDoesNotPolluteHasPendingHandoff() {
        val cmvsOutcomeToken = "cmvs-outcome-only-token"
        val startNanos = 40_000_000_000L
        val outcomes = mutableListOf<PlayerOrientationTrampolineActivity.ForwardOutcome>()
        try {
            assertFalse(
                PlayerOrientationTrampolineActivity.EXTRA_OUTCOME_TOKEN ==
                    PlayerOrientationTrampolineActivity.EXTRA_HANDOFF_TOKEN,
            )
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos))
            PlayerOrientationTrampolineActivity.registerForwardOutcomeListener(cmvsOutcomeToken) { outcome ->
                outcomes += outcome
            }
            // 注册/通知 outcomeToken 绝不写入 activeHandoffTokens / pendingHandoffs，不污染 Ethornell 门禁。
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 1L))
            assertTrue(
                PlayerOrientationTrampolineActivity.notifyForwardOutcome(
                    cmvsOutcomeToken,
                    PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED,
                ),
            )
            assertEquals(listOf(PlayerOrientationTrampolineActivity.ForwardOutcome.FORWARDED), outcomes)
            assertFalse(PlayerOrientationTrampolineActivity.hasPendingHandoff(startNanos + 2L))
        } finally {
            PlayerOrientationTrampolineActivity.unregisterForwardOutcomeListener(cmvsOutcomeToken)
        }
    }

    @Test
    fun applyOrientationSafelyNotifiesFallbackWhenReverseLandscapeRejected() {
        val fallbackApplied = mutableListOf<Int>()
        val applied = EnginePlayerOrientation.applyOrientationSafely(
            orientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            setter = { requested ->
                if (requested == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                    throw IllegalStateException("restricted window")
                }
            },
            onSwallowed = { _, _ -> },
            onFallbackSucceeded = { fallbackApplied += it },
        )
        assertTrue(applied)
        assertEquals(listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE), fallbackApplied)
    }
}
