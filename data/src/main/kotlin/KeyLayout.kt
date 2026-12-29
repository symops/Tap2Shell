package com.symo.tap2shell.data

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Keys above the keyboard: two pages of two rows. A key is a name from [NAMED], or "t:" and text.
 * The default follows the JuiceSSH order.
 */
object KeyLayout {
    const val PAGE = "FN"; const val KEYBOARD = "KBD"; const val PASTE = "PASTE"
    const val MAX = 12; const val MAX_TEXT = 40
    val NAMED = listOf("ESC", "TAB", "CTRL", "ALT", "LEFT", "UP", "DOWN", "RIGHT", "HOME", "END", "PGUP", "PGDN", "INS", "DEL", "ENTER", PASTE, PAGE, KEYBOARD) + (1..12).map { "F$it" }
    val SYMBOLS = "~_:/|-\\;'\"`*&$#@!?%^+=<>()[]{}.,".map { text("$it") }
    val DEFAULT = listOf("ESC ${text("/")} ${text("|")} ${text("-")} HOME UP END PGUP FN", "TAB CTRL ALT LEFT DOWN RIGHT PGDN KBD", "F1 F2 F3 F4 F5 F6 FN", "F7 F8 F9 F10 F11 F12 KBD").joinToString("\n")

    fun text(s: String) = "t:" + URLEncoder.encode(s, "UTF-8")
    /** Text of the key, or null if it is a named key. */
    fun textOf(key: String): String? = if (key.startsWith("t:")) URLDecoder.decode(key.substring(2), "UTF-8") else null

    /** Always four rows; unknown and excess keys are dropped. */
    fun parse(s: String): List<List<String>> = s.split('\n').map { r -> r.split(' ').filter { k -> k in NAMED || runCatching { textOf(k) }.getOrNull()?.length in 1..MAX_TEXT }.take(MAX) }.let { l -> List(4) { l.getOrElse(it) { emptyList() } } }
    /** Moves the key at [from] (row, place) to [to], adds [key] there if [from] is null, or removes it if [to] is null. The place in [to] is counted without the moved key. A full row takes nothing. */
    fun move(rows: List<List<String>>, key: String, from: Pair<Int, Int>?, to: Pair<Int, Int>?): List<List<String>> {
        if (from != null && rows[from.first].getOrNull(from.second) != key) return rows // changed meanwhile
        val r = rows.map { it.toMutableList() }; if (from != null) r[from.first].removeAt(from.second)
        if (to != null) { val row = r[to.first]; if (row.size >= MAX) return rows; row.add(to.second.coerceIn(0, row.size), key) }
        return r
    }
    fun format(rows: List<List<String>>) = rows.joinToString("\n") { it.joinToString(" ") }
}
