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
import com.symo.tap2shell.transport.ssh.SftpClient
import kotlinx.coroutines.*
import java.io.IOException

private class Transfer(val name: String) { var bytes by mutableLongStateOf(0L); @Volatile var cancelled = false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SftpScreen(act: Actions, id: Long) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf<LiveSftp?>(null) }; var title by remember { mutableStateOf("") }; var dir by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }; var busy by remember { mutableStateOf(true) }; var transfer by remember { mutableStateOf<Transfer?>(null) }
    var naming by remember { mutableStateOf<Pair<RemoteFile?, String>?>(null) }; var delete by remember { mutableStateOf<RemoteFile?>(null) }; var saving by remember { mutableStateOf<RemoteFile?>(null) }
    fun work(f: suspend (SftpClient) -> Unit) { val c = live?.client ?: return; scope.launch { busy = true; try { f(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { act.toast(localized(e.message ?: e.toString())) } finally { busy = false } } }
    suspend fun show(c: SftpClient, path: String) { val (d, l) = withContext(Dispatchers.IO) { val r = c.resolve(path); r to c.list(r) }; dir = d; files = l }
    LaunchedEffect(id) {
        try { val c = app.dao.connection(id)!!; title = c.title; val s = app.sessions.openSftp(c); live = s; show(s.client!!, s.client!!.home()) }
        catch (e: CancellationException) { throw e } catch (e: Exception) { act.toast(localized(e.message ?: e.toString())); act.nav.popBackStack() } finally { busy = false }
    }
    DisposableEffect(id) { onDispose { transfer?.cancelled = true; (live?.let(::listOf) ?: app.sessions.files.value.filter { it.connection.id == id && it.client == null }).forEach(app.sessions::closeSftp) } }
    val up = { dir?.takeIf { it != "/" }?.let { d -> work { show(it, d.substringBeforeLast('/').ifEmpty { "/" }) } } ?: act.nav.popBackStack(); Unit }
    BackHandler(transfer == null && dir != null && dir != "/") { up() }

    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> val d = dir; if (d != null && uris.isNotEmpty()) work { c ->
        for (u in uris) {
            val name = displayName(ctx, u); val t = Transfer(name); transfer = t; val target = c.join(d, name)
            try { withContext(Dispatchers.IO) {
                // Существующий файл не перезаписываем молча.
                if (c.exists(target)) throw IOException(ctx.getString(R.string.file_exists, name))
                ctx.contentResolver.openInputStream(u)!!.use { i -> c.upload(i, target) { t.bytes = it; !t.cancelled } }
            } } finally { transfer = null }
            if (t.cancelled) break
        }
        show(c, d)
    } }
    val get = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> val f = saving; saving = null; if (u != null && f != null) work { c ->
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
    naming?.let { (f, n) -> val ok = n.isNotBlank() && '/' !in n && n != "." && n != ".."
        AlertDialog({ naming = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(if (f == null) R.string.new_folder else R.string.rename)) }, text = { Field(n, { naming = f to it }, stringResource(R.string.name)) },
            confirmButton = { TextButton({ naming = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { if (f == null) c.mkdir(c.join(d, n)) else { if (c.exists(c.join(d, n))) throw IOException(ctx.getString(R.string.file_exists, n)); c.rename(f.path, c.join(d, n)) } }; show(c, d) } }, enabled = ok) { Text(stringResource(R.string.ok)) } }) }
    delete?.let { f -> Ask(stringResource(R.string.delete), f.path, stringResource(R.string.delete), { delete = null }) { delete = null; val d = dir!!; work { c -> withContext(Dispatchers.IO) { c.delete(f) }; show(c, d) } } }
}

/** Имя приходит от чужого приложения: оставляем только последний компонент пути. */
private fun displayName(c: android.content.Context, u: Uri): String {
    val n = c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment
    return n?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "file"
}
