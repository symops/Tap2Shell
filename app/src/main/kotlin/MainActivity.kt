package com.symo.tap2shell

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.symo.tap2shell.data.Connection
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    companion object {
        /** Id of the connection that the widget or a shortcut asks to open. */
        val pending = MutableStateFlow<Long?>(null)
        /** Id of the live session that a notification asks to show. */
        val session = MutableStateFlow<Long?>(null)
        /** Closed and opened again at once, the old window stops after the new one has started, so the windows are counted. */
        @Volatile private var started = 0
        val visible get() = started > 0
        const val DISCONNECT_ALL = "com.symo.tap2shell.DISCONNECT_ALL"
    }
    val files = Files(this) // file pickers must be registered before onStart
    val quick = MutableStateFlow<QuickConnect.Target?>(null)
    val disconnectAll = MutableStateFlow(false)
    private var asked: CompletableDeferred<Unit>? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked?.complete(Unit) }

    private val translated = Translated { baseContext }
    override fun getResources(): android.content.res.Resources = translated.get(Languages.own, super.getResources())
    override fun onConfigurationChanged(c: android.content.res.Configuration) { translated.forget(); super.onConfigurationChanged(c) }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        ScreenGuard.apply(this, app.settings.prefs.value, away) // before the first frame
        lifecycleScope.launch { app.settings.prefs.collect { ScreenGuard.apply(this@MainActivity, it, away) } }
        if (state == null) { Browsers.closeAll(); handle(intent) }
        // Before Android 9 the first field gets the focus at launch and the keyboard opens by itself. Give the focus to the window root.
        findViewById<android.view.ViewGroup>(android.R.id.content).run { descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS; isFocusable = true; isFocusableInTouchMode = true }
        setContent { Root(this) }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    private fun handle(i: Intent) {
        if (i.hasExtra(Notices.SESSION)) { session.value = i.getLongExtra(Notices.SESSION, 0); i.removeExtra(Notices.SESSION) }
        if (i.action == Intent.ACTION_VIEW) quick.value = i.dataString?.let(QuickConnect::parse)
        // Reopening from Recents repeats the last intent, but not the wish to disconnect
        if (i.action == DISCONNECT_ALL && i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) disconnectAll.value = app.sessions.activeCount > 0
    }
    private var away = false
    override fun onResume() { super.onResume(); away = false; ScreenGuard.apply(this, app.settings.prefs.value, away) }
    override fun onPause() { away = true; ScreenGuard.apply(this, app.settings.prefs.value, away); super.onPause() }
    override fun onStart() { super.onStart(); started++; app.lock.onShown(); app.sessions.terminals.value.filter { it.view != null }.forEach(Notices::clear) }
    override fun onDestroy() { super.onDestroy(); if (isFinishing) Browsers.closeOf(this) }
    override fun onStop() { super.onStop(); started--; if (!isChangingConfigurations) { app.lock.onHidden(); if (visible) app.lock.onShown() } }

    /** Android 17 requires a permission for the local network; without it, hosts on the internet still work. */
    suspend fun ensurePermissions(network: Boolean) {
        val need = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (network && Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED && (it != Manifest.permission.POST_NOTIFICATIONS || !notifyAsked) }
        if (need.isEmpty()) return
        notifyAsked = true
        val d = CompletableDeferred<Unit>(); asked = d
        permissions.launch(need.toTypedArray()); d.await()
    }
    private var notifyAsked = false
}

/** Actions shared by the screens. */
class Actions(val activity: MainActivity, val nav: NavHostController, private val snack: SnackbarHostState) {
    fun abandoned(u: android.net.Uri) = abandoned(activity, u)
    fun toast(m: String) { activity.lifecycleScope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(m, withDismissAction = true) } }
    fun run(f: suspend () -> Unit) {
        activity.lifecycleScope.launch { try { f() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { toast(localized(e.message ?: e.toString())) } }
    }
    fun open(c: Connection, user: String? = null) = run {
        activity.ensurePermissions(c.type != Protocol.LOCAL)
        show(app.sessions.open(c, user))
    }
    fun show(s: LiveSession) { nav.navigate("term/${s.id}") { popUpTo("home"); launchSingleTop = true } }
    fun log(c: Connection) = nav.navigate("log/" + Uri.encode(app.logs.key(c)))
    fun forward(f: com.symo.tap2shell.data.PortForward) = run { activity.ensurePermissions(true); app.sessions.startForward(f) }
    fun files(c: Connection, scp: Boolean) = run { activity.ensurePermissions(true); nav.navigate("files/${c.id}/$scp") }
}

