package com.symo.tap2shell

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.content.pm.*
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.Protocol

val Protocol.icon: ImageVector get() = when (this) { Protocol.SSH -> Icons.Default.Terminal; Protocol.MOSH -> Icons.Default.Wifi; Protocol.TELNET -> Icons.Default.SettingsEthernet; Protocol.LOCAL -> Icons.Default.PhoneAndroid }
fun Context.copy(text: String) { getSystemService<ClipboardManager>()?.setPrimaryClip(ClipData.newPlainText("Tap2Shell", text)) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun HomeScreen(act: Actions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(R.string.connections to Icons.Default.Dns, R.string.forwards to Icons.Default.SwapHoriz, R.string.identities to Icons.Default.Key, R.string.snippets to Icons.Default.Code)
    Scaffold(
        topBar = { TopAppBar({ Text(stringResource(if (tab == 0) R.string.app_name else tabs[tab].first)) }, actions = {
            IconButton({ act.nav.navigate("settings") }) { Icon(Icons.Default.Settings, stringResource(R.string.settings)) }
        }) },
        bottomBar = { NavigationBar { tabs.forEachIndexed { i, (t, ic) -> NavigationBarItem(tab == i, { tab = i }, { Icon(ic, null) }, label = { Text(stringResource(t), maxLines = 1, overflow = TextOverflow.Ellipsis) }) } } },
        floatingActionButton = { FloatingActionButton({ act.nav.navigate(listOf("connection", "forward", "identity", "snippet")[tab] + "/0") }) { Icon(Icons.Default.Add, stringResource(R.string.add)) } },
    ) { pad -> Box(Modifier.padding(pad).fillMaxSize()) { when (tab) { 0 -> Connections(act); 1 -> Forwards(act); 2 -> Identities(act); else -> Snippets(act) } } }
}

@Composable private fun Empty(text: Int) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant) }
private val bottomGap = PaddingValues(bottom = 88.dp)

