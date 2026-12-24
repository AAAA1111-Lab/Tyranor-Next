package com.core.krkrwgpu3

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import bridge.KrPathUtils
import bridge.NativeBridge
import com.core.engine.EngineHostDiagnostic
import com.core.engine.EnginePlayerOrientation
import com.core.engine.EngineStartupOverlay
import com.core.engine.EngineThemeColors
import com.core.engine.LaunchContract
import com.core.engine.R
import com.core.nativeplugin.NativeRuntimePack
import org.tvp.nativehost.NativeEngineActivity

/** TYN manifest entry. NativeEngineActivity owns the literal JNI names and the Rust session. */
class KrkrWgpu3Activity : NativeEngineActivity() {
    private var failure: EngineStartupOverlay? = null
    private var attached = false
    private var mirrorInstalled = false

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    override fun onCreate(savedInstanceState: Bundle?) {
        EnginePlayerOrientation.followSensorOnCreate(this)
        super.onCreate(savedInstanceState)
        applyLauncherWindowTone()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finish()
        })
        val args = intent.getStringArrayListExtra(LaunchContract.GAME_ARGS)
            ?: intent.getStringArrayExtra(LaunchContract.GAME_ARGS)?.toCollection(ArrayList())
        if (Build.VERSION.SDK_INT < 29 || args?.firstOrNull().isNullOrBlank()) {
            failStartup()
            return
        }
        val library = NativeRuntimePack.libraryPath(
            this, NativeRuntimePack.PACK_KRKRWGPU3, "libkrkrwgpu3.so",
        )
        if (library == null) {
            failStartup(missing = true)
            return
        }
        try {
            System.load(library)
            if (intent.getBooleanExtra(LaunchContract.SAF_FILE_FALLBACK, false) && !attachMirror()) {
                failStartup()
                return
            }
            attached = startSession(requireNotNull(args))
            if (!attached) failStartup()
        } catch (_: UnsatisfiedLinkError) {
            failStartup(missing = true)
        }
    }

    private fun attachMirror(): Boolean {
        val root = intent.getStringExtra(LaunchContract.SAF_MIRROR_ROOT) ?: return false
        val index = intent.getStringExtra(LaunchContract.SAF_MIRROR_INDEX) ?: return false
        if (root.isBlank() || !java.io.File(index).isFile) return false
        System.loadLibrary("krkr_bridge_v2")
        mirrorInstalled = true
        KrPathUtils.bindMirrorHost(this)
        NativeBridge.configureSafMirror(index, root)
        val prefix = root.lowercase(java.util.Locale.ROOT)
        NativeBridge.setMirrorPrefix(prefix)
        NativeBridge.interceptor(prefix)
        return NativeBridge.bindWgpuMirror()
    }

    private fun failStartup(missing: Boolean = false) {
        failure = EngineStartupOverlay(this).also {
            it.attachTo(findViewById<ViewGroup>(android.R.id.content))
            if (missing) {
                it.fail(getString(R.string.engine_krkrwgpu3_runtime_pack_missing),
                    EngineHostDiagnostic.ENGINE_LIBRARY_UNAVAILABLE)
            } else {
                it.fail(getString(R.string.engine_krkrwgpu3_init_failed),
                    EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        EnginePlayerOrientation.applyLocked(this)
        applySystemUiVisibility()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        EnginePlayerOrientation.applyLocked(this)
        applySystemUiVisibility()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus || intent?.getStringExtra(LaunchContract.FOCUS).toBoolean()) {
            applySystemUiVisibility()
        }
    }

    override fun setRequestedOrientation(requestedOrientation: Int) {
        EnginePlayerOrientation.applyWithSuper(this) { super.setRequestedOrientation(it) }
    }

    override fun onDestroy() {
        failure?.dispose()
        super.onDestroy()
        KrPathUtils.bindMirrorHost(null)
        // The native runtime owns process-wide TVP state. Never reuse the process for a
        // second title, even when Android destroys a non-finishing Activity (e.g. recents
        // restore or "don't keep activities").
        if ((attached || mirrorInstalled) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            android.app.Application.getProcessName() == "$packageName:krkrwgpu3"
        ) {
            if (!isFinishing) finishAndRemoveTask()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun applyLauncherWindowTone() {
        // 主题色板单一来源：窗口/系统栏底色统一走 EngineThemeColors.background，避免散落硬编码色值
        val themeBackground = EngineThemeColors.fromIntent(intent).background
        // 窗口级全屏标志：即使视图标志被重置，WindowManager 层仍保持全屏遮盖。
        window.addFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        )
        // 系统栏底色固定黑色 + 深色对比度关闭：任何短暂露出系统栏的场景都不是白底。
        window.statusBarColor = themeBackground
        window.navigationBarColor = themeBackground
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        // 药丸/刘海：R+ 内容绘制进所有挖孔区域（ALWAYS）；P~R 回退短边挖孔（SHORT_EDGES）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = cutoutMode }
        }
        // SurfaceView 未覆盖的过渡区域（状态栏/挖孔）一律黑底，杜绝白底。
        window.decorView.setBackgroundColor(themeBackground)
        applySystemUiVisibility()
    }

    private fun applySystemUiVisibility() {
        // 全屏沉浸：内容绘制到状态栏/导航栏后面，系统栏隐藏且可滑动临时唤出（IMMERSIVE_STICKY）。
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        if (!isLauncherDarkMode()) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    private fun isLauncherDarkMode(): Boolean = intent?.getBooleanExtra(LaunchContract.DARK_MODE, false) ?: false
}
