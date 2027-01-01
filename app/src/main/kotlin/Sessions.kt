package com.symo.tap2shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.ssh.RemoteFiles
import com.symo.tap2shell.transport.ssh.SftpUnavailable
import com.symo.tap2shell.transport.ssh.SshLink
import com.symo.tap2shell.transport.ssh.Tmux
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.InetAddress

class Upload(val name: String) { val bytes = MutableStateFlow(0L); @Volatile var cancelled = false }

enum class State { CONNECTING, CONNECTED, CLOSED }

class LiveSession(val id: Long, val title: String, val connection: Connection?, val snippet: String?) : TerminalSessionClient, TerminalSession.StateListener, Reconnecting.Events {
    val state = MutableStateFlow(State.CONNECTING)
    lateinit var terminal: TerminalSession
    lateinit var transport: TerminalTransport
    val upload = MutableStateFlow<Upload?>(null)
    /** Number of the tmux session on the server, or 0. */
    var kept = 0
    private val uploads = kotlinx.coroutines.sync.Mutex()
    /** The view showing the session now. */
    var host: com.termux.view.TerminalHost? = null
    val view get() = host?.terminal

    override fun onConnected() {
        state.value = State.CONNECTED; if (connectedAt == 0L) connectedAt = SystemClock.elapsedRealtime()
        if (transport.kept == Kept.NO_TMUX) terminal.print(note(R.string.no_tmux))
        // In tmux the command is typed once, when the session is created, see SessionSpec.first
        if (!snippet.isNullOrBlank() && (transport.kept == null || transport.kept == Kept.NO_TMUX)) send(snippet)
    }
    private fun log(m: String) { connection?.let { app.logs.writer(it)(m) } }
    private fun note(id: Int) = "\r\n\u001b[0;33m[" + app.getString(id) + "]\u001b[0m\r\n"
    override fun lost(): String { log("connection lost, reconnecting"); onMain { state.value = State.CONNECTING }; return note(R.string.reconnecting) }
    override fun greeting() = note(R.string.reconnected)
    /** A new login is a new shell, so the command to run after login (such as tmux attach) runs again. */
    override fun restored() = onMain { onConnected() }
    private fun onMain(f: () -> Unit) { app.scope.launch(Dispatchers.Main) { if (state.value != State.CLOSED) f() } }
    /** Snippet text: every line ends with Enter. */
    fun send(text: String) = (host?.scrollToBottom() ?: Unit).let { terminal.write(text.trimEnd('\n', '\r').replace("\r\n", "\n").replace('\n', '\r') + "\r") }

    /** Normal end; without replay, so a finished session can still be opened from the list. */
    val ended = MutableStateFlow(false)
    private var connectedAt = 0L
    /**
     * A normal exit, as opposed to a drop or an error, which must stay on screen. The exit code of a shell is that of its last command, so it means
     * nothing by itself; but a shell that fails at once (a disabled account) or a failed mosh-client leaves a message worth reading.
     */
    private fun endedByUser(exitCode: Int, error: String?) = error == null && connectedAt != 0L &&
        (exitCode == 0 || (connection?.type != Protocol.MOSH && SystemClock.elapsedRealtime() - connectedAt > 3000))

    override fun onClosed(exitCode: Int, error: String?) {
        if (watched.value && !shown) Notices.show(this, R.string.notice_done); watch(false)
        state.value = State.CLOSED; log(if (error != null) "session ended: $error" else "session closed, exit code $exitCode")
        terminal.print("\r\n\u001b[0;33m[" + when {
            error != null -> app.getString(R.string.session_error, localized(error))
            exitCode != 0 -> app.getString(R.string.session_exit, exitCode)
            else -> app.getString(R.string.session_closed)
        } + "]\u001b[0m\r\n")
        app.sessions.dropFinishedTwins(this); app.sessions.changed()
        if (endedByUser(exitCode, error)) ended.value = true
    }
    override fun onTextChanged(s: TerminalSession) {
        host?.onScreenUpdated(); output = SystemClock.elapsedRealtime()
        // Keep the processor awake long enough to see that the output has stopped
        if (watched.value && !shown) wake.acquire(QUIET_SCREEN + 3000)
    }