@Composable fun Menu(items: List<Triple<Int, ImageVector, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
        DropdownMenu(open, { open = false }) { ScreenGuard.ForThisWindow(); items.forEach { (t, i, f) -> DropdownMenuItem({ Text(stringResource(t)) }, { open = false; f() }, leadingIcon = { Icon(i, null) }) } }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun Connections(act: Actions) {
    val all by remember { app.dao.connections() }.collectAsStateWithLifecycle(null)
    val groups by remember { app.dao.groups() }.collectAsStateWithLifecycle(emptyList())
    val live by app.sessions.terminals.collectAsStateWithLifecycle(); val fresh by Updates.available.collectAsStateWithLifecycle()
    var q by rememberSaveable { mutableStateOf("") }; var delete by remember { mutableStateOf<Connection?>(null) }; var end by remember { mutableStateOf<LiveSession?>(null) }
    val target = QuickConnect.parse(q); val ctx = LocalContext.current
    fun go() { if (target != null && ('@' in q || '.' in q || ':' in q || all.orEmpty().none { it.title.contains(q, true) })) { act.open(target.connection, target.user); q = "" } }
    val shown = all.orEmpty().filter { q.isBlank() || it.title.contains(q, true) || it.host.contains(q, true) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = bottomGap) {
        item { OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), placeholder = { Text(stringResource(R.string.quick_hint)) }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (target != null) IconButton(::go) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.connect)) } },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri), keyboardActions = KeyboardActions(onGo = { go() })) }
        fresh?.let { v -> item(key = "new") { ListItem({ Text(stringResource(R.string.new_version, v)) }, Modifier.clickable { Updates.open(ctx) }, leadingContent = { Icon(Icons.Default.NewReleases, null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = { IconButton({ Updates.dismiss() }) { Icon(Icons.Default.Close, stringResource(R.string.hide)) } }) } }
        if (live.isNotEmpty()) {
            item { Header(stringResource(R.string.active_sessions)) }
            items(live, { "s${it.id}" }) { s ->
                val st by s.state.collectAsStateWithLifecycle()
                ListItem({ Text(s.title) }, Modifier.clickable { act.show(s) }, supportingContent = { Text(stringResource(st.label)) },
                    leadingContent = { Icon((s.connection?.type ?: Protocol.SSH).icon, null, tint = if (st == State.CONNECTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) },
                    trailingContent = { IconButton({ if (st == State.CLOSED) app.sessions.close(s) else end = s }) { Icon(Icons.Default.Close, stringResource(R.string.disconnect)) } })
            }
        }
        val names = groups.associate { it.id to it.name }
        shown.groupBy { it.groupId }.toList().sortedBy { (g, _) -> names[g]?.lowercase() ?: "" }.forEach { (g, list) ->
            if (g != null || names.isNotEmpty() || live.isNotEmpty()) item(key = "g$g") { Header(names[g] ?: stringResource(R.string.no_group)) }
            items(list, { it.id }) { c ->
                ListItem({ Text(c.title) }, Modifier.combinedClickable(onLongClick = { act.nav.navigate("connection/${c.id}") }) { act.open(c) }, leadingContent = { Icon(c.type.icon, c.type.name) },
                    supportingContent = { Text(if (c.adb) stringResource(R.string.local_shell) + " · ADB" else if (c.type == Protocol.LOCAL) stringResource(R.string.local_shell) else "${c.type.name.lowercase()} · ${c.host}:${c.port}") },
                    trailingContent = { Menu(buildList {
                        add(Triple(R.string.edit, Icons.Default.Edit) { act.nav.navigate("connection/${c.id}") })
                        if (c.type == Protocol.SSH || c.type == Protocol.MOSH) {
                            add(Triple(R.string.files_scp, Icons.Default.Folder) { act.files(c, true) }); add(Triple(R.string.files, Icons.Default.Folder) { act.files(c, false) })
                        }
                        if (c.type != Protocol.LOCAL || c.adb) add(Triple(R.string.conn_log, Icons.AutoMirrored.Filled.Subject) { act.log(c) })
                        add(Triple(R.string.duplicate, Icons.Default.ContentCopy) { act.run { act.nav.navigate("connection/" + app.dao.save(c.copy(id = 0, name = c.title + " 2", useCount = 0))) } })
                        if (ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) add(Triple(R.string.shortcut, Icons.Default.AddToHomeScreen) {
                            ShortcutManagerCompat.requestPinShortcut(ctx, ShortcutInfoCompat.Builder(ctx, "c${c.id}").setShortLabel(c.title).setIcon(IconCompat.createWithResource(ctx, R.mipmap.ic_launcher)).setIntent(LaunchActivity.intent(ctx, c.id)).build(), null); Unit
                        })
                        add(Triple(R.string.delete, Icons.Default.Delete) { delete = c })
                    }) })
            }
        }
    }
    if (all?.isEmpty() == true && live.isEmpty()) Empty(R.string.no_connections)
    end?.let { s -> AskDisconnect(s, { end = null }) { app.sessions.close(s) } }
    delete?.let { c -> Ask(stringResource(R.string.delete), c.title, stringResource(R.string.delete), { delete = null }) { delete = null; act.run {
        val users = app.dao.routedThrough(c.id)
        if (users.isNotEmpty()) act.toast(ctx.getString(R.string.used_as_jump, users.joinToString { it.title }))
        else { app.dao.delete(c); app.logs.forget(c); ShortcutManagerCompat.disableShortcuts(ctx, listOf("c${c.id}"), null); ConnectionsWidget.refresh(ctx) }
    } } }
}
@Composable fun AskDisconnect(s: LiveSession, dismiss: () -> Unit, f: () -> Unit) = Ask(stringResource(R.string.disconnect), s.title + "\n\n" + stringResource(R.string.disconnect_sure), stringResource(R.string.disconnect), dismiss) { dismiss(); f() }
val State.label get() = when (this) { State.CONNECTING -> R.string.connecting; State.CONNECTED -> R.string.connected; State.CLOSED -> R.string.closed }
@Composable fun Header(t: String) = Text(t, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)

fun describe(f: PortForward) = when (f.mode) {
    ForwardMode.LOCAL -> "127.0.0.1:${f.localPort} → ${f.host}:${f.remotePort}"
    ForwardMode.REMOTE -> "${f.host}:${f.localPort} ← :${f.remotePort}"
    ForwardMode.SOCKS -> "SOCKS5 127.0.0.1:${f.localPort}"
}
@Composable private fun Forwards(act: Actions) {
    val all by remember { app.dao.forwards() }.collectAsStateWithLifecycle(null)
    val hosts by remember { app.dao.connections() }.collectAsStateWithLifecycle(emptyList()); val live by app.sessions.forwards.collectAsStateWithLifecycle()
    if (all?.isEmpty() == true) Empty(R.string.no_forwards)
    LazyColumn(contentPadding = bottomGap) { items(all.orEmpty(), { it.id }) { f ->
        val l = live[f.id]; val host = hosts.find { it.id == f.connectionId }?.title.orEmpty()
        ListItem({ Text(f.name.ifBlank { describe(f) }) }, Modifier.clickable { act.nav.navigate("forward/${f.id}") },
            supportingContent = { Text(host + " · " + describe(f)) },
            trailingContent = { Switch(l != null, { if (it) act.forward(f) else app.sessions.stopForward(f.id) }) })
    } }
}
@Composable private fun Identities(act: Actions) {
    val all by remember { app.dao.identities() }.collectAsStateWithLifecycle(null)
    if (all?.isEmpty() == true) Empty(R.string.no_identities)
    LazyColumn(contentPadding = bottomGap) { items(all.orEmpty(), { it.id }) { i ->
        ListItem({ Text(i.name) }, Modifier.clickable { act.nav.navigate("identity/${i.id}") }, leadingContent = { Icon(if (i.phoneKey != null) Icons.Default.PhoneAndroid else if (i.privateKey != null) Icons.Default.Key else Icons.Default.Person, null) },
            supportingContent = { Text(listOfNotNull(i.username.ifBlank { null }, i.publicKey?.substringBefore(' ')).joinToString(" · ")) })
    } }
}
@Composable private fun Snippets(act: Actions) {
    val all by remember { app.dao.snippets() }.collectAsStateWithLifecycle(null)
    if (all?.isEmpty() == true) Empty(R.string.no_snippets)
    LazyColumn(contentPadding = bottomGap) { items(all.orEmpty(), { it.id }) { s ->
        ListItem({ Text(s.name) }, Modifier.clickable { act.nav.navigate("snippet/${s.id}") }, supportingContent = { Text(s.content, maxLines = 2, overflow = TextOverflow.Ellipsis) })
    } }
}
