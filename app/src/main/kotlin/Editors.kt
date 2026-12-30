package com.symo.tap2shell

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.IpFamily
import com.symo.tap2shell.transport.Protocol
import com.symo.tap2shell.transport.mosh.MoshProvider
import com.symo.tap2shell.transport.ssh.KeyInfo
import com.symo.tap2shell.transport.ssh.KeyKind
import com.symo.tap2shell.transport.ssh.Keys
import com.symo.tap2shell.transport.fido.SkKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Page(act: Actions, title: String, actions: @Composable RowScope.() -> Unit = {}, scroll: ScrollState? = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) = Scaffold(topBar = {
    TopAppBar({ Text(title, maxLines = 1) }, navigationIcon = { IconButton({ act.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } }, actions = actions)
}) { p -> Column(Modifier.padding(p).consumeWindowInsets(p).imePadding().fillMaxSize().then(if (scroll == null) Modifier else Modifier.verticalScroll(scroll)).padding(16.dp), Arrangement.spacedBy(12.dp), content = content) }

@Composable private fun Editor(act: Actions, isNew: Boolean, title: Int, valid: Boolean, onDelete: suspend () -> Unit, onSave: suspend () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var ask by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }
    Page(act, stringResource(title), {
        if (!isNew) IconButton({ ask = true }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
        IconButton({ busy = true; act.run { try { onSave(); act.nav.popBackStack() } finally { busy = false } } }, enabled = valid && !busy) { Icon(Icons.Default.Check, stringResource(R.string.save)) }
    }, content = content)
    if (ask) Ask(stringResource(title), stringResource(R.string.delete_sure), stringResource(R.string.delete), { ask = false }) { ask = false; act.run { onDelete(); act.nav.popBackStack() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun <T> Pick(label: String, options: List<Pair<T, String>>, value: T, extra: Pair<String, () -> Unit>? = null, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(options.find { it.first == value }?.second.orEmpty(), {}, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(), readOnly = true, singleLine = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) })
        ExposedDropdownMenu(open, { open = false }) {
            ScreenGuard.ForThisWindow()
            options.forEach { (v, t) -> DropdownMenuItem({ Text(t) }, { open = false; onPick(v) }) }
            extra?.let { (t, f) -> DropdownMenuItem({ Text(t, color = MaterialTheme.colorScheme.primary) }, { open = false; f() }) }
        }
    }
}
@Composable fun Toggle(title: String, value: Boolean, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title); hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
    Switch(value, onChange, enabled = enabled)
}
private fun validPort(s: String) = s.toIntOrNull() in 1..65535

/** There are no secrets in a connection: they belong to the identity. */
private val connectionSaver = androidx.compose.runtime.saveable.Saver<Connection?, ArrayList<Any?>>(
    { it?.run { arrayListOf(id, name, type.name, host, port, identityId, groupId, viaId, snippetId, moshCommand, backspaceCtrlH, agentForwarding, legacyAlgorithms, useCount, lastUsed, family.name, keepSession) } },
    { Connection(it[0] as Long, it[1] as String, Protocol.valueOf(it[2] as String), it[3] as String, it[4] as Int, it[5] as Long?, it[6] as Long?, it[7] as Long?, it[8] as Long?, it[9] as String, it[10] as Boolean, it[11] as Boolean, it[12] as Boolean, it[13] as Int, it[14] as Long, com.symo.tap2shell.transport.IpFamily.valueOf(it[15] as String), it[16] as Boolean) })

