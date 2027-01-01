package com.symo.tap2shell

import android.app.UiAutomation
import android.content.Intent
import android.os.Build
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.Prefs
import org.junit.*
import org.junit.Assert.*

/** A real accessibility service against the protection of the app. */
class SpyTest {
    private lateinit var d: UiDevice
    private val service get() = "${inst.context.packageName}/com.symo.tap2shell.SpyService"
    private fun s(id: Int) = app.getString(id)
    /** What the spy has seen in the last [ms]. A bright question of the system over the app is not a picture of the app: close it and look again. */
    private fun spy(kind: String, ms: Long = 2800): List<String> {
        fun all() = shell("logcat -d -v raw -s T2SSPY:I").lines().filter { it.startsWith(kind) }
        fun question() = d.hasObject(By.pkg("com.android.systemui").textStartsWith("Allow wireless debugging"))
        repeat(4) {
            if (question()) { android.util.Log.w("T2S", "closing a question of the system"); runCatching { d.findObject(By.pkg("com.android.systemui").text("Cancel"))?.click() }; waitFor("the question is closed", 10_000) { !question() }; Thread.sleep(1500) }
            // The first new record may have started before the action under test, so drop it.
            val was = all().size; Thread.sleep(ms); waitFor("spy: $kind", 40_000) { all().size >= was + 3 }; val got = all().drop(was + 1); if (!question()) return got
        }
        throw AssertionError("the system keeps asking")
    }

