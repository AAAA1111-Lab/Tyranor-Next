package org.tvp.wgpu;

import android.os.Build;
import android.view.Surface;
import android.view.SurfaceView;

/** For the arm64 wgpu game build only. Register before the first Surface callback. */
public final class EngineOutput implements OutputLayer.Consumer {
    private static native boolean offer(long generation, Surface surface, int width, int height);
    private static native void withdraw(long generation);

    public static void bind(SurfaceView parent) {
        bind(parent, null);
    }

    /** @param observer optional receiver of the accepted output Surface, or null once revoked. */
    public static void bind(SurfaceView parent, OutputLayer.Observer observer) {
        if (Build.VERSION.SDK_INT < 29) return;
        new OutputLayer(parent, new EngineOutput(), observer);
    }

    @Override public boolean attach(long id, Surface surface, int width, int height) {
        try {
            return offer(id, surface, width, height);
        } catch (UnsatisfiedLinkError ignored) {
            // Non-wgpu kernels keep the parent SurfaceView; the engine falls back to software.
            return false;
        }
    }

    @Override public void revoke(long id) {
        try {
            withdraw(id);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }
}