@Composable fun Root(a: MainActivity) {
    val p by app.settings.prefs.collectAsStateWithLifecycle()
    // Language change: every stringResource() reads LocalConfiguration and is redrawn.
    val system = LocalConfiguration.current; val conf = remember(system, p.language) { if (Languages.own.isEmpty()) system else android.content.res.Configuration(system).apply { setLocale(java.util.Locale.forLanguageTag(p.language)) } }
    val dark = when (p.darkTheme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val ctx = LocalContext.current
    LaunchedEffect(dark) { androidx.core.view.WindowCompat.getInsetsController(a.window, a.window.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
    CompositionLocalProvider(LocalConfiguration provides conf) { MaterialTheme(when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(); else -> lightColorScheme()
    }) {
        val locked by app.lock.locked.collectAsStateWithLifecycle()
        // The lock removes everything from the window, but the open screen and what is typed there must be back after unlocking
        val behind = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        Private { Surface(Modifier.fillMaxSize()) { if (locked) LockScreen(a) else behind.SaveableStateProvider("main") { Main(a) } } }
    } }
}

/** Asks the keyboard not to learn from any text field inside, dialogs included. Compose has no option for this flag. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable private fun Private(content: @Composable () -> Unit) = androidx.compose.ui.platform.InterceptPlatformTextInput({ request, next ->
    next.startInputMethod { info -> request.createInputConnection(info).also { info.imeOptions = info.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING } }
}, content)

@Composable private fun Main(a: MainActivity) {
    val nav = rememberNavController(); val snack = remember { SnackbarHostState() }
    val act = remember { Actions(a, nav, snack) }
    // Old Android may keep the keyboard of the previous screen open although nothing there can be typed into any more
    DisposableEffect(nav) { var first = true; val l = androidx.navigation.NavController.OnDestinationChangedListener { _, _, _ -> if (first) first = false else hideKeyboard(a.window.decorView) }; nav.addOnDestinationChangedListener(l); onDispose { nav.removeOnDestinationChangedListener(l) } }
    LaunchedEffect(Unit) { app.sessions.errors.collect { act.toast(it) } }
    val pending by MainActivity.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pending) { pending?.let { id -> MainActivity.pending.value = null; app.dao.connection(id)?.let { act.open(it) } ?: act.toast(a.getString(R.string.connection_gone)) } }
    val session by MainActivity.session.collectAsStateWithLifecycle()
    LaunchedEffect(session) { session?.let { id -> MainActivity.session.value = null; app.sessions.terminals.value.find { it.id == id }?.let(act::show) } }
    LaunchedEffect(Unit) { a.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { Updates.checkDaily() } }
    // Tablets and unfolded phones: the list stays next to the open screen. A phone on its side is wide too, but not tall enough.
    val wide = LocalConfiguration.current.run { smallestScreenWidthDp >= 600 && screenWidthDp >= 840 }
    Box(Modifier.fillMaxSize()) { Row {
        if (wide) { Box(Modifier.width(340.dp).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))) { HomeScreen(act) }; VerticalDivider() }
        NavHost(nav, "home", Modifier.weight(1f).then(if (wide) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier)) {
            composable("home") { if (wide) Box(Modifier.fillMaxSize(), Alignment.Center) { Text(stringResource(R.string.pick_connection), color = MaterialTheme.colorScheme.onSurfaceVariant) } else HomeScreen(act) }
            composable("settings") { SettingsScreen(act, a) }
            composable("keys") { KeysScreen(act) }
            composable("log/{key}") { LogScreen(act, it.arguments!!.getString("key")!!) }
            composable("hosts") { KnownHostsScreen(act) }
            composable("connection/{id}") { ConnectionEditor(act, it.arguments!!.getString("id")!!.toLong()) }
            composable("identity/{id}") { IdentityEditor(act, it.arguments!!.getString("id")!!.toLong()) }
            composable("snippet/{id}") { SnippetEditor(act, it.arguments!!.getString("id")!!.toLong()) }
            composable("forward/{id}") { ForwardEditor(act, it.arguments!!.getString("id")!!.toLong()) }
            composable("term/{id}") { TerminalScreen(act, it.arguments!!.getString("id")!!.toLong()) }
            composable("files/{id}/{scp}") { FilesScreen(act, it.arguments!!.getString("id")!!.toLong(), it.arguments!!.getString("scp") == "true") }
        } }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) { Snackbar(it, actionOnNewLine = it.visuals.message.length > 40) }
    }
    // Any web page can send an ssh:// link, so connect only after confirmation.
    val quick by a.quick.collectAsStateWithLifecycle()
    quick?.let { q -> Ask(stringResource(R.string.connect_to), "${q.connection.type} ${q.user?.let { "$it@" }.orEmpty()}${q.connection.host}:${q.connection.port}", stringResource(R.string.connect),
        { a.quick.value = null }) { a.quick.value = null; act.open(q.connection, q.user) } }
    val stop by a.disconnectAll.collectAsStateWithLifecycle()
    if (stop) Ask(stringResource(R.string.disconnect_all), stringResource(R.string.disconnect_all_sure), stringResource(R.string.disconnect_all), { a.disconnectAll.value = false }) { a.disconnectAll.value = false; app.sessions.closeAll() }
    ImportDialog(a); HostsDialog(a)
    ServiceWatch.Warning(snack)
    val prompts by app.prompts.queue.collectAsStateWithLifecycle()
    prompts.firstOrNull()?.let { key(it) { PromptDialog(a, it) } }
    SecurityKeys.Dialog(a, prompts.firstOrNull() as? Prompt.SecurityKey)
}

@Composable fun Ask(title: String, text: String, ok: String, cancel: () -> Unit, confirm: () -> Unit) = AlertDialog(cancel,
    confirmButton = { TextButton(confirm) { Text(ok) } }, dismissButton = { TextButton(cancel) { Text(stringResource(R.string.cancel)) } },
    title = { ScreenGuard.ForThisWindow(); Text(title) }, text = { Text(text) })

@Composable private fun PromptDialog(a: MainActivity, p: Prompt) = when (p) {
    is Prompt.Confirm -> LaunchedEffect(p) { a.lifecycle.withStarted {}; app.lock.confirm(a, p.signature) { p.answer.complete(it) } }
    is Prompt.SecurityKey -> {} // see SecurityKeys.Dialog
    is Prompt.Text -> {
        var v by remember { mutableStateOf("") }
        AlertDialog({}, confirmButton = { TextButton({ p.answer.complete(v) }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton({ p.cancel() }) { Text(stringResource(R.string.cancel)) } },
            title = { ScreenGuard.ForThisWindow(); Text(p.title) },
            text = { Field(v, { v = it }, when (p.message.trim().removeSuffix(":").let { m -> if (m.equals("password", true)) "Password" else m }) { "Login" -> stringResource(R.string.username); "Password" -> stringResource(R.string.password); "Key passphrase" -> stringResource(R.string.passphrase); "PIN of the security key" -> stringResource(R.string.sk_pin); "Wrong PIN of the security key" -> stringResource(R.string.sk_wrong_pin); else -> p.message }, secret = p.secret) })
    }
    is Prompt.HostKey -> {
        val changed = p.known.isNotEmpty()
        AlertDialog({}, confirmButton = { TextButton({ p.answer.complete(true) }, colors = if (changed) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors()) { Text(stringResource(if (changed) R.string.replace_key else R.string.trust)) } },
            dismissButton = { TextButton({ p.cancel() }) { Text(stringResource(R.string.cancel)) } },
            title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (changed) R.string.key_changed else R.string.new_host)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (changed) Text(stringResource(R.string.key_changed_text), color = MaterialTheme.colorScheme.error)
                Text(p.key.host + "\n" + p.key.type)
                SelectionContainer { Text(p.key.fingerprint, fontFamily = FontFamily.Monospace) }
                p.known.forEach { Text(stringResource(R.string.was_key, it.type, it.fingerprint), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            } })
    }
}

@Composable fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth(), secret: Boolean = false, number: Boolean = false, lines: Int = 1, hint: String? = null, error: Boolean = false) =
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 12, isError = error,
        supportingText = hint?.let { { Text(it) } }, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (secret && number) KeyboardType.NumberPassword else if (secret) KeyboardType.Password else if (number) KeyboardType.Number else KeyboardType.Text))

@Composable private fun LockScreen(a: MainActivity) {
    val p by app.settings.prefs.collectAsStateWithLifecycle()
    val system = remember(p) { app.lock.systemAuthAvailable(a) }
    var pin by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun unlock() { app.lock.locked.value = false }
    // If the screen lock was removed in the system and no PIN is set, let the user in: otherwise the data would be lost forever.
    LaunchedEffect(Unit) { if (system) app.lock.authenticate(a, ::unlock) else if (!p.hasPin) unlock() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("Tap2Shell", style = MaterialTheme.typography.headlineMedium)
        if (p.hasPin) {
            Field(pin, { v -> pin = v.filter(Char::isDigit).take(12); error = null }, stringResource(R.string.pin), secret = true, number = true, hint = error, error = error != null)
            Button({ busy = true; scope.launch {
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { app.settings.checkPin(pin) }
                busy = false; pin = ""
                if (ok) unlock() else error = app.settings.pinDelayMs().let { if (it > 0) a.getString(R.string.pin_wait, (it + 999) / 1000) else a.getString(R.string.pin_wrong) }
            } }, enabled = pin.length >= 4 && !busy) {
                // The check is slow on purpose, and takes seconds on a slow phone: show that it is going on
                if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.unlock))
            }
        }
        if (system) OutlinedButton({ app.lock.authenticate(a, ::unlock) }) { Text(stringResource(R.string.unlock_system)) }
    }
}