    @Before fun start() {
        // Otherwise the test UiAutomation itself would turn off all services.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES; Configurator.getInstance().waitForIdleTimeout = 300
        inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES); d = UiDevice.getInstance(inst); grant()
        shell("settings delete secure enabled_accessibility_services")
        onMain { app.sessions.closeAll(); app.settings.setPin(null); app.settings.update { Prefs(terminalTheme = "light", hideFromAccessibility = false, topBar = true) }; app.lock.locked.value = false }
        restartApp()
        assertNotNull(d.wait(Until.findObject(By.desc(s(R.string.settings))), 15_000)); assertNull(d.findObject(By.text(s(R.string.a11y_found))))
        shell("settings put secure enabled_accessibility_services $service"); shell("settings put secure accessibility_enabled 1")
        // Android freezes the process of the test APK as a background one, and the spy silently stops watching.
        if (Build.VERSION.SDK_INT >= 34) { waitFor("spy process") { shell("pidof ${inst.context.packageName}").isNotBlank() }; shell("am unfreeze --sticky ${inst.context.packageName}") }
    }
    @After fun stop() { shell("settings delete secure enabled_accessibility_services") }

    /** Default settings: the service gets no text, no events and no picture. */
    @Test fun defaultsHideEverything() {
        onMain { app.settings.update { Prefs(terminalTheme = "light") } }; assertTrue(MainActivity.visible); Thread.sleep(1500)
        val tree = spy("TREE"); assertTrue("tree: $tree", tree.isNotEmpty() && tree.all { it.removePrefix("TREE").isBlank() })
        val ev = spy("EVENTS"); assertTrue("events: $ev", ev.isNotEmpty() && ev.none { "Tap2Shell" in it || "Search" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("screenshot: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }
    }

    /** With the content hidden the service is only mentioned, and "do not show again" does not make it trusted. */
    @Test fun hiddenModeOnlyMentions() {
        fun restart() = restartApp()
        onMain { ServiceWatch.told.clear(); app.settings.update { Prefs(terminalTheme = "light", topBar = true) } } // other tests may have shown it already
        waitFor("the note") { "T2S Spy" in ServiceWatch.note.orEmpty() }; Thread.sleep(700); val tree = spy("TREE"); assertTrue("the note is hidden from the service: $tree", tree.isNotEmpty() && tree.all { it.removePrefix("TREE").isBlank() })
        waitFor("the note goes away by itself", 30_000) { ServiceWatch.note == null }; restart(); Thread.sleep(4000); assertNull("once per start", ServiceWatch.note)
        onMain { app.settings.update { it.copy(knownServices = setOf(service), hideFromAccessibility = false) } }
        assertNotNull("the full warning must still appear", d.wait(Until.findObject(By.text(s(R.string.a11y_found))), 10_000)); assertTrue(app.settings.prefs.value.trustedServices.isEmpty())
    }
    /** A private key being pasted: nothing at all by default, and no readable text even without full hiding. */
    @Test fun pastedKeyIsNotExposed() {
        val pem = String(key("ed")).trim(); val lines = pem.lines(); assertTrue(lines.size > 3); val parts = lines.drop(1).dropLast(1).map { it.take(16) }
        d.wait(Until.findObject(By.text(s(R.string.later))), 10_000)?.click()
        fun click(by: BySelector) = d.findFresh(by, 15_000).click()
        click(By.text(s(R.string.identities))); click(By.desc(s(R.string.add))); click(By.text(s(R.string.paste))); click(By.pkg(app.packageName).clazz("android.widget.EditText").hasDescendant(By.textStartsWith("-----")))
        onMain { copyText("key", pem, true) }; fun paste() { d.pressKeyCode(android.view.KeyEvent.KEYCODE_A, android.view.KeyEvent.META_CTRL_ON); d.pressKeyCode(android.view.KeyEvent.KEYCODE_V, android.view.KeyEvent.META_CTRL_ON) }
        fun seen() = shell("logcat -d -v raw -s T2SSPY:I").lines().size
        var from = seen(); paste(); val open = spy("TREE") + spy("EVENTS"); val all = shell("logcat -d -v raw -s T2SSPY:I").lines().drop(from)
        assertTrue("the spy should see the dialog: $open", all.any { "\u2022\u2022\u2022" in it }); assertTrue("the key is readable", all.none { l -> parts.any { it in l } })
        // The defaults, while the same dialog is open
        onMain { app.settings.update { Prefs(terminalTheme = "light") } }; Thread.sleep(1500); from = seen(); paste()
        val tree = spy("TREE"); assertTrue("tree: $tree", tree.isNotEmpty() && tree.all { it.removePrefix("TREE").isBlank() }); val ev = spy("EVENTS"); assertTrue("events: $ev", ev.isNotEmpty() && ev.none { "\u2022" in it || "BEGIN" in it })
        assertTrue("the key is readable", shell("logcat -d -v raw -s T2SSPY:I").lines().drop(from).none { l -> parts.any { it in l } })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("screenshot: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }
    }
    @Test fun warnsHidesAndTrusts() {
        assertNotNull("no warning", d.wait(Until.findObject(By.text(s(R.string.a11y_found))), 10_000)); assertNotNull(d.findObject(By.text("T2S Spy")))
        d.findObject(By.text(s(R.string.later))).click(); d.openLocalShell()
        waitFor("shell") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }
        onMain { app.sessions.terminals.value.last().terminal.write("echo TOPSECRET\r") }
        // Without full hiding the service sees the interface but not the terminal text, including during selection.
        fun quiet(what: String) { val t = spy("TREE") + spy("EVENTS"); assertTrue("$what: the spy should see the interface", t.any { "Local shell" in it }); assertTrue("$what: $t", t.none { "TOPSECRET" in it }) }
        quiet("normal mode")
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("screenshots must be blocked by default: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }
        onMain { app.settings.update { it.copy(blockScreenshots = false) } }; Thread.sleep(1000)
        onMain { app.sessions.terminals.value.last().let { it.view!!.setContentDescription("TOPSECRET"); it.host!!.onScreenUpdated() } }; quiet("description set by TerminalView")
        onMain { app.settings.update { it.copy(speakTerminal = true) } }
        assertTrue("text must be exposed when read aloud", spy("TREE").any { "TOPSECRET" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT", 5000).let { l -> assertTrue("a screenshot must work without protection: $l", l.any { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }

        onMain { app.settings.update { it.copy(hideFromAccessibility = true) } }; Thread.sleep(1500)
        onMain { app.sessions.terminals.value.last().terminal.write("echo TOPSECRET2\r") }
        val tree = spy("TREE"); assertTrue("the spy must be running", tree.isNotEmpty()); assertTrue("tree: $tree", tree.all { it.removePrefix("TREE").isBlank() })
        val ev = spy("EVENTS"); assertTrue("events: $ev", ev.none { "SECRET" in it || "Ctrl" in it })
        if (Build.VERSION.SDK_INT >= 30) spy("SHOT").let { l -> assertTrue("screenshot: $l", l.isNotEmpty() && l.none { it.startsWith("SHOT lit=") && it != "SHOT lit=0" }) }

        onMain { app.settings.update { it.copy(hideFromAccessibility = false) } }
        // Trust is remembered: after "Not now" restart the screen, and the warning comes back once.
        fun restart() = restartApp()
        restart(); assertNotNull(d.wait(Until.findObject(By.text(s(R.string.a11y_trust))), 10_000)); d.findObject(By.text(s(R.string.a11y_trust))).click()
        waitFor("trust saved") { app.settings.prefs.value.trustedServices.contains(service) }
        restart(); assertNotNull(d.wait(Until.findObject(By.desc(s(R.string.settings))), 10_000)); Thread.sleep(1000); assertNull(d.findObject(By.text(s(R.string.a11y_found))))
    }
}
