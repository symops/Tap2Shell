package com.symo.tap2shell

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.KeyLayout

private val names = mapOf("ESC" to "Esc", "TAB" to "Tab", "CTRL" to "Ctrl", "ALT" to "Alt", "LEFT" to "←", "UP" to "↑", "DOWN" to "↓", "RIGHT" to "→", "HOME" to "Home", "END" to "End",
    "PGUP" to "PgUp", "PGDN" to "PgDn", "INS" to "Ins", "DEL" to "Del", "ENTER" to "Enter", KeyLayout.PAGE to "Fn", KeyLayout.KEYBOARD to "⌨")
fun keyLabel(k: String) = KeyLayout.textOf(k) ?: names[k] ?: k

/** Keys above the keyboard: tapping a key opens its menu, "+" appends to the row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun KeysScreen(act: Actions) {
    val p by app.settings.prefs.collectAsStateWithLifecycle(); val rows = remember(p.keys) { KeyLayout.parse(p.keys) }
    var add by remember { mutableStateOf<Int?>(null) }; var reset by remember { mutableStateOf(false) }; var menu by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun edit(f: (List<MutableList<String>>) -> Unit) { menu = null; app.settings.update { s -> s.copy(keys = KeyLayout.format(KeyLayout.parse(s.keys).map { it.toMutableList() }.also(f))) } }
    Page(act, stringResource(R.string.edit_keys), { IconButton({ reset = true }) { Icon(Icons.Default.RestartAlt, stringResource(R.string.reset)) } }) {
        rows.forEachIndexed { r, keys ->
            if (r % 2 == 0) Header(stringResource(R.string.page_n, r / 2 + 1)) else HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                keys.forEachIndexed { i, k -> Box {
                    KeyChip(k) { menu = r to i }
                    DropdownMenu(menu == r to i, { menu = null }) { ScreenGuard.ForThisWindow()
                        if (i > 0) DropdownMenuItem({ Text(stringResource(R.string.move_left)) }, { edit { it[r].add(i - 1, it[r].removeAt(i)) } })
                        if (i < keys.size - 1) DropdownMenuItem({ Text(stringResource(R.string.move_right)) }, { edit { it[r].add(i + 1, it[r].removeAt(i)) } })
                        val other = r xor 1
                        if (rows[other].size < KeyLayout.MAX) DropdownMenuItem({ Text(stringResource(R.string.other_row)) }, { edit { it[other].add(it[r].removeAt(i)) } })
                        DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { edit { it[r].removeAt(i) } })
                    }
                } }
                if (keys.size < KeyLayout.MAX) { val d = stringResource(R.string.add_key) + " ${r + 1}"; AssistChip({ add = r }, { Icon(Icons.Default.Add, null) }, Modifier.semantics { contentDescription = d }) }
            }
        }
    }
    if (reset) Ask(stringResource(R.string.edit_keys), stringResource(R.string.reset_keys_sure), stringResource(R.string.reset), { reset = false }) { reset = false; app.settings.update { it.copy(keys = KeyLayout.DEFAULT) } }
    add?.let { r ->
        var own by remember { mutableStateOf("") }; fun put(k: String) { add = null; edit { it[r].add(k) } }
        AlertDialog({ add = null }, title = { ScreenGuard.ForThisWindow(); Text(stringResource(R.string.add_key)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Before Android 9 the first field gets the focus and the keyboard covers the buttons: give the focus to an empty spot.
                Spacer(Modifier.size(1.dp).focusable())
                Field(own, { own = it.replace("\n", "").take(KeyLayout.MAX_TEXT) }, stringResource(R.string.own_text))
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { (KeyLayout.NAMED + KeyLayout.SYMBOLS).forEach { k -> KeyChip(k, if (k == KeyLayout.PAGE) stringResource(R.string.next_page) else null) { put(k) } } }
            }
        }, dismissButton = { TextButton({ add = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton({ put(KeyLayout.text(own)) }, enabled = own.isNotEmpty()) { Text(stringResource(R.string.add)) } })
    }
}

@Composable private fun KeyChip(k: String, hint: String? = null, press: () -> Unit) { val kb = stringResource(R.string.keyboard)
    AssistChip(press, { if (k == KeyLayout.KEYBOARD) Icon(Icons.Default.Keyboard, kb) else if (k == KeyLayout.PASTE) Icon(Icons.Default.ContentPaste, stringResource(R.string.paste)) else Text(keyLabel(k) + hint?.let { " · $it" }.orEmpty(), maxLines = 1) }) }
