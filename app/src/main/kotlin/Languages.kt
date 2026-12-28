package com.symo.tap2shell

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Язык интерфейса: выбранный пользователем или язык системы; если перевода нет — английский.
 * С Android 13 выбор хранит система (он же виден в «Языках приложений»), раньше — наши настройки.
 * Новый язык: каталог values-<код> и строка здесь.
 */
object Languages {
    /** Код и название на самом языке, порядок — как в списке выбора. */
    val all = listOf("id" to "Bahasa Indonesia", "de" to "Deutsch", "en" to "English", "es" to "Español", "fr" to "Français", "it" to "Italiano", "nl" to "Nederlands",
        "pl" to "Polski", "pt" to "Português (Brasil)", "vi" to "Tiếng Việt", "tr" to "Türkçe", "be" to "Беларуская", "ru" to "Русский", "uk" to "Українська",
        "zh" to "中文(简体)", "ja" to "日本語", "ko" to "한국어")
    private val bySystem get() = Build.VERSION.SDK_INT >= 33

    /** Выбранный код или пустая строка — «как в системе». */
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

    /** Язык, который приложение подставляет само; с Android 13 это делает система. */
    val own: String get() = if (bySystem) "" else app.settings.prefs.value.language
}

/**
 * Ресурсы на выбранном языке для окна и приложения (до Android 13). Окно не пересоздаём: на Android 8 оно
 * после recreate() остаётся без фокуса, и приложение перестаёт отвечать.
 */
class Translated(private val base: () -> Context) {
    @Volatile private var made: Pair<String, Resources>? = null
    fun get(code: String, plain: Resources): Resources {
        if (code.isEmpty()) return plain
        made?.takeIf { it.first == code }?.let { return it.second }
        // Только отличие от системных настроек: поворот, тема и размер шрифта берутся из системы.
        val o = Configuration().apply { fontScale = 0f; setLocale(Locale.forLanguageTag(code)) }
        return base().createConfigurationContext(o).resources.also { made = code to it }
    }
    fun forget() { made = null }
}

/** Собственные сообщения модулей протоколов — на языке интерфейса; прочие показываем как есть. */
fun localized(message: String): String = when {
    message.startsWith("The server does not support SSH-2") -> app.getString(R.string.no_ssh2)
    message == "wrong key passphrase" -> app.getString(R.string.bad_passphrase)
    else -> message
}
