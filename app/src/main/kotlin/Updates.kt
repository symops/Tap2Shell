package com.symo.tap2shell

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Asks GitHub for the number of the latest release. Nothing is downloaded or installed. */
object Updates {
    private const val API = "https://api.github.com/repos/symops/Tap2Shell/releases/latest"
    private const val PAGE = "https://github.com/symops/Tap2Shell/releases/latest"
    private const val DAY = 24 * 3600_000L
    private val sp by lazy { app.getSharedPreferences("updates", Context.MODE_PRIVATE) }
    /** A newer version that the user has not dismissed. */
    val available by lazy { MutableStateFlow(sp.getString("found", null)?.takeIf(::isNew)) }

    private fun isNew(v: String) = newer(v, BuildConfig.VERSION_NAME) && v != sp.getString("dismissed", null)
    fun newer(a: String, b: String): Boolean {
        fun parts(s: String) = s.split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }; return false
    }
    fun version(reply: String) = JSONObject(reply).getString("tag_name").removePrefix("v").also { if (!Regex("[0-9]{1,5}([.][0-9]{1,5}){1,3}").matches(it)) throw IOException("version") }

    /** Returns a newer version, or null. */
    suspend fun check(): String? = withContext(Dispatchers.IO) {
        val c = URL(API).openConnection() as HttpURLConnection
        val v = try { c.connectTimeout = 10_000; c.readTimeout = 10_000; c.setRequestProperty("User-Agent", "Tap2Shell"); if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            version(c.inputStream.use { s -> val b = ByteArray(1 shl 20); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; String(b, 0, n) }) } finally { c.disconnect() }
        sp.edit().putLong("at", System.currentTimeMillis()).putString("found", v).apply(); available.value = v.takeIf(::isNew); v.takeIf { newer(it, BuildConfig.VERSION_NAME) }
    }
    /** At most once a day; a failure is not worth a message. */
    suspend fun checkDaily() { if (app.settings.prefs.value.updates && System.currentTimeMillis() - sp.getLong("at", 0) !in 0..DAY) try { check() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {} }
    fun dismiss() { sp.edit().putString("dismissed", available.value).apply(); available.value = null }
    fun open(c: Context) { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) } }
}
