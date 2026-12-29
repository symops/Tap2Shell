package com.symo.tap2shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.symo.tap2shell.data.KeyLayout

private val names = mapOf("ESC" to "Esc", "TAB" to "Tab", "CTRL" to "Ctrl", "ALT" to "Alt", "LEFT" to "←", "UP" to "↑", "DOWN" to "↓", "RIGHT" to "→", "HOME" to "Home", "END" to "End",
    "PGUP" to "PgUp", "PGDN" to "PgDn", "INS" to "Ins", "DEL" to "Del", "ENTER" to "Enter", KeyLayout.PAGE to "Fn", KeyLayout.KEYBOARD to "⌨")
fun keyLabel(k: String) = KeyLayout.textOf(k) ?: names[k] ?: k

private class Drag(val key: String, val from: Pair<Int, Int>?, at: Offset) { var at by mutableStateOf(at) }

/**
 * Keys above the keyboard, arranged like the quick settings of Android: the panel is on top, all keys are below it.
 * A key is dragged within the panel, from the lower part into it, and out of it to be removed. The same can be done without dragging, through the menu of a key.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun KeysScreen(act: Actions) {
    val p by app.settings.prefs.collectAsStateWithLifecycle(); val rows = remember(p.keys) { KeyLayout.parse(p.keys) }; val now by rememberUpdatedState(rows)
    var add by remember { mutableStateOf<Int?>(null) }; var reset by remember { mutableStateOf(false) }; var menu by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var drag by remember { mutableStateOf<Drag?>(null) }; val haptic = LocalHapticFeedback.current
    // Places on the screen, in root coordinates
    val rowAt = remember { arrayOfNulls<Rect>(4) }; val poolAt = remember { HashMap<String, Rect>() }; var pool by remember { mutableStateOf(Rect.Zero) }; var origin by remember { mutableStateOf(Offset.Zero) }
    fun edit(f: (List<MutableList<String>>) -> Unit) { menu = null; app.settings.update { s -> s.copy(keys = KeyLayout.format(KeyLayout.parse(s.keys).map { it.toMutableList() }.also(f))) } }
    /** The nearest row; the place is counted without the dragged key. Null outside the panel. */
    fun target(d: Drag): Pair<Int, Int>? {
        if (pool.contains(d.at)) return null; val all = rowAt.filterNotNull(); if (all.size < 4 || d.at.y < all.minOf { it.top } - all[0].height || d.at.y > all.maxOf { it.bottom } + all[0].height || d.at.x < all[0].left - all[0].height || d.at.x > all[0].right + 2 * all[0].height) return null
        val r = rowAt.indices.minBy { kotlin.math.abs(rowAt[it]!!.center.y - d.at.y) }; val n = now[r].size - if (d.from?.first == r) 1 else 0; if (n >= KeyLayout.MAX) return null
        return r to ((d.at.x - rowAt[r]!!.left) / (rowAt[r]!!.width / (n + 1))).toInt().coerceIn(0, n)
    }
    fun drop() { val d = drag ?: return; drag = null; val to = target(d)
        // Outside both parts, and over a full row, nothing changes
        if (to != null || (d.from != null && pool.contains(d.at))) app.settings.update { it.copy(keys = KeyLayout.format(KeyLayout.move(KeyLayout.parse(it.keys), d.key, d.from, to))) } }
    fun begin(d: Drag) { menu = null; drag = d; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }

    Page(act, stringResource(R.string.edit_keys), { IconButton({ reset = true }) { Icon(Icons.Default.RestartAlt, stringResource(R.string.reset)) } }, null) {
        val d = drag; val to = d?.let(::target); val shown = if (d != null && (to != null || d.from != null && pool.contains(d.at))) KeyLayout.move(rows, d.key, d.from, to) else rows
        val mark = if (d == null) null else to ?: d.from.takeIf { !pool.contains(d.at) }

        // The gestures are caught by the containers, because the key under the finger changes its place while it is dragged
        @Composable fun Panel(m: Modifier) { var base by remember { mutableStateOf(Offset.Zero) }
            Column(m.onGloballyPositioned { base = it.positionInRoot() }.pointerInput(Unit) {
                detectDragGestures({ o -> val at = o + base; val r = rowAt.indexOfFirst { it?.contains(at) == true }; val keys = now.getOrNull(r).orEmpty()
                    if (keys.isNotEmpty()) { val i = ((at.x - rowAt[r]!!.left) / (rowAt[r]!!.width / keys.size)).toInt().coerceIn(0, keys.size - 1); begin(Drag(keys[i], r to i, at)) } }, ::drop, { drag = null }) { c, by -> drag?.let { c.consume(); it.at += by } }
            }, Arrangement.spacedBy(4.dp)) {
                shown.forEachIndexed { r, keys ->
                    if (r % 2 == 0) Text(stringResource(R.string.page_n, r / 2 + 1), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).height(44.dp).onGloballyPositioned { rowAt[r] = Rect(it.positionInRoot(), it.size.toSize()) }.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp))) {
                            keys.forEachIndexed { i, k -> Box(Modifier.weight(1f).padding(1.dp)) {
                                Key(k, Modifier.fillMaxSize(), ghost = mark == r to i, small = true) { if (drag == null) menu = r to i }
                                DropdownMenu(menu == r to i && drag == null, { menu = null }) { ScreenGuard.ForThisWindow()
                                    if (i > 0) DropdownMenuItem({ Text(stringResource(R.string.move_left)) }, { edit { it[r].add(i - 1, it[r].removeAt(i)) } })
                                    if (i < keys.size - 1) DropdownMenuItem({ Text(stringResource(R.string.move_right)) }, { edit { it[r].add(i + 1, it[r].removeAt(i)) } })
                                    val other = r xor 1
                                    if (rows[other].size < KeyLayout.MAX) DropdownMenuItem({ Text(stringResource(R.string.other_row)) }, { edit { it[other].add(it[r].removeAt(i)) } })
                                    DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { edit { it[r].removeAt(i) } })
                                }
                            } }
                        }
                        IconButton({ add = r }, enabled = rows[r].size < KeyLayout.MAX) { Icon(Icons.Default.Add, stringResource(R.string.add_key) + " ${r + 1}") }
                    }
                }
            } }
        @Composable fun Pool(m: Modifier) { var base by remember { mutableStateOf(Offset.Zero) }; val out = d?.from != null
            Box(m.onGloballyPositioned { pool = Rect(it.positionInRoot(), it.size.toSize()) }.background(if (out) MaterialTheme.colorScheme.errorContainer.copy(alpha = if (pool.contains(d!!.at)) 1f else 0.4f) else MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp))) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = d == null).onGloballyPositioned { base = it.positionInRoot() }.pointerInput(Unit) {
                    detectDragGesturesAfterLongPress({ o -> val at = o + base; poolAt.entries.find { it.value.contains(at) }?.let { begin(Drag(it.key, null, at)) } }, ::drop, { drag = null }) { c, by -> drag?.let { c.consume(); it.at += by } }
                }.padding(12.dp).alpha(if (out) 0.2f else 1f), Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.all_keys), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { (KeyLayout.NAMED + KeyLayout.SYMBOLS).forEach { k ->
                        Key(k, Modifier.height(44.dp).widthIn(min = 44.dp).onGloballyPositioned { poolAt[k] = Rect(it.positionInRoot(), it.size.toSize()) }, if (k == KeyLayout.PAGE) stringResource(R.string.next_page) else null) { edit { l -> l.firstOrNull { it.size < KeyLayout.MAX }?.add(k) } }
                    } }
                }
                if (out) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) { Icon(Icons.Default.Delete, null); Text(stringResource(R.string.drop_remove)) }
            } }
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
            BoxWithConstraints {
                if (maxWidth > maxHeight) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Panel(Modifier.weight(1f).verticalScroll(rememberScrollState(), enabled = false)); Pool(Modifier.weight(1f).fillMaxHeight()) }
                else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(stringResource(R.string.keys_hint), style = MaterialTheme.typography.bodySmall); Panel(Modifier); Pool(Modifier.weight(1f).fillMaxWidth()) }
            }
            // Above the finger, which would hide it
            if (d != null) Key(d.key, Modifier.offset { IntOffset((d.at.x - origin.x - 28.dp.toPx()).toInt(), (d.at.y - origin.y - 60.dp.toPx()).toInt()) }.shadow(8.dp, RoundedCornerShape(8.dp)).height(44.dp).widthIn(56.dp, 160.dp)) {}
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

