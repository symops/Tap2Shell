package com.symo.tap2shell

import android.os.Build
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.Connection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** What happened while connecting, separately for every connection. Kept in memory only, so it disappears together with the process. */
class ConnectionLogs {
    private val all = HashMap<String, MutableStateFlow<List<String>>>()
    private val time = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    fun key(c: Connection) = if (c.id != 0L) "${c.id}" else "${c.type} ${c.title}"
    fun lines(key: String) = synchronized(all) { all.getOrPut(key) { MutableStateFlow(emptyList()) } }
    fun writer(c: Connection): (String) -> Unit { val f = lines(key(c)); return { m -> f.update { (it + "${LocalTime.now().format(time)} $m").takeLast(LIMIT) } } }
    fun start(c: Connection) = writer(c)("--- Tap2Shell ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}: ${c.type}")
    fun forget(c: Connection) { synchronized(all) { all.remove(key(c)) } }
    private companion object { const val LIMIT = 500 }
}

@Composable fun LogScreen(act: Actions, key: String) {
    val lines by app.logs.lines(key).collectAsStateWithLifecycle(); val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue) }
    Page(act, stringResource(R.string.conn_log), {
        IconButton({ copyText("log", lines.joinToString("\n")) }, enabled = lines.isNotEmpty()) { Icon(Icons.Default.ContentCopy, stringResource(R.string.copy_log)) }
    }, scroll) {
        if (lines.isEmpty()) Text(stringResource(R.string.log_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else SelectionContainer { Text(lines.joinToString("\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
    }
}
/** With [sensitive] Android 13 and later does not show the text in the preview after copying. */
fun copyText(label: String, text: String, sensitive: Boolean = false) {
    val c = android.content.ClipData.newPlainText(label, text)
    if (sensitive) c.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
    app.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(c)
}