@Composable fun ConnectionEditor(act: Actions, id: Long) {
    // Saved, because a new identity is made on another screen, and the system may destroy this one
    var c by rememberSaveable(stateSaver = connectionSaver) { mutableStateOf<Connection?>(if (id == 0L) Connection() else null) }
    var port by rememberSaveable { mutableStateOf("22") }
    LaunchedEffect(id) { if (c == null) app.dao.connection(id)?.let { c = it; port = it.port.toString() } }
    val v = c ?: return
    val ids by remember { app.dao.identities() }.collectAsStateWithLifecycle(emptyList()); val groups by remember { app.dao.groups() }.collectAsStateWithLifecycle(emptyList())
    val snippets by remember { app.dao.snippets() }.collectAsStateWithLifecycle(emptyList()); val all by remember { app.dao.connections() }.collectAsStateWithLifecycle(emptyList())
    var newGroup by remember { mutableStateOf<String?>(null) }; val ctx = LocalContext.current
    val net = v.type != Protocol.LOCAL; val ssh = v.type == Protocol.SSH || v.type == Protocol.MOSH
    Editor(act, id == 0L, R.string.connection, !net || (v.host.isNotBlank() && ' ' !in v.host.trim() && validPort(port)), {
        val users = app.dao.routedThrough(id); if (users.isNotEmpty()) error(ctx.getString(R.string.used_as_jump, users.joinToString { it.title }))
        app.dao.delete(v); ConnectionsWidget.refresh(ctx)
    }, { app.dao.save(v.copy(name = v.name.ifBlank { if (net) "" else app.getString(R.string.local_shell) + if (v.adb) " (ADB)" else "" }, host = if (net || v.adb) v.host.trim() else "", port = if (net) port.toInt() else 0, viaId = v.viaId.takeIf { ssh })); ConnectionsWidget.refresh(ctx) }) {
        Field(v.name, { c = v.copy(name = it) }, stringResource(R.string.name))
        Pick(stringResource(R.string.type), Protocol.entries.map { it to if (it == Protocol.LOCAL) stringResource(R.string.local_shell) else it.name }, v.type) { t ->
            if (port == v.type.defaultPort.toString() || !validPort(port)) port = t.defaultPort.toString(); c = v.copy(type = t, host = if (net) v.host else "") }
        if (net) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(v.host, { c = v.copy(host = it) }, stringResource(R.string.address), Modifier.weight(1f)); Field(port, { port = it.filter(Char::isDigit).take(5) }, stringResource(R.string.port), Modifier.width(100.dp), number = true, error = !validPort(port))
        }
        if (!net) Toggle(stringResource(R.string.adb_shell), v.adb, stringResource(R.string.adb_shell_hint)) { c = v.copy(host = if (it) Connection.ADB else "") }
        if (net && (v.viaId == null || !ssh)) Pick(stringResource(R.string.ip_version), listOf(IpFamily.AUTO to stringResource(R.string.ip_auto), IpFamily.V4 to stringResource(R.string.ip_v4), IpFamily.V6 to stringResource(R.string.ip_v6)), v.family) { c = v.copy(family = it) }
        if (v.type == Protocol.TELNET) Text(stringResource(R.string.telnet_warning), color = MaterialTheme.colorScheme.error)
        if (ssh) Pick(stringResource(R.string.identity), listOf<Pair<Long?, String>>(null to stringResource(R.string.ask_every_time)) + ids.map { it.id to it.name }, v.identityId, stringResource(R.string.new_item) to { act.nav.navigate("identity/0") }) { c = v.copy(identityId = it) }
        Pick(stringResource(R.string.group), listOf<Pair<Long?, String>>(null to stringResource(R.string.no_group)) + groups.map { it.id to it.name }, v.groupId, stringResource(R.string.new_item) to { newGroup = "" }) { c = v.copy(groupId = it) }
        if (v.type != Protocol.TELNET) Pick(stringResource(R.string.run_snippet), listOf<Pair<Long?, String>>(null to stringResource(R.string.none)) + snippets.map { it.id to it.name }, v.snippetId) { c = v.copy(snippetId = it) }
        if (ssh) {
            Pick(stringResource(R.string.via), listOf<Pair<Long?, String>>(null to stringResource(R.string.direct)) + all.filter { it.id != id && it.type == Protocol.SSH }.map { it.id to it.title }, v.viaId) { c = v.copy(viaId = it) }
            Toggle(stringResource(R.string.keep_session), v.keepSession, stringResource(R.string.keep_session_hint)) { c = v.copy(keepSession = it) }
            if (v.type == Protocol.MOSH) Field(v.moshCommand, { c = v.copy(moshCommand = it) }, stringResource(R.string.mosh_command), hint = MoshProvider.DEFAULT_COMMAND)
            if (v.type == Protocol.SSH) Toggle(stringResource(R.string.agent_forwarding), v.agentForwarding, stringResource(R.string.agent_hint)) { c = v.copy(agentForwarding = it) }
            Toggle(stringResource(R.string.legacy), v.legacyAlgorithms, stringResource(R.string.legacy_hint)) { c = v.copy(legacyAlgorithms = it) }
        }
        Toggle(stringResource(R.string.backspace_h), v.backspaceCtrlH) { c = v.copy(backspaceCtrlH = it) }
    }
    newGroup?.let { n -> AlertDialog({ newGroup = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.group)) }, text = { Field(n, { newGroup = it }, stringResource(R.string.name)) },
        confirmButton = { TextButton({ newGroup = null; act.run { c = c?.copy(groupId = app.dao.save(Group(name = n.trim()))) } }, enabled = n.isNotBlank()) { Text(stringResource(R.string.save)) } }) }
}

