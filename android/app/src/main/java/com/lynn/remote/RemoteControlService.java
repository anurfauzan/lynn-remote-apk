package com.lynn.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;

public class RemoteControlService extends AccessibilityService {
    private static RemoteControlService instance;

    public static boolean isEnabled() {
        return instance != null;
    }

    public static void tap(float nx, float ny) {
        RemoteControlService svc = instance;
        if (svc == null) return;
        float[] p = svc.toPixels(nx, ny);
        Path path = new Path();
        path.moveTo(p[0], p[1]);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 50);
        svc.dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public static void swipe(float nx1, float ny1, float nx2, float ny2) {
        RemoteControlService svc = instance;
        if (svc == null) return;
        float[] a = svc.toPixels(nx1, ny1);
        float[] b = svc.toPixels(nx2, ny2);
        Path path = new Path();
        path.moveTo(a[0], a[1]);
        path.lineTo(b[0], b[1]);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 180);
        svc.dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    private float[] toPixels(float nx, float ny) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float x = Math.max(0, Math.min(dm.widthPixels - 1, nx * dm.widthPixels));
        float y = Math.max(0, Math.min(dm.heightPixels - 1, ny * dm.heightPixels));
        return new float[]{x, y};
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Tidak membaca isi layar. Hanya dipakai untuk gesture saat sesi aktif.
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
