package com.symo.tap2shell

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.Prefs

/** Optional protection of the screen from screenshots and accessibility services. */
object ScreenGuard {
    /** The lock would be of little use if the last screen stayed visible in Recents. */
    fun hidesRecents(p: Prefs) = p.hideRecents || p.lock || p.blockScreenshots || p.hideFromAccessibility

    /** [away]: the activity is paused. */
    fun apply(a: Activity, p: Prefs, away: Boolean) {
        // An accessibility service can take screenshots itself, so blocking it also sets FLAG_SECURE.
        // Before Android 13 only FLAG_SECURE hides the preview; set on leaving, it does not get in the way of screenshots.
        val secure = p.blockScreenshots || p.hideFromAccessibility || (Build.VERSION.SDK_INT < 33 && away && hidesRecents(p))
        a.window.setFlags(if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!hidesRecents(p))
        hide(a.window.decorView, p.hideFromAccessibility)
        if (activity !== a) { activity = a; windows.clear(); covered = false; watch(a.window.decorView) }
        // An open dialog copies the flag from the main window only when it is redrawn, which may happen too early or not at all
        windows.forEach { if (it !== a.window.decorView) protect(it, secure) }
        if (covered && !hidesRecents(p)) cover(false)
    }

    private fun protect(root: View, on: Boolean) {
        val f = WindowManager.LayoutParams.FLAG_SECURE; val p = root.layoutParams as? WindowManager.LayoutParams ?: return
        if ((p.flags and f != 0) == on) return
        p.flags = if (on) p.flags or f else p.flags and f.inv()
        if (root.isAttachedToWindow) root.context.getSystemService(WindowManager::class.java).updateViewLayout(root, p)
    }

    private var activity: Activity? = null
    private val windows = LinkedHashSet<View>()
    var covered = false; private set
    private val coverNow = Runnable { val a = activity; if (a != null && windows.none { it.hasWindowFocus() } && !a.isInMultiWindowMode && hidesRecents(app.settings.prefs.value)) cover(true) }

    /**
     * Opened straight from the app, Recents shows its live window rather than a snapshot. FLAG_SECURE does not blank it on the phone's own display,
     * and the activity is not even paused: the only sign is that no window of the app has the focus. So the content is covered at that moment.
     * The delay lets the focus move between the windows of the app without a flash.
     */
    private fun watch(root: View): () -> Unit {
        val l = ViewTreeObserver.OnWindowFocusChangeListener { on -> root.removeCallbacks(coverNow); if (on) { if (covered) cover(false) } else root.postDelayed(coverNow, 100) }
        windows.add(root); root.viewTreeObserver.addOnWindowFocusChangeListener(l)
        return { windows.remove(root); root.viewTreeObserver.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(l) }
    }
    private fun cover(on: Boolean) {
        covered = on; val main = activity?.window?.decorView ?: return
        main.foreground = if (on) ColorDrawable(if (main.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) Color.BLACK else Color.WHITE) else null
        windows.forEach { if (it !== main) it.alpha = if (on) 0f else 1f }
    }

    /**
     * NO_HIDE_DESCENDANTS alone is not enough: a service that asks for unimportant views bypasses it.
     * So the window root replaces the tree with an empty node and holds back events of its descendants.
     */
    @SuppressLint("NewApi")
    fun hide(root: View, on: Boolean) {
        root.importantForAccessibility = if (on) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (Build.VERSION.SDK_INT >= 34) root.setAccessibilityDataSensitive(if (on) View.ACCESSIBILITY_DATA_SENSITIVE_YES else View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        root.accessibilityDelegate = if (on) Blind else null
    }

    private object Blind : View.AccessibilityDelegate() {
        override fun getAccessibilityNodeProvider(host: View) = object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? =
                if (id == HOST_VIEW_ID) AccessibilityNodeInfo.obtain(host).apply { packageName = host.context.packageName } else null
        }
        override fun onRequestSendAccessibilityEvent(host: android.view.ViewGroup, child: View, event: AccessibilityEvent) = false
        override fun sendAccessibilityEvent(host: View, eventType: Int) {}
        override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {}
    }

    /** Dialogs and menus are separate windows: call this inside the content of each. They inherit FLAG_SECURE. */
    @Composable fun ForThisWindow() {
        val v = LocalView.current; val p by app.settings.prefs.collectAsStateWithLifecycle()
        DisposableEffect(v) { val stop = watch(v.rootView); onDispose(stop) }
        DisposableEffect(v, p.hideFromAccessibility) { hide(v.rootView, p.hideFromAccessibility); onDispose { } }
    }
}