@Composable private fun KeyFace(k: String, hint: String? = null, small: Boolean = false) {
    if (k == KeyLayout.KEYBOARD) Icon(Icons.Default.Keyboard, stringResource(R.string.keyboard)) else if (k == KeyLayout.PASTE) Icon(Icons.Default.ContentPaste, stringResource(R.string.paste))
    else Text(keyLabel(k) + hint?.let { " · $it" }.orEmpty(), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, autoSize = if (small) TextAutoSize.StepBased(8.sp, 14.sp, 0.5.sp) else null)
}
/** [ghost] marks the place where the dragged key will land; with [small] a long name shrinks to fit. */
@Composable private fun Key(k: String, m: Modifier, hint: String? = null, ghost: Boolean = false, small: Boolean = false, press: () -> Unit) {
    val shape = RoundedCornerShape(8.dp); val c = MaterialTheme.colorScheme
    Box(m.clip(shape).background(if (ghost) c.primary.copy(alpha = 0.25f) else c.secondaryContainer).then(if (ghost) Modifier.border(2.dp, c.primary, shape) else Modifier).clickable(role = Role.Button, onClick = press).padding(horizontal = if (small) 2.dp else 4.dp), Alignment.Center) { KeyFace(k, hint, small) }
}
@Composable private fun KeyChip(k: String, hint: String? = null, press: () -> Unit) = AssistChip(press, { KeyFace(k, hint) })
