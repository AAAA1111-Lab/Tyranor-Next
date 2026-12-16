package com.core.engine

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import com.core.diagnostics.DiagnosticContext
import com.core.diagnostics.DiagnosticDetails
import java.util.concurrent.ConcurrentHashMap

/**
 * 内置引擎宿主启动前的方向对齐蹦床（运行在主进程、独立无亲和力任务、纯黑无历史）。
 *
 * 当当前物理显示尚未与目标单向横屏（`0` / `8`）一致时，先以静态清单方向 `landscape` 或
 * `reverseLandscape` 完成旋转，待显示方向与横屏尺寸就位后再无动画拉起清单声明 `locked` 的宿主，
 * 避免宿主在错误方向进入 `onCreate()` 后再被异步旋转 180°（防止 Artemis 二次翻转、Siglus
 * 同步初始化期间首帧倒置以及 Kirikiroid2 弹窗期延迟旋转崩溃）。
 */
open class PlayerOrientationTrampolineActivity : Activity() {
    protected open val expectedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

    private val mainHandler = Handler(Looper.getMainLooper())
    private var targetIntent: Intent? = null
    private var handoffToken: String? = null
    private var outcomeToken: String? = null
    private var resumed = false
    private var forwarded = false
    private var forwardScheduled = false
    private var fallbackExtended = false
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var layoutListener: View.OnLayoutChangeListener? = null

    private val forwardOnFrame = Runnable {
        forwardScheduled = false
        if (resumed && !forwarded && !isFinishing && !isDestroyed && isReadyToForward()) {
            forwardNow()
        }
    }

    private val fallbackForward = object : Runnable {
        override fun run() {
            if (!resumed || forwarded || isFinishing || isDestroyed) return
            if (!isReadyToForward() && !fallbackExtended) {
                fallbackExtended = true
                Log.w(
                    TAG,
                    "Display not aligned after ${FALLBACK_TIMEOUT_MS}ms for expectedOrientation=$expectedOrientation; " +
                        "extending wait by ${FALLBACK_EXTENSION_MS}ms",
                )
                mainHandler.postDelayed(this, FALLBACK_EXTENSION_MS)
                return
            }
            if (!isReadyToForward()) {
                Log.w(
                    TAG,
                    "Display still not aligned after ${FALLBACK_TIMEOUT_MS + FALLBACK_EXTENSION_MS}ms " +
                        "for expectedOrientation=$expectedOrientation; forcing forward",
                )
            }
            forwardNow()
        }
    }

