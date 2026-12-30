package com.symo.tap2shell

import android.net.Uri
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
import com.symo.tap2shell.transport.ssh.RemoteFile
import com.symo.tap2shell.transport.ssh.RemoteFiles
import kotlinx.coroutines.*
import java.io.IOException

private class Transfer(val name: String) { var bytes by mutableLongStateOf(0L); @Volatile var cancelled = false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun FilesScreen(act: Actions, id: Long, scp: Boolean) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf<LiveFiles?>(null) }; var title by remember { mutableStateOf("") }; var dir by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }; var busy by remember { mutableStateOf(true) }; var transfer by remember { mutableStateOf<Transfer?>(null) }
    var naming by remember { mutableStateOf<Pair<RemoteFile?, String>?>(null) }; var delete by remember { mutableStateOf<RemoteFile?>(null) }; var saving by remember { mutableStateOf<RemoteFile?>(null) }
    var last by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) } // the system may destroy the screen while a file is being picked
    var conn by remember { mutableStateOf<com.symo.tap2shell.data.Connection?>(null) }; var failed by remember { mutableStateOf<String?>(null) }
    fun work(f: suspend (RemoteFiles) -> Unit) { val c = live?.client ?: return; scope.launch { busy = true; try { f(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { conn?.let { app.logs.writer(it)("files: ${e.message ?: e}") }; act.toast(if (live?.link?.isConnected == false) ctx.getString(R.string.not_connected) else localized(e.message ?: e.toString())) } finally { busy = false } } }
    suspend fun show(c: RemoteFiles, path: String) { val (d, l) = withContext(Dispatchers.IO) { val r = c.resolve(path); r to c.list(r) }; dir = d; last = d; files = l; conn?.let { app.logs.writer(it)("files: $d, items: ${l.size}") } }
    LaunchedEffect(id) {
        try { val c = app.dao.connection(id)!!; title = c.title; conn = c; val s = app.sessions.openFiles(c, scp); live = s; if (s.client == null) failed = localized(s.refusal.orEmpty()) else {
            val c = s.client!!; val back = last; if (back == null || try { show(c, back); false } catch (e: CancellationException) { throw e } catch (e: Exception) { true }) show(c, withContext(Dispatchers.IO) { c.home() }) } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { failed = localized(e.message ?: e.toString()) } finally { busy = false }
    }
    DisposableEffect(id) { onDispose { transfer?.cancelled = true; (live?.let(::listOf) ?: app.sessions.files.value.filter { it.connection.id == id && it.client == null }).forEach(app.sessions::closeFiles) } }
    val up = { dir?.takeIf { it != "/" }?.let { d -> work { show(it, d.substringBeforeLast('/').ifEmpty { "/" }) } } ?: act.nav.popBackStack(); Unit }
    BackHandler(transfer == null && dir != null && dir != "/") { up() }

    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> val d = dir; if (d != null && uris.isNotEmpty()) work { c ->
        for (u in uris) {
            val name = fileName(ctx, u); val t = Transfer(name); transfer = t; val target = c.join(d, name)
            try { withContext(Dispatchers.IO) {
                // Never overwrite an existing file silently.
                if (c.exists(target)) throw IOException(ctx.getString(R.string.file_exists, name))
                openFile(ctx, u) { i, size -> c.upload(i, target, size) { t.bytes = it; !t.cancelled } }
            } } finally { transfer = null }
            if (t.cancelled) break
        }
        show(c, d)
    } }
    val view = androidx.compose.ui.platform.LocalView.current
    val get = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> val f = saving; saving = null; scope.launch { hideKeyboardOfPicker(view) }; if (u != null && f == null) act.abandoned(u); if (u != null && f != null) work { c ->
        val t = Transfer(f.name); transfer = t
        try { withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(u, "wt")!!.use { o -> c.download(f.path, o) { t.bytes = it; !t.cancelled } } }; act.toast(ctx.getString(if (t.cancelled) R.string.cancelled else R.string.saved, f.name)) } finally { transfer = null }
    } }
    Scaffold(topBar = { TopAppBar({ Column { Text(title, maxLines = 1); dir?.let { Text(it, maxLines = 1, overflow = TextOverflow.StartEllipsis, style = MaterialTheme.typography.bodySmall) } } },
        navigationIcon = { IconButton({ act.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } }, actions = {
            IconButton({ naming = null to "" }, enabled = dir != null && !busy) { Icon(Icons.Default.CreateNewFolder, stringResource(R.string.new_folder)) }
            IconButton({ put.launch(arrayOf("*/*")) }, enabled = dir != null && !busy) { Icon(Icons.Default.Upload, stringResource(R.string.upload)) }
        }) }) { pad -> Column(Modifier.padding(pad)) {
        transfer?.let { t -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Text("${t.name} · ${Formatter.formatShortFileSize(ctx, t.bytes)}", Modifier.weight(1f), maxLines = 1); TextButton({ t.cancelled = true }) { Text(stringResource(R.string.cancel)) } } }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn {
            if (dir != null && dir != "/") item { ListItem({ Text("..") }, Modifier.clickable(!busy) { up() }, leadingContent = { Icon(Icons.Default.Folder, null) }) }
            items(files, { it.path }) { f ->
                fun save() { saving = f; get.launch(f.name) }
                ListItem({ Text(f.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }, Modifier.clickable(!busy) { if (f.isDir) work { show(it, f.path) } else save() },
                    leadingContent = { Icon(if (f.isDir) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                    supportingContent = { Text(listOfNotNull(if (f.isDir) null else Formatter.formatShortFileSize(ctx, f.size), DateUtils.formatDateTime(ctx, f.mtime, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL), f.mode).joinToString(" · ")) },
                    trailingContent = { if (!busy) Menu(buildList {
                        if (!f.isDir) add(Triple(R.string.download, Icons.Default.Download, ::save))
                        add(Triple(R.string.rename, Icons.Default.Edit) { naming = f to f.name }); add(Triple(R.string.copy_path, Icons.Default.ContentCopy) { ctx.copy(f.path) }); add(Triple(R.string.delete, Icons.Default.Delete) { delete = f })
                    }) })
            }
        }
    } }
    // Closed only by the user: there may be a long explanation from the server
    failed?.let { m -> val leave = { failed = null; act.nav.popBackStack(); Unit }; val open = live
        AlertDialog(leave, title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (scp) R.string.files_scp else R.string.files)) }, text = { Column {
            Text(m, Modifier.weight(1f, false).verticalScroll(rememberScrollState()))
            if (open?.refusal != null) TextButton({ failed = null; scope.launch { busy = true
                try { val s = withContext(Dispatchers.IO) { open.link!!.scp() }; open.client = s; show(s, withContext(Dispatchers.IO) { s.home() }) } catch (e: CancellationException) { throw e } catch (e: Exception) { open.refusal = null; failed = localized(e.message ?: e.toString()) } finally { busy = false } } }) { Text(stringResource(R.string.use_scp)) }
            conn?.let { TextButton({ failed = null; act.nav.popBackStack(); act.log(it) }) { Text(stringResource(R.string.conn_log)) } }
        } }, confirmButton = { TextButton(leave) { Text(stringResource(R.string.ok)) } }) }
    naming?.let { (f, n) -> val ok = n.isNotBlank() && '/' !in n && n != "." && n != ".."
        AlertDialog({ naming = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (f == null) R.string.new_folder else R.string.rename)) }, text = { Field(n, { naming = f to it }, stringResource(R.string.name)) },
            confirmButton = { TextButton({ naming = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { if (f == null) c.mkdir(c.join(d, n)) else { if (c.exists(c.join(d, n))) throw IOException(ctx.getString(R.string.file_exists, n)); c.rename(f.path, c.join(d, n)) } }; show(c, d) } }, enabled = ok) { Text(stringResource(R.string.ok)) } }) }
    delete?.let { f -> Ask(stringResource(R.string.delete), f.path, stringResource(R.string.delete), { delete = null }) { delete = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { c.delete(f) }; show(c, d) } } }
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
