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
    val darkTheme: Int = 0, // 0: as in the system, 1: light, 2: dark
    val terminalTheme: String = "dark", val fontSize: Int = 14, val scrollback: Int = 5000, val keepScreenOn: Boolean = true,
    val volumeKeys: VolumeKeys = VolumeKeys.FONT_SIZE, val bell: Boolean = true, val extraKeys: Boolean = true,
    val lock: Boolean = false, val lockAfterSec: Int = 60, val hasPin: Boolean = false,
    /** FLAG_SECURE: screenshots, recording, casting, preview in Recents. */
    val blockScreenshots: Boolean = true,
    /** Window content is not exposed to accessibility services (including TalkBack). */
    val hideFromAccessibility: Boolean = true,
    /** Warn about services that can read the screen. */
    val warnAccessibility: Boolean = true,
    val trustedServices: Set<String> = emptySet(),
    /** Expose terminal text to accessibility services: TalkBack needs it, but any other service will see it too. */
    val speakTerminal: Boolean = false,
    /** Language code, or empty for the system language. Not used since Android 13, where the system stores the choice. */
    val language: String = "",
    /** See [KeyLayout]. */
    val keys: String = KeyLayout.DEFAULT,
    /** Reconnect SSH and forwards after a dropped connection or a network change. */
    val reconnect: Boolean = true,
    /** The top bar of the terminal; without it, a tap brings up the menu. */
    val topBar: Boolean = false,
    /** DNS server addresses separated by commas, or empty for the system DNS. */
    val dns: String = "",
    /** A blank card in Recents even if screenshots are allowed. */
    val hideRecents: Boolean = true,
    /** Services the user does not want to be told about while the content is hidden from them. Unlike [trustedServices], they still cause the full warning. */
    val knownServices: Set<String> = emptySet(),
    /** Notify about calls of programs in sessions that are not on the screen. */
    val notices: Boolean = true,
    /** Name of the terminal font file, or empty for the system font. */
    val font: String = "",
    /** Ask GitHub about new versions once a day. */
    val updates: Boolean = false,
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
        sp.getBoolean("warnA11y", d.warnAccessibility), sp.getStringSet("trusted", null)?.toSet().orEmpty(), sp.getBoolean("speak", d.speakTerminal), sp.getString("lang", d.language)!!, sp.getString("keys", d.keys)!!, sp.getBoolean("reconnect", d.reconnect), sp.getBoolean("topBar", d.topBar), sp.getString("dns", d.dns)!!, sp.getBoolean("noRecents", d.hideRecents), sp.getStringSet("known", null)?.toSet().orEmpty(), sp.getBoolean("notices", d.notices), sp.getString("ttf", d.font)!!, sp.getBoolean("updates", d.updates)) }

    @Synchronized fun update(f: (Prefs) -> Prefs) {
        val p = f(state.value)
        sp.edit().putInt("dark", p.darkTheme).putString("term", p.terminalTheme).putInt("font", p.fontSize).putInt("rows", p.scrollback)
            .putBoolean("screenOn", p.keepScreenOn).putString("volume", p.volumeKeys.name).putBoolean("bell", p.bell).putBoolean("extra", p.extraKeys)
            .putBoolean("lock", p.lock).putInt("lockAfter", p.lockAfterSec).putBoolean("secure", p.blockScreenshots).putBoolean("noA11y", p.hideFromAccessibility)
            .putBoolean("warnA11y", p.warnAccessibility).putStringSet("trusted", p.trustedServices).putBoolean("speak", p.speakTerminal).putString("lang", p.language).putString("keys", p.keys).putBoolean("reconnect", p.reconnect).putBoolean("topBar", p.topBar).putString("dns", p.dns).putBoolean("noRecents", p.hideRecents).putStringSet("known", p.knownServices).putBoolean("notices", p.notices).putString("ttf", p.font).putBoolean("updates", p.updates).apply()
        state.value = read()
    }

    // --- PIN: PBKDF2 plus a delay after repeated errors (survives a restart) ---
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
