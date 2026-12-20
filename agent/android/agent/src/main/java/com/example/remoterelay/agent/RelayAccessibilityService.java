package com.example.remoterelay.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;

/** 无障碍服务：无需 Shizuku 也能在授权后派发触摸/滑动/全局动作。 */
public class RelayAccessibilityService extends AccessibilityService {
    private static volatile RelayAccessibilityService instance;
    private final Handler main = new Handler(Looper.getMainLooper());

    static RelayAccessibilityService get() { return instance; }
    static boolean isReady() { return instance != null; }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    boolean tap(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, 60);
        final GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        main.post(() -> dispatchGesture(g, null, null));
        return true;
    }

    boolean swipe(float x1, float y1, float x2, float y2, long durationMs) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, Math.max(30, durationMs));
        final GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        main.post(() -> dispatchGesture(g, null, null));
        return true;
    }

    void globalAction(final int action) {
        main.post(() -> performGlobalAction(action));
    }
}
