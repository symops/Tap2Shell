package com.symo.tap2shell

import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** The terminal font chosen by the user: a copy of a TTF or OTF file inside the app. */
object Fonts {
    const val MAX_SIZE = 30 shl 20
    private val file get() = File(app.filesDir, "terminal-font")
    private var cached: Pair<String, Typeface>? = null

    /** Android 8.0 may release a dropped font while it measures some text, which is forbidden there and may abort the app. So nothing is dropped; there are few fonts, and they are mapped files. */
    private val kept = java.util.Collections.synchronizedList(ArrayList<Typeface>())
    private fun load(f: File) = runCatching { Typeface.Builder(f).build() }.getOrNull()?.also { if (android.os.Build.VERSION.SDK_INT < 28) kept += it }
    /** The columns of a terminal need characters of equal width. */
    private fun monospaced(t: Typeface) = Paint().run { typeface = t; textSize = 100f; abs(measureText("iiiiiiiiii") - measureText("WWWWWWWWWW")) < 1f && measureText("W") > 0 }

    fun install(name: String, data: ByteArray) {
        val new = File(app.filesDir, "terminal-font.new"); new.writeBytes(data)
        try { val t = load(new) ?: throw IOException(app.getString(R.string.font_bad)); if (!monospaced(t)) throw IOException(app.getString(R.string.font_not_mono)); if (!new.renameTo(file)) throw IOException(file.path) } finally { new.delete() }
        cached = null; app.settings.update { it.copy(font = name) }
    }
    fun reset() { app.settings.update { it.copy(font = "") }; cached = null; file.delete() }
    fun typeface(name: String): Typeface = if (name.isEmpty()) Typeface.MONOSPACE else cached?.takeIf { it.first == name }?.second ?: (load(file) ?: Typeface.MONOSPACE).also { cached = name to it }
}
