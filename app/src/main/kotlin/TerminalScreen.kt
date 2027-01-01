package com.symo.tap2shell

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.KeyLayout
import com.symo.tap2shell.data.VolumeKeys
import com.symo.tap2shell.transport.Protocol
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalHost
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Properties
import kotlin.math.abs

object TerminalThemes {
    private const val ANSI = "#21222c #ff5555 #50fa7b #f1fa8c #6272a4 #ff79c6 #8be9fd #f8f8f2 #6272a4 #ff6e6e #69ff94 #ffffa5 #d6acff #ff92df #a4ffff #ffffff"
    private const val SOLAR = "#073642 #dc322f #859900 #b58900 #268bd2 #d33682 #2aa198 #eee8d5 #586e75 #cb4b16 #586e75 #657b83 #839496 #6c71c4 #93a1a1 #fdf6e3"
    /** name -> background, foreground, 16 colors (null means the defaults) */
    val all = linkedMapOf("dark" to Triple("#000000", "#e6e6e6", null), "light" to Triple("#ffffff", "#1a1a1a", "#000000 #b3261e #1b7f3b #8a6500 #1f5fbf #8e2a9c #0b7a83 #6b6b6b #555555 #d33a30 #23994a #a67a00 #2f74dd #a93bb8 #12929c #3a3a3a"),
        "dracula" to Triple("#282a36", "#f8f8f2", ANSI), "solarized-dark" to Triple("#002b36", "#93a1a1", SOLAR), "solarized-light" to Triple("#fdf6e3", "#586e75", SOLAR),
        "gruvbox-dark" to Triple("#282828", "#ebdbb2", "#282828 #cc241d #98971a #d79921 #458588 #b16286 #689d6a #a89984 #928374 #fb4934 #b8bb26 #fabd2f #83a598 #d3869b #8ec07c #ebdbb2"),
        "gruvbox-light" to Triple("#fbf1c7", "#3c3836", "#fbf1c7 #cc241d #98971a #d79921 #458588 #b16286 #689d6a #7c6f64 #928374 #9d0006 #79740e #b57614 #076678 #8f3f71 #427b58 #3c3836"),
        "nord" to Triple("#2e3440", "#d8dee9", "#3b4252 #bf616a #a3be8c #ebcb8b #81a1c1 #b48ead #88c0d0 #e5e9f0 #616e88 #bf616a #a3be8c #ebcb8b #81a1c1 #b48ead #8fbcbb #eceff4"),
        "monokai" to Triple("#272822", "#f8f8f2", "#272822 #f92672 #a6e22e #f4bf75 #66d9ef #ae81ff #a1efe4 #f8f8f2 #75715e #f92672 #a6e22e #f4bf75 #66d9ef #ae81ff #a1efe4 #f9f8f5"),
        "one-dark" to Triple("#282c34", "#abb2bf", "#282c34 #e06c75 #98c379 #e5c07b #61afef #c678dd #56b6c2 #abb2bf #5c6370 #e06c75 #98c379 #e5c07b #61afef #c678dd #56b6c2 #ffffff"),
        "tokyo-night" to Triple("#1a1b26", "#c0caf5", "#15161e #f7768e #9ece6a #e0af68 #7aa2f7 #bb9af7 #7dcfff #a9b1d6 #565f89 #f7768e #9ece6a #e0af68 #7aa2f7 #bb9af7 #7dcfff #c0caf5"),
        "catppuccin-mocha" to Triple("#1e1e2e", "#cdd6f4", "#45475a #f38ba8 #a6e3a1 #f9e2af #89b4fa #f5c2e7 #94e2d5 #bac2de #6c7086 #f38ba8 #a6e3a1 #f9e2af #89b4fa #f5c2e7 #94e2d5 #a6adc8"),
        "catppuccin-latte" to Triple("#eff1f5", "#4c4f69", "#5c5f77 #d20f39 #40a02b #df8e1d #1e66f5 #ea76cb #179299 #6c6f85 #6c6f85 #d20f39 #40a02b #df8e1d #1e66f5 #ea76cb #179299 #4c4f69"),
        "rose-pine" to Triple("#191724", "#e0def4", "#26233a #eb6f92 #31748f #f6c177 #9ccfd8 #c4a7e7 #ebbcba #e0def4 #6e6a86 #eb6f92 #31748f #f6c177 #9ccfd8 #c4a7e7 #ebbcba #e0def4"))
    fun background(name: String) = android.graphics.Color.parseColor((all[name] ?: all.getValue("dark")).first)
    fun apply(name: String) {
        val (bg, fg, ansi) = all[name] ?: all.getValue("dark"); val p = Properties()
        p["background"] = bg; p["foreground"] = fg; p["cursor"] = fg
        ansi?.split(' ')?.forEachIndexed { i, c -> p["color$i"] = c }
        TerminalColors.COLOR_SCHEME.updateWith(p)
        app.sessions.terminals.value.forEach { it.terminal.emulator?.mColors?.reset() }
    }
}

