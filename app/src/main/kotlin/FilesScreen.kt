package com.symo.tap2shell

import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.symo.tap2shell.transport.Backoff
import com.symo.tap2shell.transport.PermanentError
import com.symo.tap2shell.transport.ssh.RemoteFile
import com.symo.tap2shell.transport.ssh.RemoteFiles
import kotlinx.coroutines.*
import java.io.IOException

internal class Transfer(val name: String) {
    var bytes by mutableLongStateOf(0L); @Volatile var cancelled = false
    /** The connection is being restored. */
    var waiting by mutableStateOf(false)
    fun count(n: Long): Boolean { bytes = n; return !cancelled }
}

/**
 * An open file browser. It does not belong to the screen: the app lock removes the screen, and the system may destroy it,
 * even while the user is choosing where to save a file. Transfers go on, and the screen finds its browser again by [Browsers].
 */
class Browser(private val id: Long, private val scp: Boolean, private val start: String?) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    var live by mutableStateOf<LiveFiles?>(null); var title by mutableStateOf(""); var dir by mutableStateOf<String?>(null)
    var files by mutableStateOf<List<RemoteFile>>(emptyList()); var busy by mutableStateOf(true); internal var transfer by mutableStateOf<Transfer?>(null)
    var naming by mutableStateOf<Pair<RemoteFile?, String>?>(null); var delete by mutableStateOf<RemoteFile?>(null); var saving by mutableStateOf<RemoteFile?>(null)
    var conn by mutableStateOf<com.symo.tap2shell.data.Connection?>(null); var failed by mutableStateOf<String?>(null)
    /** The window that shows it, by identity. */
    internal var window = 0
    /** Waits here until there is a screen to show it. */
    var notice by mutableStateOf<String?>(null)

    init { scope.launch {
        try { val c = app.dao.connection(id)!!; title = c.title; conn = c; val s = app.sessions.openFiles(c, scp); live = s; if (s.client == null) failed = localized(s.refusal.orEmpty()) else {
            val r = s.client!!; if (start == null || try { show(r, start); false } catch (e: CancellationException) { throw e } catch (e: Exception) { true }) show(r, withContext(Dispatchers.IO) { r.home() }) } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { failed = localized(e.message ?: e.toString()) } finally { busy = false }
    } }
    fun work(f: suspend (RemoteFiles) -> Unit) { val l = live ?: return; if (l.client == null) return; scope.launch { busy = true; try {
        if (l.link?.isConnected == false && app.settings.prefs.value.reconnect) app.sessions.reconnectFiles(l) // lost while nobody was looking
        f(l.client!!) } catch (e: CancellationException) { throw e } catch (e: Exception) { conn?.let { app.logs.writer(it)("files: ${e.message ?: e}") }; notice = if (live?.link?.isConnected == false) app.getString(R.string.not_connected) else localized(e.message ?: e.toString()) } finally { busy = false } } }
    suspend fun show(c: RemoteFiles, path: String) { val (d, l) = withContext(Dispatchers.IO) { val r = c.resolve(path); r to c.list(r) }; dir = d; files = l; conn?.let { app.logs.writer(it)("files: $d, items: ${l.size}") } }
    /** SCP in the connection where SFTP was refused. */
    fun useScp(open: LiveFiles) { failed = null; scope.launch { busy = true
        try { val s = withContext(Dispatchers.IO) { open.link!!.scp() }; open.client = s; open.scp = true; show(s, withContext(Dispatchers.IO) { s.home() }) } catch (e: CancellationException) { throw e } catch (e: Exception) { open.refusal = null; failed = localized(e.message ?: e.toString()) } finally { busy = false } } }
    fun upload(uris: List<Uri>) { val d = dir; if (d != null && uris.isNotEmpty()) work { c ->
        for (u in uris) {
            val name = fileName(app, u); val t = Transfer(name); val target = c.join(d, name)
            // Never overwrite an existing file silently.
            if (withContext(Dispatchers.IO) { live!!.client!!.exists(target) }) throw IOException(app.getString(R.string.file_exists, name))
            (withContext(Dispatchers.IO) { app.contentResolver.openFileDescriptor(u, "r") } ?: throw IOException(u.toString())).use { p -> java.io.FileInputStream(p.fileDescriptor).use { i ->
                resuming(t) { now, again -> if (!again) now.upload(i, target, p.statSize, t::count) else { i.channel.position(0); now.resumeUpload(i, target, p.statSize, t::count) } }
            } }
            if (t.cancelled) break
        }
        show(live!!.client!!, d)
    } }
    fun download(f: RemoteFile, u: Uri) = work { c ->
        val t = Transfer(f.name); val first = withContext(Dispatchers.IO) { runCatching { c.stat(f.path) }.getOrNull() }
        withContext(Dispatchers.IO) { Counted(app.contentResolver.openOutputStream(u, "wt")!!) }.use { o ->
            resuming(t) { now, again -> if (!again) now.download(f.path, o, t::count) else {
                // The rest of another version of the file would make a mix of the two
                val same = now.stat(f.path); if (first == null || same == null || same.size != first.size || same.mtime != first.mtime) throw IOException(app.getString(R.string.file_changed, f.name))
                if (o.count < first.size) now.resumeDownload(f.path, o, o.count, t::count)
                if (!t.cancelled && o.count != first.size) throw IOException(app.getString(R.string.file_changed, f.name))
            } }
        }
        notice = app.getString(if (t.cancelled) R.string.cancelled else R.string.saved, f.name)
    }
    /** What has reached the file; the stream stays open while the connection is being restored. */
    private class Counted(private val o: java.io.OutputStream) : java.io.OutputStream() {
        @Volatile var count = 0L
        override fun write(b: Int) { o.write(b); count++ }
        override fun write(b: ByteArray, off: Int, n: Int) { o.write(b, off, n); count += n }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    /** Runs a transfer, and when the connection is lost, restores it and goes on from the same place: [f] gets true then. */
    private suspend fun resuming(t: Transfer, f: (RemoteFiles, Boolean) -> Unit) {
        val l = live!!; val log = app.logs.writer(l.connection); var again = false; var attempt = 0; transfer = t
        try { while (true) {
            val since = SystemClock.elapsedRealtime(); var lost: Exception
            // After a change of the network no answer will come over the old connection: do not wait for a timeout
            val watch = scope.launch { var seen = app.network.changes; while (true) { delay(500); if (app.network.changes != seen) { seen = app.network.changes; withContext(Dispatchers.IO) { l.link?.takeIf { it.orphaned }?.close() } } } }
            try { withContext(Dispatchers.IO) { f(l.client!!, again) }; return } catch (e: CancellationException) { throw e } catch (e: Exception) { lost = e } finally { watch.cancel() }
            if (t.cancelled) return
            delay(300); if (!app.settings.prefs.value.reconnect || l.link?.isConnected == true) throw lost
            log("files: connection lost at byte ${t.bytes} of ${t.name}: ${lost.message ?: lost}"); t.waiting = true
            if (SystemClock.elapsedRealtime() - since > Backoff.STABLE_MS) attempt = 0
            while (true) {
                if (attempt >= Backoff.LIMIT) throw lost
                if (!unlessCancelled(t) { app.network.pause(Backoff.delayMs(attempt++)) }) return
                try { if (!unlessCancelled(t) { app.sessions.reconnectFiles(l) }) return; break } catch (e: CancellationException) { throw e } catch (e: PermanentError) { throw e } catch (e: Exception) { lost = e }
            }
            t.waiting = false; again = true
        } } finally { transfer = null }
    }
    /** Returns false at once when the user cancels the transfer. */
    private suspend fun unlessCancelled(t: Transfer, f: suspend () -> Unit): Boolean = coroutineScope {
        val job = async { f() }; while (job.isActive && !t.cancelled) delay(100)
        if (t.cancelled) { job.cancel(); false } else { job.await(); true }
    }
    fun close() { transfer?.cancelled = true; scope.cancel(); (live?.let(::listOf) ?: app.sessions.files.value.filter { it.connection.id == id && it.client == null }).forEach(app.sessions::closeFiles) }
}

/** Main thread only. */
object Browsers {
    private val open = HashMap<Long, Browser>()
    fun get(key: Long, make: () -> Browser) = open.getOrPut(key, make)
    fun close(key: Long) { open.remove(key)?.close() }
    /** The app is opened anew: no screen will come back for these. */
    fun closeAll() = open.keys.toList().forEach(::close)
    /** The same when the user has closed the window while it was locked. */
    fun closeOf(window: Any) = open.filterValues { it.window == System.identityHashCode(window) }.keys.forEach(::close)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun FilesScreen(act: Actions, id: Long, scp: Boolean) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val key = androidx.compose.runtime.saveable.rememberSaveable { System.nanoTime() }
    var last by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) } // for a new process
    val b = remember(key) { Browsers.get(key) { Browser(id, scp, last) } }.also { it.window = System.identityHashCode(act.activity) }
    val dir = b.dir; val files = b.files; val busy = b.busy; val transfer = b.transfer; val conn = b.conn; val live = b.live; val work = b::work; val show: suspend (RemoteFiles, String) -> Unit = b::show
    LaunchedEffect(dir) { if (dir != null) last = dir }
    b.notice?.let { m -> LaunchedEffect(m) { act.toast(m); b.notice = null } }
    // Behind the lock, and when the system destroys the window, the browser waits for its screen
    DisposableEffect(key) { onDispose { if (!app.lock.locked.value && (act.activity.isFinishing || !act.activity.isDestroyed && !act.activity.isChangingConfigurations)) Browsers.close(key) } }
    val up = { dir?.takeIf { it != "/" }?.let { d -> work { show(it, d.substringBeforeLast('/').ifEmpty { "/" }) } } ?: act.nav.popBackStack(); Unit }
    BackHandler(transfer == null && dir != null && dir != "/") { up() }

    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { b.upload(it) }
    val view = androidx.compose.ui.platform.LocalView.current
    val get = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> val f = b.saving; b.saving = null; scope.launch { hideKeyboardOfPicker(view) }
        if (u != null) { if (f == null) act.abandoned(u) else b.download(f, u) } }
    Scaffold(topBar = { TopAppBar({ Column { Text(b.title, maxLines = 1); dir?.let { Text(it, maxLines = 1, overflow = TextOverflow.StartEllipsis, style = MaterialTheme.typography.bodySmall) } } },
        navigationIcon = { IconButton({ act.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } }, actions = {
            IconButton({ b.naming = null to "" }, enabled = dir != null && !busy) { Icon(Icons.Default.CreateNewFolder, stringResource(R.string.new_folder)) }
            IconButton({ put.launch(arrayOf("*/*")) }, enabled = dir != null && !busy) { Icon(Icons.Default.Upload, stringResource(R.string.upload)) }
        }) }) { pad -> Column(Modifier.padding(pad)) {
        transfer?.let { t -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) {
            Text("${t.name} · ${Formatter.formatShortFileSize(ctx, t.bytes)}", maxLines = 1); if (t.waiting) Text(stringResource(R.string.reconnecting), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }; TextButton({ t.cancelled = true }) { Text(stringResource(R.string.cancel)) } } }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn {
            if (dir != null && dir != "/") item { ListItem({ Text("..") }, Modifier.clickable(!busy) { up() }, leadingContent = { Icon(Icons.Default.Folder, null) }) }
            items(files, { it.path }) { f ->
                fun save() { b.saving = f; get.launch(f.name) }
                ListItem({ Text(f.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }, Modifier.clickable(!busy) { if (f.isDir) work { show(it, f.path) } else save() },
                    leadingContent = { Icon(if (f.isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                    supportingContent = { Text(listOfNotNull(if (f.isDir) null else Formatter.formatShortFileSize(ctx, f.size), DateUtils.formatDateTime(ctx, f.mtime, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL), f.mode).joinToString(" · ")) },
                    trailingContent = { if (!busy) Menu(buildList {
                        if (!f.isDir) add(Triple(R.string.download, Icons.Default.Download, ::save))
                        add(Triple(R.string.rename, Icons.Default.Edit) { b.naming = f to f.name }); add(Triple(R.string.copy_path, Icons.Default.ContentCopy) { ctx.copy(f.path) }); add(Triple(R.string.delete, Icons.Default.Delete) { b.delete = f })
                    }) })
            }
        }
    } }
    // Closed only by the user: there may be a long explanation from the server
    b.failed?.let { m -> val leave = { b.failed = null; act.nav.popBackStack(); Unit }; val open = live
        AlertDialog(leave, title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (scp) R.string.files_scp else R.string.files)) }, text = { Column {
            Text(m, Modifier.weight(1f, false).verticalScroll(rememberScrollState()))
            if (open?.refusal != null) TextButton({ b.useScp(open) }) { Text(stringResource(R.string.use_scp)) }
            conn?.let { TextButton({ b.failed = null; act.nav.popBackStack(); act.log(it) }) { Text(stringResource(R.string.conn_log)) } }
        } }, confirmButton = { TextButton(leave) { Text(stringResource(R.string.ok)) } }) }
    b.naming?.let { (f, n) -> val ok = n.isNotBlank() && '/' !in n && n != "." && n != ".."
        AlertDialog({ b.naming = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (f == null) R.string.new_folder else R.string.rename)) }, text = { Field(n, { b.naming = f to it }, stringResource(R.string.name)) },
            confirmButton = { TextButton({ b.naming = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { if (f == null) c.mkdir(c.join(d, n)) else { if (c.exists(c.join(d, n))) throw IOException(ctx.getString(R.string.file_exists, n)); c.rename(f.path, c.join(d, n)) } }; show(c, d) } }, enabled = ok) { Text(stringResource(R.string.ok)) } }) }
    b.delete?.let { f -> Ask(stringResource(R.string.delete), f.path, stringResource(R.string.delete), { b.delete = null }) { b.delete = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { c.delete(f) }; show(c, d) } } }
}

/** The name comes from another app: keep only the last path component. A clipboard picture may have no extension. */
fun fileName(c: android.content.Context, u: Uri): String {
    val n = runCatching { c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment
    val name = n?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "file"
    return if ('.' in name) name else android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(c.contentResolver.getType(u))?.let { "$name.$it" } ?: name
}
/** Passes the contents and the size, which is -1 if the other app streams the file. */
fun <T> openFile(c: android.content.Context, u: Uri, f: (java.io.InputStream, Long) -> T): T =
    (c.contentResolver.openFileDescriptor(u, "r") ?: throw IOException(u.toString())).use { p -> java.io.FileInputStream(p.fileDescriptor).use { f(it, p.statSize) } }
