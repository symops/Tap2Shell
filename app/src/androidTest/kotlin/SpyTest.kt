package com.symo.tap2shell

import android.app.UiAutomation
import android.content.Intent
import android.os.Build
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.Prefs
import org.junit.*
import org.junit.Assert.*

/** Настоящая служба специальных возможностей против защиты приложения. */
class SpyTest {
    private lateinit var d: UiDevice
    private val service get() = "${inst.context.packageName}/com.symo.tap2shell.SpyService"
    private fun s(id: Int) = app.getString(id)
    /** Последнее, что увидел «шпион» за [ms]. */
    private fun spy(kind: String, ms: Long = 2800): List<String> {
        fun all() = shell("logcat -d -v raw -s T2SSPY:I").lines().filter { it.startsWith(kind) }
        // Первая новая запись могла начаться до проверяемого действия, поэтому её отбрасываем.
        val was = all().size; Thread.sleep(ms); waitFor("шпион: $kind", 40_000) { all().size >= was + 3 }; return all().drop(was + 1)
    }

    @Before fun start() {
        // Иначе тестовый UiAutomation сам отключил бы все службы.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES; Configurator.getInstance().waitForIdleTimeout = 300
        inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES); d = UiDevice.getInstance(inst); grant()
        shell("settings delete secure enabled_accessibility_services")
        onMain { app.sessions.closeAll(); app.settings.setPin(null); app.settings.update { Prefs(terminalTheme = "light", hideFromAccessibility = false, topBar = true) }; app.lock.locked.value = false }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertNotNull(d.wait(Until.findObject(By.desc(s(R.string.local_shell))), 15_000)); assertNull(d.findObject(By.text(s(R.string.a11y_found))))
        shell("settings put secure enabled_accessibility_services $service"); shell("settings put secure accessibility_enabled 1")
        // Android замораживает процесс тестового APK как фоновый, и «шпион» молча перестаёт смотреть.
        if (Build.VERSION.SDK_INT >= 34) { waitFor("процесс шпиона") { shell("pidof ${inst.context.packageName}").isNotBlank() }; shell("am unfreeze --sticky ${inst.context.packageName}") }
    }
    @After fun stop() { shell("settings delete secure enabled_accessibility_services") }

    /** Настройки по умолчанию: служба не получает ни текста, ни событий, ни картинки. */
    @Test fun defaultsHideEverything() {
        onMain { app.settings.update { Prefs(terminalTheme = "light") } }; assertTrue(MainActivity.visible); Thread.sleep(1500)
        val tree = spy("TREE"); assertTrue("дерево: $tree", tree.isNotEmpty() && tree.all { it.removePrefix("TREE").isBlank() })
        val ev = spy("EVENTS"); assertTrue("события: $ev", ev.isNotEmpty() && ev.none { "Tap2Shell" in it || "Search" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("снимок: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }
    }

    @Test fun warnsHidesAndTrusts() {
        assertNotNull("нет предупреждения", d.wait(Until.findObject(By.text(s(R.string.a11y_found))), 10_000)); assertNotNull(d.findObject(By.text("T2S Spy")))
        d.findObject(By.text(s(R.string.later))).click(); d.wait(Until.findObject(By.desc(s(R.string.local_shell))), 5000).click()
        waitFor("оболочка") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }
        onMain { app.sessions.terminals.value.last().terminal.write("echo TOPSECRET\r") }
        // Без полного скрытия интерфейс службе виден, а текст терминала — нет, в том числе при выделении.
        fun quiet(what: String) { val t = spy("TREE") + spy("EVENTS"); assertTrue("$what: шпион видит интерфейс", t.any { "Local shell" in it }); assertTrue("$what: $t", t.none { "TOPSECRET" in it }) }
        quiet("обычный режим")
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("по умолчанию снимок запрещён: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }
        onMain { app.settings.update { it.copy(blockScreenshots = false) } }; Thread.sleep(1000)
        onMain { app.sessions.terminals.value.last().let { it.view!!.setContentDescription("TOPSECRET"); it.host!!.onScreenUpdated() } }; quiet("описание от TerminalView")
        onMain { app.settings.update { it.copy(speakTerminal = true) } }
        assertTrue("с озвучиванием текст отдаётся", spy("TREE").any { "TOPSECRET" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT", 5000).let { l -> assertTrue("без защиты снимок получается: $l", l.any { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }

        onMain { app.settings.update { it.copy(hideFromAccessibility = true) } }; Thread.sleep(1500)
        onMain { app.sessions.terminals.value.last().terminal.write("echo TOPSECRET2\r") }
        val tree = spy("TREE"); assertTrue("шпион должен работать", tree.isNotEmpty()); assertTrue("дерево: $tree", tree.all { it.removePrefix("TREE").isBlank() })
        val ev = spy("EVENTS"); assertTrue("события: $ev", ev.none { "SECRET" in it || "Ctrl" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("снимок: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }

        onMain { app.settings.update { it.copy(hideFromAccessibility = false) } }
        // Доверие запоминается: после «Не сейчас» перезапускаем экран, предупреждение возвращается один раз.
        fun restart() = app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        restart(); assertNotNull(d.wait(Until.findObject(By.text(s(R.string.a11y_trust))), 10_000)); d.findObject(By.text(s(R.string.a11y_trust))).click()
        waitFor("доверие сохранено") { app.settings.prefs.value.trustedServices.contains(service) }
        restart(); assertNotNull(d.wait(Until.findObject(By.desc(s(R.string.local_shell))), 10_000)); Thread.sleep(1000); assertNull(d.findObject(By.text(s(R.string.a11y_found))))
    }
}
