package com.symo.tap2shell

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.symo.tap2shell.data.Backup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import com.symo.tap2shell.data.ConfigImport
import com.symo.tap2shell.transport.SshConfig
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * The system destroyed our screen while the user was choosing a place, so nothing remembers what to write there.
 * An empty file must not pass for the real one: remove it and say so. A file that already has contents is not touched.
 */
fun abandoned(a: MainActivity, u: Uri) { a.lifecycleScope.launch {
    val name = withContext(Dispatchers.IO) { val n = fileName(a, u); runCatching { if (a.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize } == 0L) android.provider.DocumentsContract.deleteDocument(a.contentResolver, u) }; n }
    Toast.makeText(a, a.getString(R.string.cancelled, name), Toast.LENGTH_LONG).show()
} }

/** System file picker. Belongs to the window, not a screen: the app lock may remove the screen while a file is being picked. */
class Files(private val a: MainActivity) {
    private var waiting: CompletableDeferred<Uri?>? = null
    private val create = a.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { u ->
        waiting?.complete(u) ?: u?.let { abandoned(a, it) }; a.lifecycleScope.launch { hideKeyboardOfPicker(a.window.decorView) }
    }
    private val open = a.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { waiting?.complete(it) }
    private suspend fun ask(launch: () -> Unit): Uri? { waiting?.complete(null); return CompletableDeferred<Uri?>().also { waiting = it; launch() }.await() }
    /** A file that has been read and awaits its password. */
    val opened = MutableStateFlow<ByteArray?>(null)