/** Modifier keys of the extra rows: they apply to the next key press only. */
private class Mods { var ctrl by mutableStateOf(false); var alt by mutableStateOf(false); fun clear() { ctrl = false; alt = false } }

private class ViewClient(val session: LiveSession, val mods: Mods, val host: TerminalHost, val font: (Int) -> Unit, val link: (List<String>) -> Unit, val tapped: () -> Unit) : TerminalViewClient {
    private val view = host.terminal
    override fun onScale(scale: Float): Float { if (abs(scale - 1f) > 0.1f) { font(if (scale > 1) 1 else -1); return 1f }; return scale }
    /** Only the icon opens the keyboard: a tap returns input to the terminal and shows the buttons of the hidden bar. */
    override fun onSingleTapUp(e: MotionEvent?) { view.requestFocus(); val u = e?.let(host::linksAt).orEmpty(); if (u.isNotEmpty()) link(u) else tapped() }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true // no suggestions or dictionary: passwords are typed in a terminal
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(code: Int, e: KeyEvent, s: TerminalSession): Boolean {
        val vol = app.settings.prefs.value.volumeKeys; val d = when (code) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> 0 }
        if (d != 0 && vol != VolumeKeys.SYSTEM) {
            if (vol == VolumeKeys.FONT_SIZE) font(d) else view.handleKeyCode(if (d > 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, 0)
            return true
        }
        if (!KeyEvent.isModifierKey(code) && !e.isSystem) host.scrollToBottom()
        if (code == KeyEvent.KEYCODE_DEL && session.connection?.backspaceCtrlH == true) { s.write("\b"); return true }
        return false
    }
    override fun onKeyUp(code: Int, e: KeyEvent) = (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) && app.settings.prefs.value.volumeKeys != VolumeKeys.SYSTEM
    override fun onLongPress(e: MotionEvent?) = false
    override fun readControlKey() = mods.ctrl
    override fun readAltKey() = mods.alt
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(cp: Int, ctrl: Boolean, s: TerminalSession): Boolean { host.scrollToBottom(); if (mods.ctrl || mods.alt) view.post { mods.clear() }; return false }
    override fun onEmulatorSet() {}
    override fun logError(t: String?, m: String?) = session.logError(t, m)
    override fun logWarn(t: String?, m: String?) = session.logWarn(t, m)
    override fun logInfo(t: String?, m: String?) {}
    override fun logDebug(t: String?, m: String?) {}
    override fun logVerbose(t: String?, m: String?) {}
    override fun logStackTraceWithMessage(t: String?, m: String?, e: Exception?) = session.logStackTraceWithMessage(t, m, e)
    override fun logStackTrace(t: String?, e: Exception?) = session.logStackTrace(t, e)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TerminalScreen(act: Actions, id: Long) {
    val all by app.sessions.terminals.collectAsStateWithLifecycle(); val s = all.find { it.id == id }
    if (s == null) { LaunchedEffect(Unit) { act.nav.popBackStack("home", false) }; return }
    val p by app.settings.prefs.collectAsStateWithLifecycle(); val state by s.state.collectAsStateWithLifecycle()
    val a = LocalActivity.current!!; val dens = LocalContext.current.resources.displayMetrics.scaledDensity
    val snippets by remember { app.dao.snippets() }.collectAsStateWithLifecycle(emptyList()); var pickSnippet by remember { mutableStateOf(false) }; var pickSession by remember { mutableStateOf(false) }
    val mods = remember(s) { Mods() }; val bg = TerminalThemes.background(p.terminalTheme)
    var search by rememberSaveable(id) { mutableStateOf<String?>(null) }; val rows = remember(p.keys) { KeyLayout.parse(p.keys) }
    var taps by remember { mutableIntStateOf(0) }; val ownKeyboard = !p.extraKeys || rows.take(2).none { KeyLayout.KEYBOARD in it }
    fun reconnect() { app.sessions.close(s); act.open(s.connection!!, QuickConnect.parse(s.title)?.user?.takeIf { s.connection.id == 0L }) }
    val scope = app.scope; val pickFiles = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { u -> if (u.isNotEmpty()) scope.launch { s.attach(u) } }
    val attach: (() -> Unit)? = if (s.connection?.type != Protocol.TELNET) { { pickFiles.launch(arrayOf("*/*")) } } else null; val upload by s.upload.collectAsStateWithLifecycle()
    var end by remember(s) { mutableStateOf(false) }; var link by remember(s) { mutableStateOf<List<String>?>(null) }; val watched by s.watched.collectAsStateWithLifecycle()
    link?.let { u -> LinkDialog(u) { link = null } }
    fun close() { app.sessions.close(s); act.nav.popBackStack("home", false) }
    fun disconnect() { if (state == State.CLOSED) close() else end = true }
    if (end) AskDisconnect(s, { end = false }, ::close)
    val log: (() -> Unit)? = s.connection?.takeIf { it.type != Protocol.LOCAL || it.adb }?.let { c -> { act.log(c) } }
    fun font(d: Int) = app.settings.update { it.copy(fontSize = (it.fontSize + d).coerceIn(6, 40)) }
    DisposableEffect(p.keepScreenOn) { val f = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON; if (p.keepScreenOn) a.window.addFlags(f); onDispose { a.window.clearFlags(f) } }
    // Also when it ended behind the lock. A finished session opened from the menu stays on the screen.
    val sawLive = rememberSaveable(id) { state != State.CLOSED }
    LaunchedEffect(s) { s.ended.collect { if (it && sawLive) { s.host?.let(::hideKeyboard); act.nav.popBackStack("home", false) } } }
    LaunchedEffect(p.terminalTheme) { TerminalThemes.apply(p.terminalTheme); s.view?.run { setBackgroundColor(bg); invalidate() } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().imePadding()) {
        val query = search
        if (query != null) SearchBar(s, query, { search = it }) { search = null }
        else if (p.topBar) Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ act.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            Box(Modifier.weight(1f)) {
                Text(s.title + "  ▾", Modifier.fillMaxWidth().clickable { pickSession = true }.padding(vertical = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                DropdownMenu(pickSession, { pickSession = false }) { ScreenGuard.ForThisWindow()
                    if (all.size > 1) all.forEach { o -> DropdownMenuItem({ Text(o.title) }, { pickSession = false; act.show(o) }) }
                    if (all.size > 1) HorizontalDivider(); if (state != State.CLOSED) WatchItem(watched) { pickSession = false; s.watch(!watched) }
                    if (log != null) { DropdownMenuItem({ Text(stringResource(R.string.conn_log)) }, { pickSession = false; log() }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Subject, null) }) } }
            }
            if (state == State.CONNECTING) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            if (attach != null && state == State.CONNECTED) IconButton(attach) { Icon(Icons.Default.AttachFile, stringResource(R.string.attach)) }
            if (state == State.CLOSED) IconButton(::reconnect) { Icon(Icons.Default.Refresh, stringResource(R.string.reconnect)) }
            IconButton({ search = "" }) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
            IconButton({ s.paste() }) { Icon(Icons.Default.ContentPaste, stringResource(R.string.paste)) }
            Box {
                IconButton({ pickSnippet = true }) { Icon(Icons.Default.Code, stringResource(R.string.snippets)) }
                DropdownMenu(pickSnippet, { pickSnippet = false }) { ScreenGuard.ForThisWindow()
                    if (snippets.isEmpty()) DropdownMenuItem({ Text(stringResource(R.string.no_snippets)) }, { pickSnippet = false })
                    snippets.forEach { x -> DropdownMenuItem({ Text(x.name) }, { pickSnippet = false; s.send(x.content) }) } }
            }
            if (ownKeyboard) IconButton({ toggleKeyboard(s) }) { Icon(Icons.Default.Keyboard, stringResource(R.string.keyboard)) } // otherwise there is no way to open it
            IconButton(::disconnect) { Icon(Icons.Default.Close, stringResource(R.string.disconnect)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        key(s.id) {
            AndroidView({ ctx ->
                TerminalHost(ctx).also { h -> val v = h.terminal
                    TerminalThemes.apply(p.terminalTheme)
                    v.setBackgroundColor(bg); v.isFocusable = true; v.isFocusableInTouchMode = true; v.keepScreenOn = false
                    v.setTerminalViewClient(ViewClient(s, mods, h, ::font, { link = it }) { taps++ })
                    v.setTextSize((p.fontSize * dens).toInt()); v.setTypeface(Fonts.typeface(p.font)); h.tag = p.font; v.attachSession(s.terminal); s.host = h; Notices.clear(s)
                    // requestFocus() has no effect before the view is in the window, and a hardware keyboard would stay silent until the first tap.
                    v.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener { override fun onViewAttachedToWindow(x: android.view.View) { x.post { x.requestFocus() } }; override fun onViewDetachedFromWindow(x: android.view.View) {} })
                }
            }, Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "terminal" },
                onRelease = { if (s.host === it) s.host = null }) { h -> val v = h.terminal; h.setSpeakable(p.speakTerminal)
                val px = (p.fontSize * dens).toInt(); if (v.tag != px) { v.tag = px; v.setTextSize(px) }
                if (h.tag != p.font) { h.tag = p.font; v.setTypeface(Fonts.typeface(p.font)) }
            }
        }
            if (!p.topBar && query == null) Floating(s, state, taps, ownKeyboard, all, snippets, Modifier.align(Alignment.TopEnd), { search = "" }, act::show, ::reconnect, ::disconnect, log, attach)
        }
        upload?.let { u -> val n by u.bytes.collectAsStateWithLifecycle(); Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${u.name} · ${android.text.format.Formatter.formatShortFileSize(a, n)}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis); TextButton({ u.cancelled = true }) { Text(stringResource(R.string.cancel)) } } }
        if (p.extraKeys) ExtraKeys(s, mods, rows)
    }
}

