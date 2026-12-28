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
import java.io.IOException
import java.security.GeneralSecurityException

/** System file picker. Belongs to the window, not a screen: the app lock may remove the screen while a file is being picked. */
class Files(private val a: MainActivity) {
    private var waiting: CompletableDeferred<Uri?>? = null
    private val create = a.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { waiting?.complete(it) }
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
        val b = withContext(Dispatchers.IO) { (a.contentResolver.openInputStream(u) ?: throw IOException(u.toString())).use { s ->
            val o = java.io.ByteArrayOutputStream(); val x = ByteArray(65536); while (o.size() <= Backup.MAX_SIZE) { val n = s.read(x); if (n < 0) break; o.write(x, 0, n) }; o.toByteArray() } }
        if (b.size <= Backup.MAX_SIZE && Backup.isBackup(b)) opened.value = b else say(a.getString(R.string.backup_not))
    }
}

@Composable fun BackupSettings(a: MainActivity) {
    var ask by remember { mutableStateOf(false) }
    Header(stringResource(R.string.backup)); Text(stringResource(R.string.backup_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton({ ask = true }) { Text(stringResource(R.string.export_file)) }; TextButton({ a.files.import() }) { Text(stringResource(R.string.import_file)) }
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
