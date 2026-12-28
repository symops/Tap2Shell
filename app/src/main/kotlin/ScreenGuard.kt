package com.symo.tap2shell

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.view.View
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
    fun apply(a: Activity, p: Prefs) {
        // An accessibility service can take screenshots itself, so blocking it also sets FLAG_SECURE.
        val secure = p.blockScreenshots || p.hideFromAccessibility
        a.window.setFlags(if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!secure && !p.lock)
        hide(a.window.decorView, p.hideFromAccessibility)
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
        DisposableEffect(v, p.hideFromAccessibility) { hide(v.rootView, p.hideFromAccessibility); onDispose { } }
    }
}