/** An open keyboard moves to the terminal together with the focus, so it must be hidden on the terminal's behalf. */
/** The system "save as" screen opens the keyboard for the file name, and Android 8 may leave it open over our window. Only the window that has the focus can hide it. */
suspend fun hideKeyboardOfPicker(v: android.view.View) {
    kotlinx.coroutines.withTimeoutOrNull(3000) { while (!v.hasWindowFocus()) kotlinx.coroutines.delay(50) } ?: return
    repeat(3) { hideKeyboard(v); kotlinx.coroutines.delay(200) } // it may still be on its way
}
fun hideKeyboard(v: android.view.View) { v.context.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(v.windowToken, 0) }
private fun toggleKeyboard(s: LiveSession) {
    val v = s.view ?: return; val imm = v.context.getSystemService<InputMethodManager>() ?: return
    v.requestFocus()
    if (ViewCompat.getRootWindowInsets(v)?.isVisible(WindowInsetsCompat.Type.ime()) == true) imm.hideSoftInputFromWindow(v.windowToken, 0) else imm.showSoftInput(v, 0)
}

/**
 * Replaces the hidden top bar: translucent buttons over the terminal. They appear on a tap and on opening and fade
 * by themselves; without a connection they stay, to show the state and offer to reconnect.
 */
@Composable private fun Floating(s: LiveSession, state: State, taps: Int, keyboard: Boolean, all: List<LiveSession>, snippets: List<com.symo.tap2shell.data.Snippet>, modifier: Modifier,
    search: () -> Unit, show: (LiveSession) -> Unit, reconnect: () -> Unit, disconnect: () -> Unit, log: (() -> Unit)?, attach: (() -> Unit)?) {
    var visible by remember { mutableStateOf(true) }; var menu by remember { mutableStateOf(false) }; var pick by remember { mutableStateOf(false) }; var used by remember { mutableIntStateOf(0) }
    val watched by s.watched.collectAsStateWithLifecycle()
    LaunchedEffect(taps, used, menu, state) { visible = true; if (!menu && state == State.CONNECTED) { delay(3000); visible = false } }
    if (!visible) return
    @Composable fun Round(icon: ImageVector, name: String, f: () -> Unit) = FilledTonalIconButton(f, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f))) { Icon(icon, name) }
    @Composable fun Item(t: Int, icon: ImageVector, f: () -> Unit) = DropdownMenuItem({ Text(stringResource(t)) }, { menu = false; f() }, leadingIcon = { Icon(icon, null) })
    Row(modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state == State.CONNECTING) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(20.dp), strokeWidth = 2.dp)
        if (keyboard) Round(Icons.Default.Keyboard, stringResource(R.string.keyboard)) { used++; toggleKeyboard(s) }
        Box {
            Round(Icons.Default.MoreVert, stringResource(R.string.more)) { pick = false; menu = true }
            DropdownMenu(menu, { menu = false }) { ScreenGuard.ForThisWindow()
                if (pick) {
                    if (snippets.isEmpty()) DropdownMenuItem({ Text(stringResource(R.string.no_snippets)) }, { menu = false })
                    snippets.forEach { x -> DropdownMenuItem({ Text(x.name) }, { menu = false; s.send(x.content) }) }
                } else {
                    if (all.size > 1) { all.forEach { o -> DropdownMenuItem({ Text(o.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, { menu = false; if (o !== s) show(o) }, trailingIcon = if (o === s) { { Icon(Icons.Default.Check, null) } } else null) }; HorizontalDivider() }
                    if (state == State.CLOSED) Item(R.string.reconnect, Icons.Default.Refresh, reconnect)
                    Item(R.string.search, Icons.Default.Search, search); Item(R.string.paste, Icons.Default.ContentPaste) { s.paste() }
                    if (attach != null && state == State.CONNECTED) Item(R.string.attach, Icons.Default.AttachFile, attach)
                    DropdownMenuItem({ Text(stringResource(R.string.snippets)) }, { pick = true }, leadingIcon = { Icon(Icons.Default.Code, null) })
                    if (state != State.CLOSED) WatchItem(watched) { menu = false; s.watch(!watched) }
                    if (log != null) Item(R.string.conn_log, Icons.AutoMirrored.Filled.Subject, log)
                    Item(R.string.disconnect, Icons.Default.Close, disconnect)
                }
            }
        }
    }
}