    private fun run(f: suspend () -> Unit) { a.lifecycleScope.launch { try { f() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: GeneralSecurityException) { say(a.getString(R.string.vault_error)) } catch (e: Exception) { say(e.message ?: e.toString()) } } }
    /** A toast rather than a line at the bottom of the screen, which the lock would hide. */
    private fun say(t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()

    /** Deriving the key takes seconds, so encrypt while the user picks a location. */
    fun export(password: String) = run { coroutineScope {
        val work = async(Dispatchers.Default) { Backup.seal(Backup.collect(app.dao, app.settings.prefs.value), password) }
        val u = ask { create.launch("tap2shell-${java.time.LocalDate.now()}.t2s") }; if (u == null) { work.cancel(); return@coroutineScope }
        val data = work.await()
        withContext(Dispatchers.IO) { (a.contentResolver.openOutputStream(u, "wt") ?: throw IOException(u.toString())).use { it.write(data) } }
        say(a.getString(R.string.backup_saved))
    } }
    fun import() = run {
        val u = ask { open.launch(arrayOf("*/*")) } ?: return@run
        val b = read(u, Backup.MAX_SIZE)
        if (b.size <= Backup.MAX_SIZE && Backup.isBackup(b)) opened.value = b else say(a.getString(R.string.backup_not))
    }
    /** At most one byte more than [max], which shows that the file is too large. */
    private suspend fun read(u: Uri, max: Int) = withContext(Dispatchers.IO) { (a.contentResolver.openInputStream(u) ?: throw IOException(u.toString())).use { s ->
        val o = java.io.ByteArrayOutputStream(); val x = ByteArray(65536); while (o.size() <= max) { val n = s.read(x, 0, minOf(x.size, max + 1 - o.size())); if (n <= 0) break; o.write(x, 0, n) }; o.toByteArray() } }

    /** Hosts from an OpenSSH configuration that await a choice. */
    val hosts = MutableStateFlow<List<SshConfig.Host>?>(null)
    fun config() = run {
        val u = ask { open.launch(arrayOf("*/*")) } ?: return@run; val b = read(u, 1 shl 20)
        val h = if (b.size > 1 shl 20) emptyList() else withContext(Dispatchers.Default) { SshConfig.parse(String(b)) }
        if (h.isEmpty()) say(a.getString(R.string.config_empty)) else hosts.value = h
    }
    fun font() = run {
        val u = ask { open.launch(arrayOf("*/*")) } ?: return@run; val b = read(u, Fonts.MAX_SIZE); if (b.size > Fonts.MAX_SIZE) throw IOException(a.getString(R.string.font_bad))
        withContext(Dispatchers.IO) { Fonts.install(fileName(a, u), b) }
    }
}

@Composable fun HostsDialog(a: MainActivity) {
    val all = a.files.hosts.collectAsStateWithLifecycle().value ?: return; val old by remember { app.dao.connections() }.collectAsStateWithLifecycle(null); val taken = old?.map { it.name }?.toSet() ?: return
    var chosen by remember(all) { mutableStateOf(all.map { it.alias }.filter { it !in taken }.toSet()) }; var busy by remember(all) { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    AlertDialog({}, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.import_config)) }, text = { Column {
        Text(stringResource(R.string.config_hint), style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f, false)) { items(all, { it.alias }) { h -> val there = h.alias in taken
            Row(Modifier.fillMaxWidth().toggleable(h.alias in chosen, !there && !busy, Role.Checkbox) { chosen = if (it) chosen + h.alias else chosen - h.alias }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(h.alias in chosen, null, enabled = !there); Column(Modifier.padding(start = 12.dp)) { Text(h.alias)
                    Text(if (there) stringResource(R.string.config_there) else listOfNotNull(h.user?.let { "$it@" }.orEmpty() + h.address + ":" + h.port, h.jumps.takeIf { it.isNotEmpty() }?.joinToString(" → ", "← ") { it.host }).joinToString(" "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } } }
    } }, dismissButton = { TextButton({ a.files.hosts.value = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton({ busy = true; scope.launch { try { val n = ConfigImport.save(app.dao, all, chosen); ConnectionsWidget.refresh(app); a.files.hosts.value = null; Toast.makeText(a, a.getString(R.string.config_done, n), Toast.LENGTH_LONG).show() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Toast.makeText(a, e.message ?: e.toString(), Toast.LENGTH_LONG).show() } finally { busy = false } } }, enabled = !busy && chosen.isNotEmpty()) { Text(stringResource(R.string.ok)) } })
}

@Composable fun BackupSettings(a: MainActivity) {
    var ask by remember { mutableStateOf(false) }
    Header(stringResource(R.string.backup)); Text(stringResource(R.string.backup_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton({ ask = true }) { Text(stringResource(R.string.export_file)) }; TextButton({ a.files.import() }) { Text(stringResource(R.string.import_file)) }; TextButton({ a.files.config() }) { Text(stringResource(R.string.import_config)) }
    if (ask) { var p1 by remember { mutableStateOf("") }; var p2 by remember { mutableStateOf("") }
        AlertDialog({ ask = false }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.export_file)) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(p1, { p1 = it }, stringResource(R.string.backup_password), secret = true, hint = stringResource(R.string.backup_password_hint)); Field(p2, { p2 = it }, stringResource(R.string.repeat_password), secret = true, error = p2.isNotEmpty() && !p1.startsWith(p2)) } },
            dismissButton = { TextButton({ ask = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton({ ask = false; a.files.export(p1) }, enabled = p1.length >= Backup.MIN_PASSWORD && p1 == p2) { Text(stringResource(R.string.save)) } }) }
}

/** The password, then what is inside and what to do with the existing data. */
@Composable fun ImportDialog(a: MainActivity) {
    val file by a.files.opened.collectAsStateWithLifecycle(); val b = file ?: return; val scope = rememberCoroutineScope()
    var pass by remember(b) { mutableStateOf("") }; var error by remember(b) { mutableStateOf<String?>(null) }; var busy by remember(b) { mutableStateOf(false) }
    var content by remember(b) { mutableStateOf<Backup.Content?>(null) }; var replace by remember(b) { mutableStateOf(false) }
    fun close() { a.files.opened.value = null }
    fun work(f: suspend () -> Unit) { busy = true; error = null; scope.launch { try { f() } catch (e: Backup.BadPassword) { error = a.getString(R.string.backup_bad) } catch (e: Backup.NotBackup) { error = a.getString(R.string.backup_not) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: e.toString() } finally { busy = false } } }
    val c = content
    AlertDialog({}, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.import_file)) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (c == null) Field(pass, { pass = it; error = null }, stringResource(R.string.backup_password), secret = true, error = error != null)
        else { Text(stringResource(R.string.backup_contents, c.connections.size, c.identities.size, c.snippets.size, c.forwards.size)); Toggle(stringResource(R.string.replace_all), replace, stringResource(R.string.replace_all_hint), !busy) { replace = it } }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }; if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    } }, dismissButton = { TextButton(::close, enabled = !busy) { Text(stringResource(R.string.cancel)) } }, confirmButton = { TextButton({ work {
        if (c == null) content = withContext(Dispatchers.Default) { Backup.open(b, pass) }
        else {
            if (replace) app.sessions.closeAll()
            withContext(Dispatchers.Default) { Backup.restore(app.dao, c, replace) }
            // Change terminal settings only if the user chose to replace everything.
            if (replace) app.settings.update(c::apply)
            ConnectionsWidget.refresh(app); close(); Toast.makeText(a, a.getString(R.string.backup_done), Toast.LENGTH_LONG).show()
        }
    } }, enabled = !busy && (c != null || pass.isNotEmpty())) { Text(stringResource(R.string.ok)) } })
}
