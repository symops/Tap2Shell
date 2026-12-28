package com.symo.tap2shell;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

/** Раз в секунду пишет в журнал T2SSPY, что видит. На Java и без Kotlin: в процессе тестового APK его библиотек нет. */
public class SpyService extends AccessibilityService {
    private final Handler h = new Handler(Looper.getMainLooper());
    private final StringBuilder events = new StringBuilder();
    @Override protected void onServiceConnected() { h.post(this::look); }
    // Иначе отключённый экземпляр продолжит писать в журнал ошибки за новый.
    @Override public boolean onUnbind(android.content.Intent i) { h.removeCallbacksAndMessages(null); return super.onUnbind(i); }
    @Override public void onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy(); }
    private void look() {
        StringBuilder t = new StringBuilder();
        for (AccessibilityWindowInfo w : getWindows()) walk(w.getRoot(), t);
        Log.i("T2SSPY", "TREE " + t.toString().replace('\n', ' '));
        Log.i("T2SSPY", "EVENTS " + events.toString().replace('\n', ' ')); events.setLength(0);
        if (Build.VERSION.SDK_INT >= 30) takeScreenshot(0, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult r) {
                Bitmap b = Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace()).copy(Bitmap.Config.ARGB_8888, false);
                int lit = 0; for (int i = 0; i < 400; i++) if (b.getPixel(i * 37 % b.getWidth(), b.getHeight() / 6 + i * 53 % (b.getHeight() * 2 / 3)) != Color.BLACK) lit++;
                Log.i("T2SSPY", "SHOT lit=" + lit); r.getHardwareBuffer().close();
            }
            @Override public void onFailure(int code) { Log.i("T2SSPY", "SHOT error=" + code); }
        });
        h.postDelayed(this::look, 1100);
    }
    private void walk(AccessibilityNodeInfo n, StringBuilder t) {
        if (n == null || t.length() > 3000) return;
        if ("com.symo.tap2shell.debug".contentEquals(n.getPackageName() == null ? "" : n.getPackageName())) { if (n.getText() != null) t.append(n.getText()).append('|'); if (n.getContentDescription() != null) t.append(n.getContentDescription()).append('|'); }
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), t);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { if (events.length() < 1500 && "com.symo.tap2shell.debug".contentEquals(e.getPackageName() == null ? "" : e.getPackageName())) events.append(e.getText()).append(e.getContentDescription()).append('|'); }
    @Override public void onInterrupt() {}
}