@Composable private fun WatchItem(on: Boolean, f: () -> Unit) = DropdownMenuItem({ Text(stringResource(R.string.watch)) }, f, leadingIcon = { Icon(Icons.Default.Notifications, null) }, trailingIcon = if (on) { { Icon(Icons.Default.Check, null) } } else null)

/** The text comes from the server, so the whole address is shown and nothing opens by itself. */
@Composable private fun LinkDialog(urls: List<String>, close: () -> Unit) { val c = LocalContext.current; var url by remember(urls) { mutableStateOf(urls.first()) }
    AlertDialog(close, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.open_link)) }, text = {
        // A program has broken the line, and where the address ends is a guess: let the user choose
        if (urls.size == 1) Text(url) else Column(Modifier.verticalScroll(rememberScrollState())) { urls.forEach { u -> Row(Modifier.fillMaxWidth().clickable { url = u }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(u == url, null); Text(u, Modifier.padding(start = 12.dp)) } } } },
        dismissButton = { Row { TextButton(close) { Text(stringResource(R.string.cancel)) }; TextButton({ close(); copyText("link", url, sensitive = false) }) { Text(stringResource(R.string.copy)) } } },
        confirmButton = { TextButton({ close(); runCatching { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addCategory(android.content.Intent.CATEGORY_BROWSABLE)) } }) { Text(stringResource(R.string.open_)) } }) }

