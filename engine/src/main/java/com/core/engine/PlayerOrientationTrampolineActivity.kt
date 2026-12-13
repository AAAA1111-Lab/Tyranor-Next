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
import java.util.Collections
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
    private var resumed = false
    private var forwarded = false
    private var forwardScheduled = false
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var layoutListener: View.OnLayoutChangeListener? = null

    private val forwardOnFrame = Runnable {
        forwardScheduled = false
        if (resumed && !forwarded && !isFinishing && !isDestroyed && isReadyToForward()) {
            forwardNow()
        }
    }

    private val fallbackForward = Runnable {
        if (resumed && !forwarded && !isFinishing && !isDestroyed) {
            forwardNow()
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
        val target = extractTargetIntent(intent)
        if (target == null) {
            finish()
            return
        }
        targetIntent = target
        target.handoffToken()?.let { activeHandoffTokens.add(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val next = extractTargetIntent(intent) ?: return
        val oldToken = targetIntent.handoffToken()
        val newToken = next.handoffToken()
        if (oldToken != null && oldToken != newToken) {
            clearPendingHandoff(oldToken)
        }
        forwarded = false
        targetIntent = next
        if (newToken != null) {
            activeHandoffTokens.add(newToken)
        }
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FORWARDED, forwarded)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        tryScheduleForward()
    }

    override fun onDestroy() {
        clearPendingHandoff(targetIntent.handoffToken())
        resumed = false
        forwarded = true
        cleanupWaiters()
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
        return target.takeIf { it.component?.packageName == packageName }
    }

    private fun Intent?.handoffToken(): String? =
        runCatching { this?.getStringExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN) }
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
        if (!EnginePlayerOrientation.isDisplayAligned(this, expectedOrientation)) return false
        val decor = window?.decorView ?: return false
        return isLandscapeBounds(decor.width, decor.height)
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
        val target = targetIntent ?: run {
            finish()
            return
        }
        val token = target.handoffToken()
        try {
            val noAnim = ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()
            startActivity(target, noAnim)
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Forwarding player launch intent failed", failure)
            finish()
        } finally {
            clearPendingHandoff(token)
        }
    }

    private fun cleanupWaiters() {
        forwardScheduled = false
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

    companion object {
        private const val TAG = "OrientationTrampoline"
        internal const val EXTRA_TARGET_INTENT = "com.core.engine.EXTRA_TARGET_INTENT"
        private const val STATE_FORWARDED = "com.core.engine.TRAMPOLINE_FORWARDED"
        internal const val FALLBACK_TIMEOUT_MS = 450L
        internal const val PENDING_START_GRACE_NS = 1_500_000_000L

        private val pendingHandoffs = ConcurrentHashMap<String, Long>()
        private val activeHandoffTokens: MutableSet<String> =
            Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

        internal fun isLandscapeBounds(width: Int, height: Int): Boolean =
            width > 0 && height > 0 && width >= height

        internal fun trampolineClassForOrientation(orientation: Int): Class<out PlayerOrientationTrampolineActivity> =
            if (EnginePlayerOrientation.normalizeLandscapeOrientation(orientation) ==
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            ) {
                ReverseLandscapeLaunchActivity::class.java
            } else {
                LandscapeLaunchActivity::class.java
            }

        @JvmStatic
        fun markPendingHandoff(token: String, nowNanos: Long = System.nanoTime()) {
            if (token.isEmpty()) return
            pendingHandoffs[token] = nowNanos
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
            if (activeHandoffTokens.isNotEmpty()) return true
            if (pendingHandoffs.isEmpty()) return false
            var pending = false
            val iterator = pendingHandoffs.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowNanos - entry.value < PENDING_START_GRACE_NS) {
                    pending = true
                } else {
                    iterator.remove()
                }
            }
            return pending
        }

        /**
         * 当前物理显示已与目标横屏方向一致时直接返回原 Intent；
         * 否则包装为对应静态横屏方向的独立无亲和力纯黑无历史蹦床 Intent。
         */
        @JvmStatic
        fun wrapIfNeeded(context: Context, targetIntent: Intent, targetOrientation: Int): Intent {
            val normalized = EnginePlayerOrientation.normalizeLandscapeOrientation(targetOrientation)
            if (EnginePlayerOrientation.isDisplayAligned(context, normalized)) {
                return targetIntent
            }
            return Intent(context, trampolineClassForOrientation(normalized)).apply {
                putExtra(EXTRA_TARGET_INTENT, targetIntent)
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
