package com.symo.tap2shell

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.KnownHost
import com.symo.tap2shell.data.Prefs
import com.symo.tap2shell.data.VolumeKeys
import com.symo.tap2shell.transport.DnsClient
import com.symo.tap2shell.transport.mosh.MoshProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun SettingsScreen(act: Actions, a: MainActivity) {
    val p by app.settings.prefs.collectAsStateWithLifecycle(); fun set(f: (Prefs) -> Prefs) = app.settings.update(f)
    var pin by remember { mutableStateOf<String?>(null) }; val system = remember(p) { app.lock.systemAuthAvailable(a) }
    Page(act, stringResource(R.string.settings)) {
        Header(stringResource(R.string.security))
        Toggle(stringResource(R.string.hide_a11y), p.hideFromAccessibility, stringResource(R.string.hide_a11y_hint)) { v -> set { it.copy(hideFromAccessibility = v) } }
        Toggle(stringResource(R.string.block_screenshots), p.blockScreenshots || p.hideFromAccessibility, stringResource(R.string.block_screenshots_hint), enabled = !p.hideFromAccessibility) { v -> set { it.copy(blockScreenshots = v) } }
        (p.lock || p.blockScreenshots || p.hideFromAccessibility).let { always -> Toggle(stringResource(R.string.hide_recents), p.hideRecents || always, stringResource(R.string.hide_recents_hint), enabled = !always) { v -> set { it.copy(hideRecents = v) } } }
        Toggle(stringResource(R.string.speak_terminal), p.speakTerminal && !p.hideFromAccessibility, stringResource(R.string.speak_terminal_hint), !p.hideFromAccessibility) { v -> set { it.copy(speakTerminal = v) } }
        Toggle(stringResource(R.string.warn_a11y), p.warnAccessibility, stringResource(R.string.warn_a11y_hint)) { v -> set { it.copy(warnAccessibility = v) } }
        if (p.trustedServices.isNotEmpty() || p.knownServices.isNotEmpty()) TextButton({ set { it.copy(trustedServices = emptySet(), knownServices = emptySet()) } }) { Text(stringResource(R.string.forget_trusted)) }
        Toggle(stringResource(R.string.lock), p.lock, stringResource(if (system || p.hasPin) R.string.lock_hint else R.string.lock_need_pin), enabled = p.lock || system || p.hasPin) { v ->
            // Enable only after a successful check, so that users cannot lock themselves out.
            if (v && system) app.lock.authenticate(a) { set { it.copy(lock = true) } } else set { it.copy(lock = v) } }
        if (p.lock) Pick(stringResource(R.string.lock_after), listOf(0, 60, 300, 900).map { it to if (it == 0) stringResource(R.string.immediately) else stringResource(R.string.minutes, it / 60) }, p.lockAfterSec) { v -> set { it.copy(lockAfterSec = v) } }
        Row { TextButton({ pin = "" }) { Text(stringResource(if (p.hasPin) R.string.change_pin else R.string.set_pin)) }; if (p.hasPin) TextButton({ app.settings.setPin(null); if (!app.lock.systemAuthAvailable(a, false)) set { it.copy(lock = false) } }) { Text(stringResource(R.string.remove_pin)) } }
        TextButton({ act.nav.navigate("hosts") }) { Text(stringResource(R.string.known_hosts)) }
        Header(stringResource(R.string.terminal))
        Pick(stringResource(R.string.color_scheme), TerminalThemes.all.keys.map { it to when (it) { "dark" -> stringResource(R.string.theme_dark); "light" -> stringResource(R.string.theme_light); else -> it } }, p.terminalTheme) { v -> set { it.copy(terminalTheme = v) } }
        Pick(stringResource(R.string.font_size), (6..40).map { it to "$it" }, p.fontSize) { v -> set { it.copy(fontSize = v) } }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(stringResource(R.string.font)); Text(p.font.ifEmpty { stringResource(R.string.theme_system) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (p.font.isNotEmpty()) TextButton({ Fonts.reset() }) { Text(stringResource(R.string.reset)) }; TextButton({ a.files.font() }) { Text(stringResource(R.string.pick_file)) } }
        Pick(stringResource(R.string.scrollback), listOf(1000, 5000, 20000, 50000).map { it to "$it" }, p.scrollback) { v -> set { it.copy(scrollback = v) } }
        Pick(stringResource(R.string.volume_keys), VolumeKeys.entries.map { it to stringResource(when (it) { VolumeKeys.SYSTEM -> R.string.volume_system; VolumeKeys.FONT_SIZE -> R.string.font_size; VolumeKeys.ARROWS -> R.string.volume_arrows }) }, p.volumeKeys) { v -> set { it.copy(volumeKeys = v) } }
        Toggle(stringResource(R.string.top_bar), p.topBar, stringResource(R.string.top_bar_hint)) { v -> set { it.copy(topBar = v) } }
        Toggle(stringResource(R.string.extra_keys), p.extraKeys) { v -> set { it.copy(extraKeys = v) } }
        if (p.extraKeys) TextButton({ act.nav.navigate("keys") }) { Text(stringResource(R.string.edit_keys)) }
        Toggle(stringResource(R.string.reconnect_auto), p.reconnect, stringResource(R.string.reconnect_auto_hint)) { v -> set { it.copy(reconnect = v) } }
        var dns by rememberSaveable { mutableStateOf(p.dns) }
        Field(dns, { t -> dns = t; if (DnsClient.parseServers(t) != null) set { it.copy(dns = t.trim()) } }, stringResource(R.string.dns_servers), hint = stringResource(R.string.dns_hint), error = DnsClient.parseServers(dns) == null)
        Toggle(stringResource(R.string.keep_screen), p.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
        Toggle(stringResource(R.string.bell), p.bell) { v -> set { it.copy(bell = v) } }
        Toggle(stringResource(R.string.notices), p.notices, stringResource(R.string.notices_hint)) { v -> set { it.copy(notices = v) } }
        Header(stringResource(R.string.interface_))
        Pick(stringResource(R.string.language), listOf("" to stringResource(R.string.theme_system)) + Languages.all, Languages.chosen(a)) { v -> Languages.choose(a, v) }
        Pick(stringResource(R.string.theme), listOf(0 to stringResource(R.string.theme_system), 1 to stringResource(R.string.theme_light), 2 to stringResource(R.string.theme_dark)), p.darkTheme) { v -> set { it.copy(darkTheme = v) } }
        BackupSettings(a)
        Header(stringResource(R.string.about))
        Text("Tap2Shell ${BuildConfig.VERSION_NAME}\n" + remember { MoshProvider.nativeVersions(a).joinToString("\n") }, style = MaterialTheme.typography.bodySmall)
        Toggle(stringResource(R.string.updates), p.updates, stringResource(R.string.updates_hint)) { v -> set { it.copy(updates = v) } }
        TextButton({ act.run { val v = Updates.check(); act.toast(if (v == null) a.getString(R.string.up_to_date) else a.getString(R.string.new_version, v)); if (v != null) Updates.open(a) } }) { Text(stringResource(R.string.check_now)) }
        Text(stringResource(R.string.licenses), style = MaterialTheme.typography.bodySmall)
    }
    pin?.let { v -> AlertDialog({ pin = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.set_pin)) }, text = { Field(v, { x -> pin = x.filter(Char::isDigit).take(12) }, stringResource(R.string.pin), secret = true, number = true, hint = stringResource(R.string.pin_hint)) },
        confirmButton = { TextButton({ pin = null; act.run { withContext(Dispatchers.Default) { app.settings.setPin(v) } } }, enabled = v.length >= 4) { Text(stringResource(R.string.save)) } }) }
}

@Composable fun KnownHostsScreen(act: Actions) {
    val all by remember { app.dao.hosts() }.collectAsStateWithLifecycle(emptyList()); var del by remember { mutableStateOf<KnownHost?>(null) }
    Page(act, stringResource(R.string.known_hosts)) { all.forEach { h -> ListItem({ Text(h.host) }, supportingContent = { Text(h.type + "\n" + h.fingerprint, fontFamily = FontFamily.Monospace) }, trailingContent = { IconButton({ del = h }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) } }) } }
    del?.let { h -> Ask(stringResource(R.string.delete), h.host, stringResource(R.string.delete), { del = null }) { del = null; act.run { app.dao.delete(h) } } }
}
