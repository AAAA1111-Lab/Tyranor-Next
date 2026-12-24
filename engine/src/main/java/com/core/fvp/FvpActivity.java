package com.core.fvp;

import com.core.engine.EngineHostDiagnostic;
import com.core.diagnostics.DiagnosticDetails;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.Surface;
import com.core.gl.FilterDisplay;
import com.core.gl.GraphicsFilterChain;
import com.core.ons.SurfaceFilterOutput;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.core.engine.EnginePlayerOrientation;
import com.core.engine.EngineUiText;
import com.core.engine.EngineStartupOverlay;
import com.core.engine.EngineSurfaceReadyProbe;
import com.core.engine.R;

/**
 * FVPEngine（rfvp）宿主 Activity。
 *
 * <p>宿主模型与上游一致：Java 持有 SurfaceView 生命周期与 Choreographer 主循环，Rust 引擎
 * 经 {@code rfvp_android_*} C ABI 被逐步驱动。差异点：游戏路径/编码/字体设置取自
 * {@link FvpLaunchContract} extras；引擎进程隔离在 {@code :fvp}。
 */
public final class FvpActivity extends AppCompatActivity implements
        SurfaceHolder.Callback,
        Choreographer.FrameCallback,
        View.OnTouchListener {

    @Override
    public void setRequestedOrientation(int requestedOrientation) {
        EnginePlayerOrientation.applyWithSuper(this, super::setRequestedOrientation);
    }

    private static final String TAG = "FvpActivity";

    /** 引擎侧取消/返回键（Windows VK Escape）。 */
    private static final int VK_ESCAPE = 0x1B;

    private static final long BACK_EXIT_WINDOW_MS = 2000L;
    private static final int MAX_FRAME_DT_MS = 250;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private EngineStartupOverlay loadingOverlay;
    private EngineSurfaceReadyProbe startupProbe;

    private long handle = 0L;
    private boolean running = false;
    private volatile boolean surfaceReady = false;
    private boolean resumed;
    private boolean windowFocused;
    private long surfaceGeneration;
    private GraphicsFilterChain requestedFilter;
    private SurfaceFilterOutput pendingFilter, boundFilter;
    private boolean touching;
    private float touchX, touchY;
    private float inputScaleX = 1, inputScaleY = 1;
    private long lastFrameNs = 0L;

    private String gameRoot;
    private String nls;

    private long lastBackMs = 0L;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EngineHostDiagnostic.bind(this);
        EnginePlayerOrientation.followSensorOnCreate(this);
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(buildContentView());
        startupProbe = new EngineSurfaceReadyProbe(this, new EngineSurfaceReadyProbe.SurfaceProvider() {
            @Override public android.view.Surface currentSurface() {
                return surfaceView.getHolder().getSurface();
            }
            @Override public long currentGeneration() { return surfaceGeneration; }
        }, new EngineSurfaceReadyProbe.Listener() {
            @Override public void onReady(long generation) {
                if (!isFinishing() && !isDestroyed() && handle != 0L && generation == surfaceGeneration
                        && loadingOverlay != null) loadingOverlay.reveal();
            }
            @Override public void onFailure(EngineSurfaceReadyProbe.Failure failure) {
                if (!isFinishing() && !isDestroyed() && loadingOverlay != null)
                    loadingOverlay.fail(null, EngineHostDiagnostic.surfaceFailure(failure));
            }
        });

        FvpLaunchContract.Startup startup = FvpLaunchContract.readStartup(getIntent());
        if (startup == null) {
            EngineHostDiagnostic.ENGINE_GAME_DIRECTORY_INVALID.record(this);
            Toast.makeText(this, uiString(R.string.engine_fvp_missing_game_dir),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        gameRoot = startup.getGameRoot();
        nls = startup.getNls();

        // 运行库已由启动编排解压到应用私有目录；缺失说明安装包不完整或解压失败。
        if (!NativeRfvp.prepareEngineLibrary(this)) {
            EngineHostDiagnostic.ENGINE_LIBRARY_UNAVAILABLE.record(this);
            Toast.makeText(this, uiString(R.string.engine_fvp_init_failed),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        requestedFilter = FilterDisplay.requested(this);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnTouchListener(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.setKeepScreenOn(true);

        applyImmersive();
        installBackHandling();
    }

    private View buildContentView() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingOverlay = new EngineStartupOverlay(this);
        loadingOverlay.attachTo(rootLayout);
        return rootLayout;
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        EngineHostDiagnostic.recordAdmission(intent, true);
        // singleInstance：游戏运行中再次收到启动请求时不叠加新引擎实例。
        Toast.makeText(this, uiString(R.string.engine_another_game_running),
                Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        EnginePlayerOrientation.applyLocked(this);
        resumed = true;
        windowFocused = hasWindowFocus();
        applyImmersive();
        updateStartupProbe();
        maybeStartFrameLoop();
    }

    @Override
    protected void onPause() {
        resumed = false;
        cancelTouch();
        setFilterActive(false);
        if (startupProbe != null) startupProbe.stop();
        stopFrameLoop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (startupProbe != null) startupProbe.dispose();
        if (loadingOverlay != null) loadingOverlay.dispose();
        stopFrameLoop();
        surfaceGeneration++;
        destroyEngine();
        if (pendingFilter != null) pendingFilter.close();
        if (boundFilter != null) boundFilter.close();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        updateStartupProbe();
        if (hasFocus) {
            applyImmersive();
        }
    }

    private void applyImmersive() {
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private void installBackHandling() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                long now = SystemClock.uptimeMillis();
                if (lastBackMs != 0L && now - lastBackMs <= BACK_EXIT_WINDOW_MS) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }
                lastBackMs = now;
                forwardKey(VK_ESCAPE, 0);
                forwardKey(VK_ESCAPE, 1);
                Toast.makeText(FvpActivity.this,
                        uiString(R.string.engine_fvp_back_again_to_exit),
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ---------- Surface ----------

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        // Filtered sessions wait for the actual dimensions in surfaceChanged.
        if (requestedFilter == null) {
            surfaceGeneration++;
            bindOutput(holder.getSurface(), surfaceWidth(holder), surfaceHeight(holder), null);
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (width <= 0 || height <= 0 || isFinishing()) return;
        if (requestedFilter == null) {
            if (handle == 0L) bindOutput(holder.getSurface(), width, height, null);
            else if (surfaceReady) NativeRfvp.resize(handle, width, height);
            return;
        }
        stopFrameLoop();
        cancelTouch();
        surfaceReady = false;
        long generation = ++surfaceGeneration;
        if (pendingFilter != null) pendingFilter.close();
        pendingFilter = null;
        if (boundFilter != null) boundFilter.setActive(false);
        int divisor = SurfaceFilterOutput.divisor(requestedFilter, width, height);
        try {
            pendingFilter = new SurfaceFilterOutput(this, rootLayout, requestedFilter,
                    () -> {
                        if (generation == surfaceGeneration && surfaceReady && loadingOverlay.isLoading()) {
                            loadingOverlay.reveal();
                        }
                    }, () -> {
                        if (generation == surfaceGeneration) restoreDirect(holder, width, height);
                    });
            pendingFilter.setActive(resumed && windowFocused);
            pendingFilter.prepare(width / divisor, height / divisor, producer -> {
                if (surfaceGeneration != generation || isFinishing() || !holder.getSurface().isValid()) return;
                inputScaleX = (width / divisor) / (float) width;
                inputScaleY = (height / divisor) / (float) height;
                bindOutput(producer, width / divisor, height / divisor, pendingFilter);
            });
        } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
            FilterDisplay.recordFallback(this, failure);
            restoreDirect(holder, width, height);
        }
    }

    private void restoreDirect(SurfaceHolder holder, int width, int height) {
        cancelTouch();
        surfaceReady = false;
        requestedFilter = null;
        surfaceGeneration++;
        stopFrameLoop();
        if (pendingFilter != null) pendingFilter.close();
        pendingFilter = null;
        if (holder.getSurface().isValid()) bindOutput(holder.getSurface(), width, height, null);
    }

    private void bindOutput(Surface output, int width, int height, SurfaceFilterOutput next) {
        if (next == null) inputScaleX = inputScaleY = 1;
        if (handle == 0L) {
            ensureEngine(output, width, height);
            if (handle == 0L) return;
        } else {
            if (!NativeRfvp.setSurface(handle, output, width, height)) {
                if (next != null) {
                    FilterDisplay.recordFallback(this, new IllegalStateException("Producer handoff failed"));
                    restoreDirect(surfaceView.getHolder(), surfaceView.getWidth(), surfaceView.getHeight());
                } else {
                    EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED.record(this);
                    Toast.makeText(this, uiString(R.string.engine_fvp_init_failed), Toast.LENGTH_LONG).show();
                    finish();
                }
                return;
            }
            surfaceReady = true;
        }
        // JNI retains the old ANativeWindow until setSurface or destroy. Keep its queue alive too.
        if (boundFilter != null) boundFilter.close();
        boundFilter = next;
        pendingFilter = null;
        updateStartupProbe();
        maybeStartFrameLoop();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        // ANativeWindow 即将失效，但引擎必须存活：切后台不重启游戏，onDestroy 才销毁。
        cancelTouch();
        surfaceReady = false;
        surfaceGeneration++;
        if (pendingFilter != null) pendingFilter.close();
        pendingFilter = null;
        setFilterActive(false);
        if (startupProbe != null) startupProbe.stop();
        stopFrameLoop();
    }

    private int surfaceWidth(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        int width = frame != null ? frame.width() : surfaceView.getWidth();
        return Math.max(1, width);
    }

    private int surfaceHeight(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        int height = frame != null ? frame.height() : surfaceView.getHeight();
        return Math.max(1, height);
    }

    private void ensureEngine(Surface output, int width, int height) {
        if (handle != 0L) {
            return;
        }
        // 必须先初始化 ndk-context，音频后端（cpal/AAudio）依赖它。
        NativeRfvp.nativeInitAndroidContext(getApplicationContext());

        DisplayMetrics metrics = getResources().getDisplayMetrics();
        double scale = metrics.density;

        long created = NativeRfvp.create(output, width, height, scale, gameRoot, nls);
        if (created == 0L) {
            EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED.record(this);
            Toast.makeText(this, uiString(R.string.engine_fvp_init_failed),
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        handle = created;
        surfaceReady = true;

        FvpLaunchContract.TextOptions text = FvpLaunchContract.readTextOptions(getIntent());
        boolean textHidpi = text.getTextHidpi();
        boolean systemFont = text.getSystemFont();
        NativeRfvp.setTextHidpi(handle, textHidpi);
        NativeRfvp.setSystemFont(handle, systemFont);
        applyCustomFont();
        Log.i(TAG, "engine created: " + width + "x" + height + " nls=" + nls
                + " hidpi=" + textHidpi + " systemFont=" + systemFont);
    }

    /** 应用用户自定义字体（App 私有目录路径）；加载失败静默回退游戏默认字体。 */
    private void applyCustomFont() {
        if (handle == 0L) {
            return;
        }
        String fontPath = FvpLaunchContract.readFontPath(getIntent());
        if (fontPath == null) {
            return;
        }
        int fontId = NativeRfvp.addFont(handle, fontPath);
        if (fontId >= 0) {
            NativeRfvp.setForcedFont(handle, fontId);
            Log.i(TAG, "forced font enabled: id=" + fontId);
        } else {
            Log.w(TAG, "custom font load failed, fall back to game default");
        }
    }

    private void destroyEngine() {
        if (handle != 0L) {
            NativeRfvp.destroy(handle);
            handle = 0L;
        }
    }

    // ---------- 帧循环 ----------

    private void maybeStartFrameLoop() {
        if (resumed && !running && handle != 0L && surfaceReady) {
            running = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void setFilterActive(boolean active) {
        if (pendingFilter != null) pendingFilter.setActive(active);
        if (boundFilter != null) boundFilter.setActive(active && surfaceReady);
    }

    private void updateStartupProbe() {
        setFilterActive(resumed && windowFocused);
        if (startupProbe == null) return;
        if (boundFilter == null && resumed && windowFocused && surfaceReady) startupProbe.start();
        else startupProbe.stop();
    }

    private void stopFrameLoop() {
        if (running) {
            running = false;
            lastFrameNs = 0L;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || handle == 0L || !surfaceReady) {
            return;
        }
        if (lastFrameNs == 0L) {
            lastFrameNs = frameTimeNanos;
        }
        long dtNs = frameTimeNanos - lastFrameNs;
        lastFrameNs = frameTimeNanos;
        int dtMs = (int) (dtNs / 1_000_000L);
        if (dtMs < 0) {
            dtMs = 0;
        }
        if (dtMs > MAX_FRAME_DT_MS) {
            dtMs = MAX_FRAME_DT_MS;
        }

        int status = NativeRfvp.step(handle, dtMs);
        if (status != 0) {
            if (status < 0) EngineHostDiagnostic.ENGINE_NATIVE_RUNTIME_FAILED.record(this, new DiagnosticDetails(status));
            finish();
            return;
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    // ---------- 输入 ----------

    private void cancelTouch() {
        if (touching && handle != 0L) NativeRfvp.touch(handle, 3, touchX, touchY);
        touching = false;
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        if (handle == 0L || !surfaceReady || event == null) {
            return false;
        }
        int phase;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                phase = 0;
                break;
            case MotionEvent.ACTION_MOVE:
                phase = 1;
                break;
            case MotionEvent.ACTION_UP:
                phase = 2;
                break;
            case MotionEvent.ACTION_CANCEL:
                phase = 3;
                break;
            default:
                return false;
        }
        if (phase != 0 && !touching) return false;
        touching = phase == 0 || phase == 1;
        touchX = event.getX() * inputScaleX;
        touchY = event.getY() * inputScaleY;
        NativeRfvp.touch(handle, phase, touchX, touchY);
        return true;
    }

    private void forwardKey(int vk, int phase) {
        if (handle == 0L) {
            return;
        }
        NativeRfvp.keyEvent(handle, vk, phase);
    }

    // ---------- 工具 ----------

    private String uiString(int resourceId) {
        return EngineUiText.get(this, resourceId);
    }
}