private suspend fun forgetPhoneKeys() = withContext(Dispatchers.IO) { runCatching { PhoneKeys.keepOnly(app.dao.allIdentities().mapNotNull { it.phoneKey }.toSet()) } }

@Composable fun IdentityEditor(act: Actions, id: Long) {
    var old by remember { mutableStateOf<Identity?>(null) }; var loaded by remember { mutableStateOf(id == 0L) }
    var name by remember { mutableStateOf("") }; var user by remember { mutableStateOf("") }; var pass by remember { mutableStateOf("") }; var phrase by remember { mutableStateOf("") }
    var key by remember { mutableStateOf<KeyInfo?>(null) }; var paste by remember { mutableStateOf<String?>(null) }; var gen by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf<String?>(null) }; var place by remember { mutableStateOf<PhoneKeys.Place?>(null) }; var inPhone by remember { mutableStateOf(false) }; var cert by remember { mutableStateOf("") }
    val ctx = LocalContext.current; val bad = stringResource(R.string.bad_key)
    LaunchedEffect(id) { if (id != 0L) app.dao.identity(id)?.let { i ->
        old = i; name = i.name; user = i.username
        withContext(Dispatchers.IO) { pass = Vault.openText(i.password).orEmpty(); phrase = Vault.openText(i.passphrase).orEmpty(); i.privateKey?.let { key = KeyInfo(Vault.open(it), i.publicKey, i.fingerprint, i.passphrase != null) }; cert = i.certificate.orEmpty()
            i.phoneKey?.let { phone = it; place = PhoneKeys.place(it); key = KeyInfo(ByteArray(0), i.publicKey, i.fingerprint, false) } }
        loaded = true
    } }
    fun import(b: ByteArray) { key = runCatching { Keys.parse(b, null) }.getOrElse { act.toast(if (it.message == SkKey.LOCKED) localized(SkKey.LOCKED) else bad); return } }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) act.run {
        val b = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(u)!!.use { s -> val a = ByteArray(65537); var n = 0; while (n < a.size) { val r = s.read(a, n, a.size - n); if (r < 0) break; n += r }; a.copyOf(n) } }
        if (b.size > 65536) act.toast(bad) else import(b)
    } }
    if (!loaded) return
    Editor(act, id == 0L, R.string.identity, name.isNotBlank() || user.isNotBlank(), { app.dao.delete(old!!); forgetPhoneKeys() }, {
        withContext(Dispatchers.Default) {
            var k = key
            // Check a key with its passphrase now, so that an error does not surface when connecting.
            if (k != null && k.encrypted && phrase.isNotEmpty()) k = runCatching { Keys.parse(k!!.privateKey, phrase) }.getOrElse { error(ctx.getString(R.string.bad_passphrase)) }
            val c = cert.trim().takeIf { it.isNotEmpty() && k != null }?.let { t -> runCatching { Keys.certificate(t, k!!.publicKey) }.getOrElse { error(ctx.getString(R.string.bad_certificate)) } }
            app.dao.save(Identity(id, name.ifBlank { user }.trim(), user.trim(), Vault.seal(pass), k?.privateKey?.takeIf { phone == null }?.let(Vault::seal), Vault.seal(phrase.takeIf { k?.encrypted == true }), k?.publicKey, k?.fingerprint, phone, c)); forgetPhoneKeys()
        }
    }) {
        Field(name, { name = it }, stringResource(R.string.name)); Field(user, { user = it }, stringResource(R.string.username)); Field(pass, { pass = it }, stringResource(R.string.password), secret = true, hint = stringResource(R.string.password_hint))
        Header(stringResource(R.string.private_key))
        val k = key
        if (k == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ gen = true }, enabled = !busy) { Text(stringResource(R.string.generate)) }; OutlinedButton({ file.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.from_file)) }; OutlinedButton({ paste = "" }) { Text(stringResource(R.string.paste)) } }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            k.publicKey?.let { SelectionContainer { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } }
            k.fingerprint?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            if (k.encrypted) Field(phrase, { phrase = it }, stringResource(R.string.passphrase), secret = true, hint = stringResource(R.string.password_hint))
            if (phone != null) Text(stringResource(when (place) { PhoneKeys.Place.CHIP -> R.string.key_in_chip; PhoneKeys.Place.PROCESSOR -> R.string.key_in_processor; PhoneKeys.Place.SYSTEM -> R.string.key_in_system; null -> R.string.key_gone }), color = if (place == null || place == PhoneKeys.Place.SYSTEM) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Field(cert, { cert = it }, stringResource(R.string.certificate), hint = stringResource(R.string.certificate_hint))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { k.publicKey?.let { Button({ ctx.copy(it) }) { Text(stringResource(R.string.copy_public)) } }; OutlinedButton({ key = null; phrase = ""; phone = null; cert = "" }) { Text(stringResource(R.string.remove_key)) } }
        }
    }
    if (gen) AlertDialog({ gen = false }, confirmButton = {}, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.generate)) }, text = { Column { KeyKind.entries.forEach { kind ->
        TextButton({ gen = false; busy = true; act.run { try { key = withContext(Dispatchers.Default) { Keys.generate(kind, "tap2shell") } } finally { busy = false } } }) { Text(kind.name.replace('_', '-') + if (kind == KeyKind.ED25519) " ★" else "") } }
        TextButton({ gen = false; inPhone = true }) { Text(stringResource(R.string.gen_phone)) }
        if (SecurityKeys.supported(ctx)) TextButton({ gen = false; busy = true; act.run { try { key = withContext(Dispatchers.IO) { Keys.parse(SkKey.create(app.prompts.prompter(act), "tap2shell").write(), null) } } finally { busy = false } } }) { Text(stringResource(R.string.gen_security_key)) } } })
    if (inPhone) { val can = remember { PhoneKeys.canConfirm(ctx, app.lock.strongBiometric(act.activity)) }; var confirm by remember { mutableStateOf(can) }
        AlertDialog({ inPhone = false }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.gen_phone)) }, dismissButton = { TextButton({ inPhone = false }) { Text(stringResource(R.string.cancel)) } },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(stringResource(R.string.gen_phone_hint)); Toggle(stringResource(R.string.confirm_each), confirm, stringResource(if (can) R.string.confirm_each_hint else R.string.confirm_unavailable), can) { confirm = it } } },
            confirmButton = { TextButton({ inPhone = false; busy = true; act.run { try { val m = withContext(Dispatchers.IO) { PhoneKeys.create(ctx, confirm) }; phone = m.alias; place = m.place
                key = KeyInfo(ByteArray(0), m.publicLine, Keys.fingerprint(java.util.Base64.getDecoder().decode(m.publicLine.split(' ')[1])), false) } finally { busy = false } } }) { Text(stringResource(R.string.generate)) } }) }
    paste?.let { t -> AlertDialog({ paste = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.private_key)) }, text = { Field(t, { paste = it }, "-----BEGIN …", lines = 5, secret = true) },
        confirmButton = { TextButton({ import((t.trim() + "\n").toByteArray()); paste = null }) { Text(stringResource(R.string.ok)) } }) }
}

