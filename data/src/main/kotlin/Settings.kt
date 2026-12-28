package com.symo.tap2shell.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class VolumeKeys { SYSTEM, FONT_SIZE, ARROWS }

data class Prefs(
    val darkTheme: Int = 0, // 0 — как в системе, 1 — светлая, 2 — тёмная
    val terminalTheme: String = "dark", val fontSize: Int = 14, val scrollback: Int = 5000, val keepScreenOn: Boolean = true,
    val volumeKeys: VolumeKeys = VolumeKeys.FONT_SIZE, val bell: Boolean = true, val extraKeys: Boolean = true,
    val lock: Boolean = false, val lockAfterSec: Int = 60, val hasPin: Boolean = false,
    /** FLAG_SECURE: снимки, запись экрана, трансляция, миниатюра в «Недавних». */
    val blockScreenshots: Boolean = true,
    /** Содержимое окон не отдаётся службам специальных возможностей (включая TalkBack). */
    val hideFromAccessibility: Boolean = true,
    /** Предупреждать о службах, которые могут читать экран. */
    val warnAccessibility: Boolean = true,
    val trustedServices: Set<String> = emptySet(),
    /** Отдавать текст терминала службам спец. возможностей: нужно TalkBack, но виден он будет любой службе. */
    val speakTerminal: Boolean = false,
    /** Код языка или пусто — как в системе. С Android 13 не используется: выбор хранит система. */
    val language: String = "",
    /** См. [KeyLayout]. */
    val keys: String = KeyLayout.DEFAULT,
    /** Переподключать SSH и пробросы после обрыва и смены сети. */
    val reconnect: Boolean = true,
    /** Верхняя панель терминала; без неё меню вызывается касанием. */
    val topBar: Boolean = false,
)

class Settings(c: Context) {
    private val sp: SharedPreferences = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val prefs: StateFlow<Prefs> = state

    private fun read(): Prefs { val d = Prefs(); return Prefs(
        sp.getInt("dark", d.darkTheme), sp.getString("term", d.terminalTheme)!!, sp.getInt("font", d.fontSize), sp.getInt("rows", d.scrollback),
        sp.getBoolean("screenOn", d.keepScreenOn), runCatching { VolumeKeys.valueOf(sp.getString("volume", "")!!) }.getOrDefault(d.volumeKeys),
        sp.getBoolean("bell", d.bell), sp.getBoolean("extra", d.extraKeys), sp.getBoolean("lock", d.lock), sp.getInt("lockAfter", d.lockAfterSec),
        sp.contains("pin"), sp.getBoolean("secure", d.blockScreenshots), sp.getBoolean("noA11y", d.hideFromAccessibility),
        sp.getBoolean("warnA11y", d.warnAccessibility), sp.getStringSet("trusted", null)?.toSet().orEmpty(), sp.getBoolean("speak", d.speakTerminal), sp.getString("lang", d.language)!!, sp.getString("keys", d.keys)!!, sp.getBoolean("reconnect", d.reconnect), sp.getBoolean("topBar", d.topBar)) }

    @Synchronized fun update(f: (Prefs) -> Prefs) {
        val p = f(state.value)
        sp.edit().putInt("dark", p.darkTheme).putString("term", p.terminalTheme).putInt("font", p.fontSize).putInt("rows", p.scrollback)
            .putBoolean("screenOn", p.keepScreenOn).putString("volume", p.volumeKeys.name).putBoolean("bell", p.bell).putBoolean("extra", p.extraKeys)
            .putBoolean("lock", p.lock).putInt("lockAfter", p.lockAfterSec).putBoolean("secure", p.blockScreenshots).putBoolean("noA11y", p.hideFromAccessibility)
            .putBoolean("warnA11y", p.warnAccessibility).putStringSet("trusted", p.trustedServices).putBoolean("speak", p.speakTerminal).putString("lang", p.language).putString("keys", p.keys).putBoolean("reconnect", p.reconnect).putBoolean("topBar", p.topBar).apply()
        state.value = read()
    }

    // --- PIN: PBKDF2 + задержка после серии ошибок (переживает перезапуск) ---
    private fun hash(pin: String, salt: ByteArray) = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 210_000, 256)).encoded
    fun setPin(pin: String?) {
        val e = sp.edit().remove("pinFails").remove("pinUntil")
        if (pin == null) e.remove("pin") else {
            val salt = ByteArray(16).also(SecureRandom()::nextBytes); val b = Base64.getEncoder()
            e.putString("pin", b.encodeToString(salt) + ":" + b.encodeToString(hash(pin, salt)))
        }
        e.commit(); state.value = read()
    }
    fun pinDelayMs(): Long = (sp.getLong("pinUntil", 0) - System.currentTimeMillis()).coerceIn(0, 300_000)
    fun checkPin(pin: String): Boolean {
        if (pinDelayMs() > 0) return false
        val (s, h) = (sp.getString("pin", null) ?: return false).split(":").map { Base64.getDecoder().decode(it) }
        if (MessageDigest.isEqual(hash(pin, s), h)) { sp.edit().remove("pinFails").remove("pinUntil").commit(); return true }
        val fails = sp.getInt("pinFails", 0) + 1; val e = sp.edit().putInt("pinFails", fails)
        if (fails >= 5) e.putLong("pinUntil", System.currentTimeMillis() + (30_000L shl (fails - 5).coerceAtMost(4)).coerceAtMost(300_000))
        e.commit(); return false
    }
}
