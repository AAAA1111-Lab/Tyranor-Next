package org.tvp.krkrsdl3;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.AssetManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.View;

import com.core.engine.KrkrStartupDialogPolicy;
import org.libsdl3.app.SDLActivity;
import org.tvp.wgpu.EngineOutput;

import java.util.ArrayList;
import java.util.Objects;

public class KRKRActivity extends SDLActivity {
    private static final String TAG = "KRKRActivity";
    /** 引擎 argv 协议键：启动器经该 extra 传入游戏启动参数列表（首项为启动文件绝对路径）。 */
    public static final String SHAREDPREF_GAMECONFIG = "gameargs";
    private ArrayList<String> m_gameargs;
    private boolean skipStartupDialogs;
    private long launchStartElapsedMs = -1L;
    private volatile Surface engineOutputSurface;
    private volatile long engineOutputGeneration;
    private boolean engineOutputBound;

    // 引擎主体从运行库包按绝对路径加载；libSDL3.so 体积小且被 SDL 内部依赖，仍随 APK lib/。
    private static volatile String sEngineLibraryPath;

    /** 由子类在 super.onCreate 之前注入（见 Krkrsdl3Activity）。 */
    public static void setEngineLibraryPath(String path) {
        sEngineLibraryPath = path;
    }

    @Override
    protected String[] getLibraries() {
        return new String[] {
                "SDL3"
        };
    }

    @Override
    public void loadLibraries() {
        System.loadLibrary("SDL3");
        String path = sEngineLibraryPath;
        if (path == null) {
            throw new UnsatisfiedLinkError("krkrsdl3 runtime pack missing");
        }
        System.load(path);
    }

    @Override
    protected String getMainSharedObject() {
        String path = sEngineLibraryPath;
        // SDL 的默认实现同样返回绝对路径（nativeLibraryDir + 库名），直接返回解压路径即可。
        return path != null ? path : super.getMainSharedObject();
    }

    @Override
    protected String[] getArguments() {
        if (m_gameargs == null)
            m_gameargs = readGameArgs(getIntent());
        if (m_gameargs != null && !m_gameargs.isEmpty())
            return m_gameargs.toArray(new String[0]);
        return new String[] { "" };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        m_gameargs = readGameArgs(getIntent());
        Intent launchIntent = getIntent();
        skipStartupDialogs = launchIntent != null
                && launchIntent.getBooleanExtra(KrkrStartupDialogPolicy.EXTRA_ENABLED, false);
        launchStartElapsedMs = SystemClock.elapsedRealtime();
        Log.i(TAG, "launch args=" + m_gameargs);
        super.onCreate(savedInstanceState);
        setNativeAssetManager(getAssets());
        this.fullscreen();
        if (shouldBindEngineOutput() && requestsWgpuOutput()) {
            try {
                EngineOutput.bind(mSurface, this::onEngineOutputSurface);
                engineOutputBound = true;
            } catch (Throwable t) {
                Log.w(TAG, "wgpu output binding failed", t);
            }
        }
    }

    /** Subclasses that attach EngineOutput themselves can opt out of the automatic binding. */
    protected boolean shouldBindEngineOutput() {
        return true;
    }

    private boolean requestsWgpuOutput() {
        if (Build.VERSION.SDK_INT < 29 || mSurface == null)
            return false;
        if (m_gameargs == null)
            return true; // No -render option: the arm64 wgpu kernel defaults to wgpu.
        for (int i = 0; i < m_gameargs.size(); i++) {
            String arg = m_gameargs.get(i);
            if (arg == null)
                continue;
            if (arg.startsWith("--") && arg.length() > 2)
                arg = arg.substring(1);
            if (arg.equals("-render")) {
                // TVPInitProgramArguments folds `-render value` when the next token is not an
                // option; bare/option-followed `-render` resolves to "yes" (default wgpu).
                if (i + 1 < m_gameargs.size()) {
                    String next = m_gameargs.get(i + 1);
                    if (next != null && !next.startsWith("-"))
                        return !isSoftwareRenderer(next);
                }
                return true;
            }
            if (arg.startsWith("-render="))
                return !isSoftwareRenderer(arg.substring("-render=".length()));
        }
        return true;
    }

    private static boolean isSoftwareRenderer(String value) {
        return "software".equals(value) || "sw".equals(value);
    }

    private void onEngineOutputSurface(Surface surface) {
        engineOutputSurface = surface;
        engineOutputGeneration++;
    }

    /** Latest accepted wgpu output Surface, or null when none is active. */
    protected final Surface currentEngineOutputSurface() {
        return engineOutputSurface;
    }

    /** Monotonic generation of [currentEngineOutputSurface], bumped on every attach/revoke. */
    protected final long currentEngineOutputGeneration() {
        return engineOutputGeneration;
    }

    /** Whether EngineOutput was attached for this activity and can supply a wgpu Surface. */
    protected final boolean isEngineOutputBound() {
        return engineOutputBound;
    }

    private ArrayList<String> readGameArgs(Intent intent) {
        if (intent == null)
            return null;
        ArrayList<String> args = intent.getStringArrayListExtra(SHAREDPREF_GAMECONFIG);
        if (args != null)
            return args;
        String[] arr = intent.getStringArrayExtra(SHAREDPREF_GAMECONFIG);
        if (arr == null)
            return null;
        args = new ArrayList<>();
        for (String item : arr) {
            if (item != null)
                args.add(item);
        }
        return args;
    }

    @Override
    protected void onResume() {
        super.onResume();
        this.fullscreen();
    }

    @Override
    protected void onDestroy() {
        // 输入弹窗未确认时销毁宿主：解除 native 线程 WaitInputResult 阻塞，
        // 防止 SDL3 onDestroy 的 mSDLThread.join 死锁/线程泄漏。
        KRKRCall.cancelPendingInput();
        skipStartupDialogs = false;
        launchStartElapsedMs = -1L;
        super.onDestroy();
    }

    @Override
    protected boolean shouldAutoSkipMessageBox(
            int flags,
            String title,
            String message,
            int[] buttonFlags,
            int[] buttonIds,
            String[] buttonTexts) {
        return buttonIds != null
                && buttonIds.length == 1
                && KrkrStartupDialogPolicy.shouldAutoConfirm(
                        skipStartupDialogs,
                        launchStartElapsedMs,
                        SystemClock.elapsedRealtime(),
                        title,
                        message,
                        buttonTexts);
    }

    public void onWindowFocusChanged (boolean hasFocus) {
        if(hasFocus) this.fullscreen();
    }

    /** 全屏沉浸入口：默认隐藏系统栏并强制横屏；Rinne 集成子类可覆盖以定制沉浸式布局。 */
    protected void fullscreen() {
        View decorView = getWindow().getDecorView();
        int uiOptions = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN ;
        decorView.setSystemUiVisibility(uiOptions);
        try {
            Objects.requireNonNull(this.getSupportActionBar()).hide();
        }
        catch (NullPointerException ignored){}
        com.core.engine.EnginePlayerOrientation.applyLocked(this);
    }

    public native void setNativeAssetManager(AssetManager assetManager);
}