/** Search row in place of the top bar. The up arrow goes to older matches. */
@Composable private fun SearchBar(s: LiveSession, query: String, change: (String) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }; var found by remember { mutableStateOf(0 to 0) }; val ime = LocalSoftwareKeyboardController.current
    DisposableEffect(s) { val h = s.host; h?.setOnFound { found = h.foundIndex + 1 to h.foundCount }; onDispose { h?.setOnFound(null); h?.find(""); h?.terminal?.let { t -> t.requestFocus(); hideKeyboard(t); t.post { hideKeyboard(t) } } } }
    LaunchedEffect(query) { delay(150); s.host?.find(query) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun end() { ime?.hide(); close() }
    BackHandler { end() }
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(::end) { Icon(Icons.Default.Close, stringResource(R.string.cancel)) }
        val label = stringResource(R.string.search)
        BasicTextField(query, change, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = label }, singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { ime?.hide(); s.host?.step(-1) }),
            decorationBox = { f -> Box { if (query.isEmpty()) Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant); f() } })
        if (query.isNotEmpty()) Text("${found.first}/${found.second}", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium)
        IconButton({ s.host?.step(-1) }, enabled = found.second > 0) { Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.previous)) }
        IconButton({ s.host?.step(1) }, enabled = found.second > 0) { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.next)) }
    }
}