    // --- Notifications while the session is not on the screen ---
    private val shown get() = view != null && MainActivity.visible
    private var output = 0L; private var called = 0L; private var watcher: Job? = null
    private val wake by lazy { app.getSystemService<android.os.PowerManager>()!!.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "tap2shell:watch").apply { setReferenceCounted(false) } }
    /** The user asked to be told when the program finishes or waits for an answer. */
    val watched = MutableStateFlow(false)
    fun watch(on: Boolean) {
        watched.value = on; watcher?.cancel(); if (!on) return
        watcher = app.scope.launch { var seen = SystemClock.elapsedRealtime(); while (true) { delay(1000); val now = SystemClock.elapsedRealtime()
            // Only what happened after the user looked away matters
            if (shown || state.value != State.CONNECTED) seen = now else if (output > seen && settled(now - output)) { watched.value = false; Notices.show(this@LiveSession, R.string.notice_done); break } } }
    }
    /** A prompt or a question leaves the cursor after some text; a program that has just been silent usually leaves it at the start of a line. */
    private fun settled(quiet: Long): Boolean {
        val e = terminal.emulator ?: return false; val inTmux = kept > 0 && transport.kept != Kept.NO_TMUX
        return if (e.isAlternateBufferActive && (!inTmux || !e.isCursorEnabled)) quiet >= QUIET_SCREEN else quiet >= QUIET_LINE && e.cursorCol != 0
    }
    private fun call(title: Int, text: String) {
        val now = SystemClock.elapsedRealtime(); if (shown || !app.settings.prefs.value.notices || now - called < 3000) return
        called = now; Notices.show(this, title, text)
    }
    override fun onNotice(text: String) = call(R.string.notice_call, text)
    private companion object { const val QUIET_LINE = 5000L; const val QUIET_SCREEN = 10_000L }
    override fun onTitleChanged(s: TerminalSession) {}
    override fun onSessionFinished(s: TerminalSession) {}
    override fun onCopyTextToClipboard(s: TerminalSession, text: String?) {
        // OSC 52 comes from the server: accept it only while the session is on screen.
        if (text != null && view != null) copyText("terminal", text, sensitive = true) // there may be a password on the screen
    }
    override fun onPasteTextFromClipboard(s: TerminalSession?) = paste()
    fun paste() {
        host?.scrollToBottom(); val clip = app.getSystemService<ClipboardManager>()?.primaryClip; val item = clip?.getItemAt(0)
        // A copied picture has no useful text: hand it over as a file
        if (item?.uri != null && item.text == null && clip.description.hasMimeType("image/*") && transport.attachments != null) { app.scope.launch { attach(listOf(item.uri)) }; return }
        val t = item?.coerceToText(app)?.toString()
        if (!t.isNullOrEmpty()) terminal.emulator?.paste(t)
    }
    /** Uploads files and types their paths, so that a program such as Claude Code can open them. */
    suspend fun attach(uris: List<android.net.Uri>) = uploads.withLock {
        try {
            for (u in uris) {
                val to = transport.attachments ?: throw IOException(app.getString(R.string.not_connected)); val up = Upload(fileName(app, u)); upload.value = up
                val path = withContext(Dispatchers.IO) { openFile(app, u) { i, size -> to.put(up.name, i, size) { up.bytes.value = it; !up.cancelled } } } ?: break
                log("attached ${up.name}, ${up.bytes.value} bytes"); terminal.emulator?.paste(path); terminal.write(" ")
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { app.sessions.errors.tryEmit(localized(e.message ?: e.toString())) } finally { upload.value = null }
    }
    override fun onBell(s: TerminalSession) {
        call(R.string.notice_call, title)
        if (app.settings.prefs.value.bell && view != null) app.getSystemService<Vibrator>()?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
    }
    override fun onColorsChanged(s: TerminalSession) { view?.let { it.setBackgroundColor(it.mEmulator?.mColors?.mCurrentColors?.get(257) ?: return); it.invalidate() } }
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun setTerminalShellPid(s: TerminalSession, pid: Int) {}
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(t: String?, m: String?) { Log.e(t, m.orEmpty()) }
    override fun logWarn(t: String?, m: String?) { Log.w(t, m.orEmpty()) }
    // Debug messages of the emulator may contain typed text, so they are not logged.
    override fun logInfo(t: String?, m: String?) {}
    override fun logDebug(t: String?, m: String?) {}
    override fun logVerbose(t: String?, m: String?) {}
    override fun logStackTraceWithMessage(t: String?, m: String?, e: Exception?) { Log.w(t, m, e) }
    override fun logStackTrace(t: String?, e: Exception?) { Log.w(t, e) }
    override fun hasLogLevelDebug() = false
    override fun hasLogLevelVerbose() = false
}

class LiveForward(val forward: PortForward) { val state = MutableStateFlow(State.CONNECTING); var link: SshLink? = null; var job: Job? = null }

class LiveFiles(val connection: Connection, var scp: Boolean) {
    /** Passwords typed by the user are not asked for again when the connection is restored. */
    internal val prompter = Remembering(app.prompts.prompter(this))
    var link: SshLink? = null; var client: RemoteFiles? = null
    /** Why there is no SFTP; the connection itself is open, so SCP can be used in it. */
    var refusal: String? = null
}

/** All live connections of the app. Call from the main thread. */
class Sessions(private val app: App) {
    val terminals = MutableStateFlow<List<LiveSession>>(emptyList())
    val forwards = MutableStateFlow<Map<Long, LiveForward>>(emptyMap())
    val files = MutableStateFlow<List<LiveFiles>>(emptyList())
    val errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private var nextId = 1L
    private val hostKeys by lazy { RoomHostKeys(app.dao) }

    val activeCount get() = terminals.value.count { it.state.value != State.CLOSED } + forwards.value.size + files.value.size

    /** Read at every connection, so a change of the setting also applies to reconnecting. */
    private fun resolver(log: (String) -> Unit): (String) -> List<InetAddress> = { host -> log("DNS: " + app.settings.prefs.value.dns.ifBlank { "system" }); resolve(host) }
    private fun resolve(host: String) = DnsClient.parseServers(app.settings.prefs.value.dns).orEmpty().let { if (it.isEmpty()) InetAddress.getAllByName(host).toList() else DnsClient(it).resolve(host) }
    private fun env(owner: Any, c: Connection) = env(app.prompts.prompter(owner), c)
    private fun env(p: Prompter, c: Connection): TransportEnv { val log = app.logs.writer(c); return TransportEnv(p, hostKeys, log, resolver(log)) }

    suspend fun endpoint(c: Connection, seen: Set<Long> = emptySet()): Endpoint = withContext(Dispatchers.IO) {
        if (c.id != 0L && c.id in seen) throw IOException(app.getString(R.string.via_loop))
        val i = c.identityId?.let { app.dao.identity(it) }
        val cred = try { Credentials(i?.username, Vault.openText(i?.password), i?.privateKey?.let(Vault::open), Vault.openText(i?.passphrase), i?.phoneKey?.let { k -> PhoneKeys.signer(k, i.publicKey!!) }, i?.certificate) }
            catch (e: java.security.GeneralSecurityException) { throw IOException(app.getString(R.string.vault_error), e) }
        val via = c.viaId?.takeIf { c.type == Protocol.SSH || c.type == Protocol.MOSH }?.let { app.dao.connection(it) ?: throw IOException("via") }
        Endpoint(c.host, c.port, cred, via?.let { endpoint(it, seen + c.id) }, c.legacyAlgorithms, c.family)
    }

    /** [quickUser] is set for connections that are not in the list. */
    suspend fun open(c: Connection, quickUser: String? = null): LiveSession {
        val e = if (c.type == Protocol.LOCAL) null else endpoint(c).let { if (quickUser == null) it else Endpoint(it.host, it.port, Credentials(quickUser)) }
        val snippet = c.snippetId?.takeIf { c.type != Protocol.TELNET }?.let { app.dao.snippet(it)?.content }
        val s = LiveSession(nextId++, c.title, c, snippet); app.logs.start(c)
        // Two terminals of one host get different sessions; the lowest free number brings back the one left last time
        if (c.keepSession && (c.type == Protocol.SSH || c.type == Protocol.MOSH)) { val used = terminals.value.filter { it.state.value != State.CLOSED && it.connection?.host == c.host && it.connection.port == c.port }.map { it.kept }; s.kept = generateSequence(1) { it + 1 }.first { it !in used } }
        val spec = SessionSpec(c.type, e, c.moshCommand, c.agentForwarding, adb = c.adb, keep = s.kept.takeIf { it > 0 }?.let(Tmux::name), first = snippet)
        val provider = app.providers.getValue(c.type)
        val transport = if (c.type != Protocol.SSH) provider.create(spec, env(s, c)) else {
            val prompter = Remembering(app.prompts.prompter(s))
            Reconnecting({ app.settings.prefs.value.reconnect }, app.network, s) { prompter.again(); provider.create(spec, env(prompter, c)) }
        }
        s.transport = transport; s.terminal = TerminalSession(transport, app.settings.prefs.value.scrollback, s, s)
        terminals.update { it + s }; dropFinishedTwins(s); changed()
        if (c.id != 0L) { app.dao.touch(c.id, System.currentTimeMillis()); ConnectionsWidget.refresh(app) }
        return s
    }

    /** Of the finished sessions of one connection only the latest stays in the list, and none next to a new one. */
    fun dropFinishedTwins(s: LiveSession) {
        fun key(x: LiveSession) = x.connection?.id?.takeIf { it != 0L } ?: (x.connection?.type to x.title)
        terminals.value.filter { it !== s && it.state.value == State.CLOSED && it.view == null && key(it) == key(s) }.forEach(::close)
    }

    fun close(s: LiveSession) {
        app.prompts.cancel(s); s.watch(false); Notices.clear(s); s.host = null; s.terminal.finishIfRunning()
        terminals.update { it - s }; changed()
    }

    fun startForward(f: PortForward) {
        if (f.id in forwards.value) return
        val live = LiveForward(f)
        forwards.update { it + (f.id to live) }; changed()
        live.job = app.scope.launch {
            val prompter = Remembering(app.prompts.prompter(live)); var attempt = 0; var worked = false
            fun again() = app.settings.prefs.value.reconnect && attempt < Backoff.LIMIT
            try {
                val c = app.dao.connection(f.connectionId) ?: return@launch; val e = endpoint(c); app.logs.start(c)
                while (true) {
                    prompter.again(); val link = SshLink(e, env(prompter, c)); live.link = link
                    try {
                        withContext(Dispatchers.IO) { runInterruptible { link.connect(); link.forward(ForwardSpec(f.mode, f.localPort, f.host, f.remotePort)) } }
                        live.state.value = State.CONNECTED; val since = SystemClock.elapsedRealtime()
                        if (!worked && f.openInBrowser && f.mode == ForwardMode.LOCAL && MainActivity.visible)
                            runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${f.localPort}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        worked = true; var seen = app.network.changes
                        while (link.isConnected) { delay(1000); if (app.network.changes != seen) { seen = app.network.changes; if (withContext(Dispatchers.IO) { link.orphaned }) break } }
                        if (SystemClock.elapsedRealtime() - since > Backoff.STABLE_MS) attempt = 0
                        if (!again()) { errors.tryEmit(app.getString(R.string.forward_lost, f.name.ifBlank { f.localPort.toString() })); return@launch }
                    } catch (x: CancellationException) { throw x
                    } catch (x: Exception) { if (!worked || x is PermanentError || !again()) throw x }
                    // Close before the next attempt: otherwise the old port is still in use.
                    withContext(NonCancellable + Dispatchers.IO) { link.close() }
                    live.state.value = State.CONNECTING; app.network.pause(Backoff.delayMs(attempt++))
                }
            } catch (x: CancellationException) { throw x
            } catch (x: Exception) { errors.tryEmit(localized(x.message ?: x.toString()))
            } finally { live.link?.let { l -> Thread(l::close).start() }; forwards.update { it - f.id }; changed() }
        }
    }
    fun stopForward(id: Long) { forwards.value[id]?.let { l -> app.prompts.cancel(l); l.link?.let { Thread(it::close).start() }; l.job?.cancel() } }

    suspend fun openFiles(c: Connection, scp: Boolean): LiveFiles {
        val s = LiveFiles(c, scp); files.update { it + s }; changed()
        try { app.logs.start(c); connect(s); return s
        } catch (e: SftpUnavailable) { s.refusal = e.message; return s } catch (e: Exception) { closeFiles(s); throw e }
    }
    private suspend fun connect(s: LiveFiles) {
        val link = SshLink(endpoint(s.connection), env(s.prompter, s.connection)); s.link = link
        s.client = withContext(Dispatchers.IO) { runInterruptible { link.connect(); if (s.scp) link.scp() else link.sftp() } }
    }
    /** A new connection in place of a broken one. */
    suspend fun reconnectFiles(s: LiveFiles) { s.link?.let { Thread(it::close).start() }; s.prompter.again(); connect(s); if (s !in files.value) { s.link?.close(); throw CancellationException() } }
    fun closeFiles(s: LiveFiles) { app.prompts.cancel(s); s.link?.let { Thread(it::close).start() }; files.update { it - s }; changed() }

    fun closeAll() { terminals.value.forEach(::close); forwards.value.keys.forEach(::stopForward); files.value.forEach(::closeFiles) }

    /** The service is needed exactly as long as there are live connections. */
    fun changed() {
        val i = Intent(app, SessionService::class.java)
        if (activeCount > 0) runCatching { ContextCompat.startForegroundService(app, i) }.onFailure { Log.w("Sessions", it) } else app.stopService(i)
    }
}
