package com.symo.tap2shell.data

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Набор клавиш над клавиатурой: две страницы по два ряда. Клавиша — имя из [NAMED] или «t:» и текст.
 * Стандартный набор повторяет порядок JuiceSSH.
 */
object KeyLayout {
    const val PAGE = "FN"; const val KEYBOARD = "KBD"; const val PASTE = "PASTE"
    const val MAX = 12; const val MAX_TEXT = 40
    val NAMED = listOf("ESC", "TAB", "CTRL", "ALT", "LEFT", "UP", "DOWN", "RIGHT", "HOME", "END", "PGUP", "PGDN", "INS", "DEL", "ENTER", PASTE, PAGE, KEYBOARD) + (1..12).map { "F$it" }
    val SYMBOLS = "~_:/|-\\;'\"`*&$#@!?%^+=<>()[]{}.,".map { text("$it") }
    val DEFAULT = listOf("ESC ${text("/")} ${text("|")} ${text("-")} HOME UP END PGUP FN", "TAB CTRL ALT LEFT DOWN RIGHT PGDN KBD", "F1 F2 F3 F4 F5 F6 FN", "F7 F8 F9 F10 F11 F12 KBD").joinToString("\n")

    fun text(s: String) = "t:" + URLEncoder.encode(s, "UTF-8")
    /** Текст клавиши или null, если это клавиша по имени. */
    fun textOf(key: String): String? = if (key.startsWith("t:")) URLDecoder.decode(key.substring(2), "UTF-8") else null

    /** Всегда четыре ряда; неизвестное и лишнее отбрасывается. */
    fun parse(s: String): List<List<String>> = s.split('\n').map { r -> r.split(' ').filter { k -> k in NAMED || runCatching { textOf(k) }.getOrNull()?.length in 1..MAX_TEXT }.take(MAX) }.let { l -> List(4) { l.getOrElse(it) { emptyList() } } }
    fun format(rows: List<List<String>>) = rows.joinToString("\n") { it.joinToString(" ") }
}
