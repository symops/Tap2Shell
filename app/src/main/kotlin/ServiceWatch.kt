package com.symo.tap2shell

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.symo.tap2shell.data.Prefs
import kotlinx.coroutines.delay

/** Warns about enabled accessibility services that can read the screen. */
object ServiceWatch {
    data class Reader(val id: String, val label: String, val screenshots: Boolean)

    fun readers(c: Context): List<Reader> = c.getSystemService<AccessibilityManager>()
        ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty()
        .filter { it.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0 || shoots(it) }
        .mapNotNull { i -> i.id?.let { id -> Reader(id, runCatching { i.resolveInfo.loadLabel(c.packageManager).toString() }.getOrDefault(id.substringBefore('/')), shoots(i)) } }
    private fun shoots(i: AccessibilityServiceInfo) = Build.VERSION.SDK_INT >= 30 && i.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0

    /** Services already mentioned since the app was started. */
    val told = HashSet<String>()
    /** The note on screen now: with the content hidden, tests cannot see it either. */
    var note: String? = null; private set

    /** The content is hidden, so there is nothing to decide: only mention the services that would read it otherwise. */
    @Composable private fun Note(found: List<Reader>, p: Prefs, snack: SnackbarHostState) {
        LaunchedEffect(found, p.warnAccessibility, p.hideFromAccessibility) {
            val fresh = found.filter { it.id !in p.trustedServices && it.id !in p.knownServices && it.id !in told }
            if (!p.warnAccessibility || !p.hideFromAccessibility || fresh.isEmpty()) return@LaunchedEffect
            val text = app.getString(R.string.a11y_note, fresh.joinToString { it.label }); note = text
            try {
                val r = snack.showSnackbar(text, app.getString(R.string.dont_show), true, SnackbarDuration.Long); told += fresh.map { it.id }
                if (r == SnackbarResult.ActionPerformed) app.settings.update { it.copy(knownServices = it.knownServices + fresh.map { s -> s.id }) }
            } finally { note = null }
        }
    }

    @Composable fun Warning(snack: SnackbarHostState) {
        val c = LocalContext.current; val p by app.settings.prefs.collectAsStateWithLifecycle()
        var found by remember { mutableStateOf<List<Reader>>(emptyList()) }; var later by remember { mutableStateOf<Set<String>>(emptySet()) }
        LifecycleResumeEffect(Unit) {
            val m = c.getSystemService<AccessibilityManager>()
            val refresh = { found = readers(c) }; refresh()
            val l = AccessibilityManager.AccessibilityStateChangeListener { refresh() }; m?.addAccessibilityStateChangeListener(l)
            // The global flag does not change when a second service joins one that is already running.
            val l33 = if (Build.VERSION.SDK_INT >= 33) AccessibilityManager.AccessibilityServicesStateChangeListener { refresh() }.also { m?.addAccessibilityServicesStateChangeListener(it) } else null
            onPauseOrDispose { m?.removeAccessibilityStateChangeListener(l); if (Build.VERSION.SDK_INT >= 33 && l33 != null) m?.removeAccessibilityServicesStateChangeListener(l33) }
        }
        // Before Android 13 there is no event for a second service, so check again while the screen is open.
        val owner = LocalLifecycleOwner.current
        if (Build.VERSION.SDK_INT < 33 && p.warnAccessibility) LaunchedEffect(owner) { owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { delay(3000); found = readers(c) } } }
        Note(found, p, snack)
        val alarm = found.filter { it.id !in p.trustedServices && it.id !in later }
        if (!p.warnAccessibility || p.hideFromAccessibility || alarm.isEmpty()) return
        val dismiss = { later = later + alarm.map { it.id } }
        AlertDialog(dismiss, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.a11y_found)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                alarm.forEach { Text(it.label, fontWeight = FontWeight.Bold); Text(it.id.substringBefore('/') + "\n" + stringResource(if (it.screenshots) R.string.a11y_reads_shoots else R.string.a11y_reads), style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.a11y_advice))
                Column {
                    TextButton({ app.settings.update { it.copy(hideFromAccessibility = true) } }) { Text(stringResource(R.string.a11y_hide)) }
                    TextButton({ app.settings.update { s -> s.copy(trustedServices = s.trustedServices + alarm.map { it.id }) } }) { Text(stringResource(R.string.a11y_trust)) }
                    TextButton({ runCatching { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }) { Text(stringResource(R.string.a11y_settings)) }
                }
            } }, confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.later)) } })
    }
}