@Composable fun SnippetEditor(act: Actions, id: Long) {
    var s by remember { mutableStateOf<Snippet?>(if (id == 0L) Snippet(name = "", content = "") else null) }
    LaunchedEffect(id) { if (id != 0L) s = app.dao.snippet(id) }
    val v = s ?: return
    Editor(act, id == 0L, R.string.snippet, v.name.isNotBlank() && v.content.isNotBlank(), { app.dao.delete(v) }, { app.dao.save(v) }) {
        Field(v.name, { s = v.copy(name = it) }, stringResource(R.string.name)); Field(v.content, { s = v.copy(content = it) }, stringResource(R.string.commands), lines = 5, hint = stringResource(R.string.snippet_hint))
    }
}

@Composable fun ForwardEditor(act: Actions, id: Long) {
    var s by remember { mutableStateOf<PortForward?>(if (id == 0L) PortForward() else null) }; var lp by remember { mutableStateOf("8080") }; var rp by remember { mutableStateOf("80") }
    LaunchedEffect(id) { if (id != 0L) app.dao.forward(id)?.let { s = it; lp = it.localPort.toString(); rp = it.remotePort.toString() } }
    val v = s ?: return
    val hosts by remember { app.dao.connections() }.collectAsStateWithLifecycle(emptyList()); val socks = v.mode == ForwardMode.SOCKS
    // Android apps cannot use ports below 1024.
    val lpOk = validPort(lp) && (v.mode == ForwardMode.REMOTE || lp.toInt() >= 1024); val rpOk = socks || validPort(rp)
    Editor(act, id == 0L, R.string.forward, v.connectionId != 0L && lpOk && rpOk && v.host.isNotBlank(), { app.sessions.stopForward(id); app.dao.delete(v) },
        { app.sessions.stopForward(id); app.dao.save(v.copy(localPort = lp.toInt(), remotePort = if (socks) 0 else rp.toInt(), host = v.host.trim())) }) {
        Field(v.name, { s = v.copy(name = it) }, stringResource(R.string.name))
        Pick(stringResource(R.string.connection), hosts.filter { it.type == Protocol.SSH || it.type == Protocol.MOSH }.map { it.id to it.title }, v.connectionId) { s = v.copy(connectionId = it) }
        Pick(stringResource(R.string.type), ForwardMode.entries.map { it to stringResource(when (it) { ForwardMode.LOCAL -> R.string.mode_local; ForwardMode.REMOTE -> R.string.mode_remote; ForwardMode.SOCKS -> R.string.mode_socks }) }, v.mode) { s = v.copy(mode = it) }
        Field(lp, { lp = it.filter(Char::isDigit).take(5) }, stringResource(R.string.local_port), number = true, error = !lpOk, hint = if (!lpOk) stringResource(R.string.port_hint) else null)
        if (!socks) { Field(v.host, { s = v.copy(host = it) }, stringResource(R.string.target_host)); Field(rp, { rp = it.filter(Char::isDigit).take(5) }, stringResource(R.string.remote_port), number = true, error = !rpOk) }
        if (v.mode == ForwardMode.LOCAL) Toggle(stringResource(R.string.open_browser), v.openInBrowser) { s = v.copy(openInBrowser = it) }
    }
}