private val codes = mapOf("ESC" to KeyEvent.KEYCODE_ESCAPE, "TAB" to KeyEvent.KEYCODE_TAB, "LEFT" to KeyEvent.KEYCODE_DPAD_LEFT, "UP" to KeyEvent.KEYCODE_DPAD_UP, "DOWN" to KeyEvent.KEYCODE_DPAD_DOWN, "RIGHT" to KeyEvent.KEYCODE_DPAD_RIGHT,
    "HOME" to KeyEvent.KEYCODE_MOVE_HOME, "END" to KeyEvent.KEYCODE_MOVE_END, "PGUP" to KeyEvent.KEYCODE_PAGE_UP, "PGDN" to KeyEvent.KEYCODE_PAGE_DOWN, "INS" to KeyEvent.KEYCODE_INSERT, "DEL" to KeyEvent.KEYCODE_FORWARD_DEL, "ENTER" to KeyEvent.KEYCODE_ENTER) +
    (1..12).associate { "F$it" to KeyEvent.KEYCODE_F1 + it - 1 }

/**
 * Two pages of two rows; the contents come from [KeyLayout] (the default follows JuiceSSH). Fn or a swipe switches pages.
 * Single characters are narrower than other keys: three of them take the place of two, which keeps the columns aligned.
 */
@Composable private fun ExtraKeys(s: LiveSession, mods: Mods, rows: List<List<String>>) {
    fun code(k: Int) { s.host?.scrollToBottom(); val m = (if (mods.ctrl) KeyHandler.KEYMOD_CTRL else 0) or (if (mods.alt) KeyHandler.KEYMOD_ALT else 0); s.view?.handleKeyCode(k, m); mods.clear() }
    fun text(t: String) { if (t.codePointCount(0, t.length) == 1) s.view?.inputCodePoint(0, t.codePointAt(0), mods.ctrl, mods.alt) else { s.host?.scrollToBottom(); s.terminal.write(t); mods.clear() } }
    val shown = rows.chunked(2).map { p -> p.filter { it.isNotEmpty() } }.filter { it.isNotEmpty() }; if (shown.isEmpty()) return
    val pages = rememberPagerState { shown.size }; val scope = rememberCoroutineScope()
    HorizontalPager(pages, Modifier.fillMaxWidth().height(40.dp * shown.maxOf { it.size }), beyondViewportPageCount = 1) { n ->
        Column { shown[n].forEach { row -> Row(Modifier.weight(1f)) { row.forEach { k ->
            val t = KeyLayout.textOf(k)
            when {
                t != null -> PadKey(t, if (t.length == 1) 2f / 3 else 1f, repeat = t.length == 1) { text(t); s.view?.requestFocus() }
                k == "CTRL" -> PadKey(keyLabel(k), on = mods.ctrl) { mods.ctrl = !mods.ctrl; s.view?.requestFocus() }
                k == "ALT" -> PadKey(keyLabel(k), on = mods.alt) { mods.alt = !mods.alt; s.view?.requestFocus() }
                k == KeyLayout.KEYBOARD -> PadKey(stringResource(R.string.keyboard), icon = Icons.Default.Keyboard) { toggleKeyboard(s) }
                k == KeyLayout.PASTE -> PadKey(stringResource(R.string.paste), icon = Icons.Default.ContentPaste) { s.paste(); s.view?.requestFocus() }
                k == KeyLayout.PAGE -> if (n == 0) PadKey(keyLabel(k)) { scope.launch { pages.animateScrollToPage(1 % shown.size) } } else PadKey(stringResource(R.string.back), icon = Icons.AutoMirrored.Filled.ArrowBack) { scope.launch { pages.animateScrollToPage(0) } }
                else -> PadKey(keyLabel(k), repeat = true) { code(codes.getValue(k)); s.view?.requestFocus() }
            }
        } } } }
    }
}

/** A panel key. Does not take the focus from the terminal; with [repeat] it repeats while held. */
@Composable private fun RowScope.PadKey(name: String, weight: Float = 1f, on: Boolean = false, icon: ImageVector? = null, repeat: Boolean = false, press: () -> Unit) {
    val act by rememberUpdatedState(press); var down by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    val bg = if (on) MaterialTheme.colorScheme.primaryContainer else if (down) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
    Box(Modifier.weight(weight).fillMaxHeight().background(bg)
        .semantics { role = Role.Button; if (icon != null) contentDescription = name; onClick { act(); true } }
        .pointerInput(repeat) {
            detectTapGestures(onPress = {
                var repeated = false; down = true
                val job = if (repeat) scope.launch { delay(400); while (true) { repeated = true; act(); delay(60) } } else null
                val released = tryAwaitRelease(); job?.cancel(); down = false
                if (released && !repeated) act()
            })
        }, Alignment.Center) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp)) else Text(name, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
}
