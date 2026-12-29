package com.symo.tap2shell

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.symo.tap2shell.data.PhoneKeys
import com.symo.tap2shell.transport.Dialer
import com.symo.tap2shell.transport.fido.Ctap
import com.symo.tap2shell.transport.fido.SkKey
import com.symo.tap2shell.transport.shizuku.ShizukuShell
import com.symo.tap2shell.transport.ssh.SshLink
import com.symo.tap2shell.transport.DnsClient
import java.util.Locale

/**
 * Interface language: the user's choice or the system language, with English as the fallback.
 * Since Android 13 the system stores the choice (also shown in its app language settings); before that, our settings do.
 * To add a language: a values-<code> directory and a line here.
 */
object Languages {
    /** Code and native name, in the order of the selection list. */
    val all = listOf("id" to "Bahasa Indonesia", "de" to "Deutsch", "en" to "English", "es" to "Español", "fr" to "Français", "it" to "Italiano", "nl" to "Nederlands",
        "pl" to "Polski", "pt" to "Português (Brasil)", "vi" to "Tiếng Việt", "tr" to "Türkçe", "be" to "Беларуская", "ru" to "Русский", "uk" to "Українська",
        "zh" to "中文(简体)", "ja" to "日本語", "ko" to "한국어")
    private val bySystem get() = Build.VERSION.SDK_INT >= 33

    /** The chosen code, or an empty string for the system language. */
    fun chosen(c: Context): String {
        if (!bySystem) return app.settings.prefs.value.language
        val l = c.getSystemService(LocaleManager::class.java).applicationLocales
        return if (l.isEmpty) "" else all.firstOrNull { Locale.forLanguageTag(it.first).language == l[0].language }?.first.orEmpty()
    }
    fun choose(a: Context, code: String) {
        if (code == chosen(a)) return
        if (bySystem) a.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(code)
        else { app.settings.update { it.copy(language = code) }; app.languageChanged() }
    }

    /** The language the app applies itself; since Android 13 the system does it. */
    val own: String get() = if (bySystem) "" else app.settings.prefs.value.language
}

/**
 * Resources in the chosen language for the window and the app (before Android 13). The window is not recreated:
 * on Android 8 it loses the focus after recreate() and the app stops responding.
 */
class Translated(private val base: () -> Context) {
    @Volatile private var made: Pair<String, Resources>? = null
    fun get(code: String, plain: Resources): Resources {
        if (code.isEmpty()) return plain
        made?.takeIf { it.first == code }?.let { return it.second }
        // Only the difference from the system configuration: rotation, theme and font scale come from the system.
        val o = Configuration().apply { fontScale = 0f; setLocale(Locale.forLanguageTag(code)) }
        return base().createConfigurationContext(o).resources.also { made = code to it }
    }
    fun forget() { made = null }
}

/** Messages of the protocol modules in the interface language; anything else is shown as is. */
fun localized(message: String): String = when {
    message.startsWith("The server does not support SSH-2") -> app.getString(R.string.no_ssh2)
    message == "wrong key passphrase" -> app.getString(R.string.bad_passphrase)
    message == Dialer.NO_V4 -> app.getString(R.string.no_ipv4)
    message == Dialer.NO_V6 -> app.getString(R.string.no_ipv6)
    message == DnsClient.NOT_FOUND -> app.getString(R.string.dns_not_found)
    message == DnsClient.NO_ANSWER -> app.getString(R.string.dns_no_answer)
    message.startsWith(SshLink.SFTP_REFUSED) -> app.getString(R.string.sftp_refused)
    message.startsWith(SshLink.SFTP_MISSING) -> app.getString(R.string.sftp_missing)
    message.startsWith(SshLink.SFTP_NOT_STARTED) -> app.getString(R.string.sftp_not_started) + message.removePrefix(SshLink.SFTP_NOT_STARTED)
    message.startsWith(SshLink.SFTP_NOISE) -> app.getString(R.string.sftp_noise) + message.removePrefix(SshLink.SFTP_NOISE)
    message == PhoneKeys.GONE -> app.getString(R.string.key_gone)
    message == SkKey.LOCKED -> app.getString(R.string.sk_locked)
    message == Ctap.TIMEOUT -> app.getString(R.string.sk_timeout)
    message == Ctap.NOT_FIDO -> app.getString(R.string.sk_not_fido)
    message == Ctap.OTHER_KEY -> app.getString(R.string.sk_other)
    message == Ctap.PIN_BLOCKED -> app.getString(R.string.sk_pin_blocked)
    message == Ctap.NO_PIN -> app.getString(R.string.sk_no_pin)
    message == ShizukuShell.NO_ANSWER -> app.getString(R.string.shizuku_silent)
    message == ShizukuShell.NOT_RUNNING || message == ShizukuShell.TOO_OLD -> app.getString(R.string.shizuku_off)
    message == ShizukuShell.DENIED -> app.getString(R.string.shizuku_denied)
    message == ShizukuShell.STOPPED -> app.getString(R.string.shizuku_stopped)
    else -> message
}