    private val postForwardFinish = Runnable {
        if (forwarded && !isFinishing && !isDestroyed) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                window?.attributes?.let { attrs ->
                    attrs.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    window?.attributes = attrs
                }
            }
        }
        if (savedInstanceState?.getBoolean(STATE_FORWARDED) == true) {
            forwarded = true
            finish()
            return
        }
        val token = intent.handoffToken()
        val currentOutcomeToken = intent.outcomeToken()
        val target = extractTargetIntent(intent)
        if (target == null) {
            clearPendingHandoff(token)
            notifyForwardOutcome(currentOutcomeToken, ForwardOutcome.FAILED)
            finish()
            return
        }
        targetIntent = target
        handoffToken = token
        outcomeToken = currentOutcomeToken
        markActiveHandoff(token)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isFinishing || isDestroyed) {
            val incomingToken = intent.handoffToken()
            val incomingOutcomeToken = intent.outcomeToken()
            clearPendingHandoff(incomingToken)
            val outcomeConsumed = notifyForwardOutcome(incomingOutcomeToken, ForwardOutcome.FAILED)
            if (!outcomeConsumed && extractTargetIntent(intent) != null) {
                runCatching { notifyForwardFailed() }
            }
            return
        }
        val oldToken = handoffToken
        val oldOutcomeToken = outcomeToken
        val next = extractTargetIntent(intent)
        if (next == null) {
            if (!forwarded) {
                clearPendingHandoff(oldToken)
                notifyForwardOutcome(oldOutcomeToken, ForwardOutcome.CANCELLED)
            } else {
                clearActiveHandoff(oldToken)
            }
            val incomingToken = intent.handoffToken()
            val incomingOutcomeToken = intent.outcomeToken()
            clearPendingHandoff(incomingToken)
            if (incomingOutcomeToken != oldOutcomeToken) {
                notifyForwardOutcome(incomingOutcomeToken, ForwardOutcome.FAILED)
            }
            finish()
            return
        }
        setIntent(intent)
        val newToken = intent.handoffToken()
        val newOutcomeToken = intent.outcomeToken()
        if (oldToken != null && oldToken != newToken) {
            if (!forwarded) {
                clearPendingHandoff(oldToken)
            } else {
                clearActiveHandoff(oldToken)
            }
        }
        if (oldOutcomeToken != null && oldOutcomeToken != newOutcomeToken && !forwarded) {
            notifyForwardOutcome(oldOutcomeToken, ForwardOutcome.CANCELLED)
        }
        mainHandler.removeCallbacks(postForwardFinish)
        forwarded = false
        targetIntent = next
        handoffToken = newToken
        outcomeToken = newOutcomeToken
        markActiveHandoff(newToken)
        cleanupWaiters()
        if (resumed) {
            registerWaiters()
            tryScheduleForward()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (forwarded) {
            finish()
            return
        }
        registerWaiters()
        tryScheduleForward()
    }

    override fun onPause() {
        resumed = false
        cleanupWaiters()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (forwarded && !isFinishing && !isDestroyed) {
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FORWARDED, forwarded)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        tryScheduleForward()
    }

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        val token = handoffToken
        val currentOutcomeToken = outcomeToken
        if (!forwarded && isChangingConfigurations) {
            if (!token.isNullOrEmpty()) {
                markPendingHandoff(token)
            }
            clearActiveHandoff(token)
        } else if (!forwarded) {
            clearPendingHandoff(token)
            notifyForwardOutcome(currentOutcomeToken, ForwardOutcome.CANCELLED)
        } else {
            clearActiveHandoff(token)
        }
        resumed = false
        forwarded = true
        cleanupWaiters()
        mainHandler.removeCallbacks(postForwardFinish)
        super.onDestroy()
    }

    private fun extractTargetIntent(source: Intent?): Intent? {
        if (source == null) return null
        val target = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                source.getParcelableExtra(EXTRA_TARGET_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                source.getParcelableExtra<Intent>(EXTRA_TARGET_INTENT)
            }
        }.getOrNull() ?: return null
        return target.takeIf {
            it.selector == null &&
                it.component?.packageName == packageName &&
                !isTrampolineClassName(it.component?.className)
        }
    }

    private fun Intent?.handoffToken(): String? =
        runCatching { this?.getStringExtra(EXTRA_HANDOFF_TOKEN) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    private fun Intent?.outcomeToken(): String? =
        runCatching { this?.getStringExtra(EXTRA_OUTCOME_TOKEN) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    private fun registerWaiters() {
        cleanupWaiters()
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = tryScheduleForward()
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) = tryScheduleForward()
        }
        val manager = runCatching { getSystemService(DisplayManager::class.java) }.getOrNull()
        if (manager != null && runCatching { manager.registerDisplayListener(listener, mainHandler) }.isSuccess) {
            displayManager = manager
            displayListener = listener
        }
        val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> tryScheduleForward() }
        window?.decorView?.let { decor ->
            decor.addOnLayoutChangeListener(onLayout)
            layoutListener = onLayout
        }
        mainHandler.postDelayed(fallbackForward, FALLBACK_TIMEOUT_MS)
    }

    private fun isReadyToForward(): Boolean {
        if (isInMultiWindowMode) return true
        if (!EnginePlayerOrientation.isDisplayAligned(this, expectedOrientation)) return false
        val decor = window?.decorView ?: return false
        return EnginePlayerOrientation.isLandscapeDimensions(decor.width, decor.height) == true
    }

    private fun tryScheduleForward() {
        if (!resumed || forwarded || forwardScheduled || isFinishing || isDestroyed) return
        if (!isReadyToForward()) return
        forwardScheduled = true
        val decor = window?.decorView
        if (decor != null) {
            decor.postOnAnimation(forwardOnFrame)
        } else {
            forwardNow()
        }
    }

    private fun forwardNow() {
        if (forwarded) return
        forwarded = true
        cleanupWaiters()
        val token = handoffToken
        val currentOutcomeToken = outcomeToken
        val target = targetIntent ?: run {
            clearPendingHandoff(token)
            notifyForwardOutcome(currentOutcomeToken, ForwardOutcome.FAILED)
            finish()
            return
        }
        try {
            val noAnim = ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()
            startActivity(target, noAnim)
            if (!token.isNullOrEmpty()) {
                markPendingHandoff(token)
            }
            clearActiveHandoff(token)
            notifyForwardOutcome(currentOutcomeToken, ForwardOutcome.FORWARDED)
            mainHandler.postDelayed(postForwardFinish, POST_FORWARD_FINISH_DELAY_MS)
        } catch (failure: RuntimeException) {
            try {
                Log.w(TAG, "Forwarding player launch intent failed", failure)
                runCatching {
                    EngineHostDiagnostic.ENGINE_STARTUP_FAILED.record(
                        DiagnosticContext.fromIntent(target),
                        DiagnosticDetails.fromException(failure),
                    )
                }
                val outcomeConsumed = notifyForwardOutcome(currentOutcomeToken, ForwardOutcome.FAILED)
                if (!outcomeConsumed) {
                    runCatching {
                        notifyForwardFailed()
                    }
                }
            } finally {
                clearPendingHandoff(token)
                finish()
            }
        }
    }

    private fun cleanupWaiters() {
        forwardScheduled = false
        fallbackExtended = false
        mainHandler.removeCallbacks(fallbackForward)
        window?.decorView?.let { decor ->
            decor.removeCallbacks(forwardOnFrame)
            layoutListener?.let { decor.removeOnLayoutChangeListener(it) }
        }
        layoutListener = null
        val manager = displayManager
        val listener = displayListener
        displayManager = null
        displayListener = null
        if (manager != null && listener != null) {
            runCatching { manager.unregisterDisplayListener(listener) }
        }
    }

    enum class ForwardOutcome { FORWARDED, FAILED, CANCELLED }

    fun interface ForwardFailureListener {
        fun onForwardFailed()
    }

    fun interface ForwardOutcomeListener {
        fun onOutcome(outcome: ForwardOutcome)
    }

    companion object {
        private const val TAG = "OrientationTrampoline"
        internal const val EXTRA_TARGET_INTENT = "com.core.engine.EXTRA_TARGET_INTENT"
        internal const val EXTRA_HANDOFF_TOKEN = "com.core.engine.EXTRA_HANDOFF_TOKEN"
        internal const val EXTRA_OUTCOME_TOKEN = "com.core.engine.EXTRA_OUTCOME_TOKEN"
        private const val STATE_FORWARDED = "com.core.engine.TRAMPOLINE_FORWARDED"
        const val FALLBACK_TIMEOUT_MS = 450L
        const val FALLBACK_EXTENSION_MS = 250L
        private const val POST_FORWARD_FINISH_DELAY_MS = 1_500L
        internal const val PENDING_START_GRACE_NS = 1_500_000_000L
        internal const val ACTIVE_HANDOFF_MAX_NS = 5_000_000_000L

        private val TRAMPOLINE_CLASS_NAMES = setOf(
            PlayerOrientationTrampolineActivity::class.java.name,
            LandscapeLaunchActivity::class.java.name,
            ReverseLandscapeLaunchActivity::class.java.name,
        )

        @Volatile
        private var forwardFailureListener: ForwardFailureListener? = null

        @JvmStatic
        fun setForwardFailureListener(listener: ForwardFailureListener?) {
            forwardFailureListener = listener
        }

        @JvmStatic
        fun notifyForwardFailed() {
            runCatching { forwardFailureListener?.onForwardFailed() }
        }

        private val forwardOutcomeListeners = ConcurrentHashMap<String, ForwardOutcomeListener>()

        @JvmStatic
        fun registerForwardOutcomeListener(token: String, listener: ForwardOutcomeListener) {
            if (token.isEmpty()) return
            forwardOutcomeListeners[token] = listener
        }

        @JvmStatic
        fun unregisterForwardOutcomeListener(token: String) {
            if (token.isEmpty()) return
            forwardOutcomeListeners.remove(token)
        }

        internal fun notifyForwardOutcome(token: String?, outcome: ForwardOutcome): Boolean {
            if (token.isNullOrEmpty()) return false
            val listener = forwardOutcomeListeners.remove(token) ?: return false
            runCatching { listener.onOutcome(outcome) }
                .onFailure { failure ->
                    runCatching { Log.w(TAG, "ForwardOutcomeListener failed", failure) }
                }
            return true
        }

        private val pendingHandoffs = ConcurrentHashMap<String, Long>()
        private val activeHandoffTokens = ConcurrentHashMap<String, Long>()

        internal fun isTrampolineClassName(className: String?): Boolean =
            className != null && className in TRAMPOLINE_CLASS_NAMES

        internal fun trampolineClassForOrientation(orientation: Int): Class<out PlayerOrientationTrampolineActivity> =
            if (EnginePlayerOrientation.normalizeLandscapeOrientation(orientation) ==
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            ) {
                ReverseLandscapeLaunchActivity::class.java
            } else {
                LandscapeLaunchActivity::class.java
            }

        @JvmStatic
        @JvmOverloads
        fun markPendingHandoff(token: String, nowNanos: Long = System.nanoTime()) {
            if (token.isEmpty()) return
            pendingHandoffs[token] = nowNanos
        }

        internal fun markActiveHandoff(token: String?, nowNanos: Long = System.nanoTime()) {
            if (token.isNullOrEmpty()) return
            activeHandoffTokens[token] = nowNanos
        }

        internal fun clearActiveHandoff(token: String?) {
            if (token.isNullOrEmpty()) return
            activeHandoffTokens.remove(token)
        }

        @JvmStatic
        fun clearPendingHandoff(token: String?) {
            if (token.isNullOrEmpty()) return
            activeHandoffTokens.remove(token)
            pendingHandoffs.remove(token)
        }

        @JvmStatic
        @JvmOverloads
        fun hasPendingHandoff(nowNanos: Long = System.nanoTime()): Boolean {
            var active = false
            if (activeHandoffTokens.isNotEmpty()) {
                val activeIterator = activeHandoffTokens.entries.iterator()
                while (activeIterator.hasNext()) {
                    val entry = activeIterator.next()
                    if (nowNanos - entry.value < ACTIVE_HANDOFF_MAX_NS) {
                        active = true
                    } else {
                        activeHandoffTokens.remove(entry.key, entry.value)
                    }
                }
            }
            if (active) return true
            if (pendingHandoffs.isEmpty()) return false
            var pending = false
            val iterator = pendingHandoffs.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowNanos - entry.value < PENDING_START_GRACE_NS) {
                    pending = true
                } else {
                    pendingHandoffs.remove(entry.key, entry.value)
                }
            }
            return pending
        }

        internal fun shouldSkipWrapping(
            targetClassName: String?,
            targetPackageName: String?,
            expectedPackageName: String?,
            hasSelector: Boolean,
        ): Boolean =
            hasSelector ||
                expectedPackageName.isNullOrEmpty() ||
                targetPackageName.isNullOrEmpty() ||
                targetPackageName != expectedPackageName ||
                targetClassName.isNullOrEmpty() ||
                isTrampolineClassName(targetClassName)

        internal fun resolveInMultiWindowMode(
            context: Context,
            inMultiWindowMode: Boolean? = null,
        ): Boolean =
            inMultiWindowMode ?: runCatching {
                EnginePlayerOrientation.findActivity(context)?.isInMultiWindowMode == true
            }.getOrDefault(false)

        /**
         * 当前物理显示已与目标横屏方向一致（或处于多窗口/自递归/跨包/带 selector 目标）时直接返回原 Intent；
         * 否则包装为对应静态横屏方向的独立无亲和力纯黑无历史蹦床 Intent。
         */
        @JvmStatic
        @JvmOverloads
        fun wrapIfNeeded(
            context: Context,
            targetIntent: Intent,
            targetOrientation: Int,
            handoffToken: String? = null,
            inMultiWindowMode: Boolean? = null,
            outcomeToken: String? = null,
        ): Intent {
            val component = targetIntent.component
            val expectedPackageName = runCatching { context.packageName }.getOrNull()
            val hasSelector = targetIntent.selector != null
            val multiWindow = resolveInMultiWindowMode(context, inMultiWindowMode)
            val normalized = EnginePlayerOrientation.normalizeLandscapeOrientation(targetOrientation)
            if (shouldSkipWrapping(
                    targetClassName = component?.className,
                    targetPackageName = component?.packageName,
                    expectedPackageName = expectedPackageName,
                    hasSelector = hasSelector,
                )
            ) {
                return targetIntent
            }
            targetIntent.putExtra(LaunchContract.ORIENTATION, normalized)
            if (multiWindow || EnginePlayerOrientation.isDisplayAligned(context, normalized)) {
                return targetIntent
            }
            return Intent(context, trampolineClassForOrientation(normalized)).apply {
                putExtra(EXTRA_TARGET_INTENT, targetIntent)
                if (!handoffToken.isNullOrEmpty()) {
                    putExtra(EXTRA_HANDOFF_TOKEN, handoffToken)
                }
                if (!outcomeToken.isNullOrEmpty()) {
                    putExtra(EXTRA_OUTCOME_TOKEN, outcomeToken)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        }
    }
}

class LandscapeLaunchActivity : PlayerOrientationTrampolineActivity() {
    override val expectedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
}

class ReverseLandscapeLaunchActivity : PlayerOrientationTrampolineActivity() {
    override val expectedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
}
