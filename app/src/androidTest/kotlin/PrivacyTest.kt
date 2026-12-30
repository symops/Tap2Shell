package com.symo.tap2shell

import android.content.*
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** What is typed, copied and pasted must not stay in the keyboard, the clipboard preview or on the screen. */
@RunWith(AndroidJUnit4::class)
class PrivacyTest {
    private val d = UiDevice.getInstance(inst)
    private fun s(id: Int) = app.getString(id)
    private fun find(by: BySelector, ms: Long = 15_000): UiObject2 = d.findFresh(by, ms)
    private val pem get() = String(key("ed")).trim()
    @get:Rule val onFailure = Snapshot { onMain { app.sessions.closeAll() }; app.deleteAll() }

    @Before fun start() {
        grant(); d.wakeUp(); shell("wm dismiss-keyguard"); shell("cmd statusbar collapse")
        onMain { app.sessions.closeAll(); app.settings.update { Prefs(hideFromAccessibility = false, blockScreenshots = false, topBar = true) } }; app.deleteAll()
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); find(By.text("Tap2Shell"), 60_000)
    }

    /** What the system knows about the field being edited: input type to options. */
    private fun editor(): Pair<Int, Int>? = Regex("inputType=0x([0-9a-f]+) imeOptions=0x([0-9a-f]+)[\\s\\S]{0,900}?packageName=(\\S+)").findAll(shell("dumpsys input_method"))
        .firstOrNull { it.groupValues[3].startsWith(app.packageName) }?.let { it.groupValues[1].toLong(16).toInt() to it.groupValues[2].toLong(16).toInt() }
    private fun private(what: String, type: (Int) -> Boolean) {
        val end = System.currentTimeMillis() + 10_000; var e = editor()
        while ((e == null || !type(e.first)) && System.currentTimeMillis() < end) { Thread.sleep(200); e = editor() }
        assertNotNull("$what: no field", e); assertTrue("$what: type ${e!!.first.toString(16)}", type(e.first)); assertTrue("$what: options ${e.second.toString(16)}", e.second and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
    }
    private fun variation(t: Int) = t and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
    private val password = { t: Int -> variation(t) == InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
    private val plain = { t: Int -> variation(t) == InputType.TYPE_CLASS_TEXT }

    /** A dialog is a window of its own: it must follow the switch even while it is open, every time. */
    @Test fun openDialogFollowsTheSwitch() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        find(By.text(app.getString(R.string.identities))).click(); Thread.sleep(1000); find(By.desc(app.getString(R.string.add))).click(); find(By.text(app.getString(R.string.paste))).click(); find(By.textStartsWith("-----"))
        fun secure() = onMain { android.view.inspector.WindowInspector.getGlobalWindowViews().map { (it.layoutParams as android.view.WindowManager.LayoutParams).flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 } }
        // At once, without waiting for the dialog to be redrawn
        val a = onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single() }
        fun now(on: Boolean) = onMain { ScreenGuard.apply(a, app.settings.prefs.value.copy(blockScreenshots = on), false); android.view.inspector.WindowInspector.getGlobalWindowViews().map { (it.layoutParams as android.view.WindowManager.LayoutParams).flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 } }
        assertTrue("two windows", now(true).let { it.size >= 2 && it.all { x -> x } }); assertTrue(now(false).none { it })
        var missed = 0
        repeat(40) { i -> for (on in listOf(true, false)) { onMain { app.settings.update { it.copy(blockScreenshots = on) } }; Thread.sleep(250); val w = secure(); assertTrue("windows: $w", w.size >= 2); if (w.any { it != on }) { missed++; android.util.Log.w("T2S", "attempt $i, on=$on: $w") } } }
        assertEquals("the dialog did not follow", 0, missed)
    }
    @Test fun keyboardDoesNotLearn() {
        find(By.clazz("android.widget.EditText")).click(); private("quick connection") { variation(it) == InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }; d.pressBack()
        runBlocking { app.dao.save(Connection(name = "sh", type = Protocol.LOCAL, port = 0)) }; find(By.text("sh")).click(); waitFor("shell") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }
        find(By.pkg(app.packageName).desc(s(R.string.keyboard))).click(); val v = app.sessions.terminals.value.last().view!!
        val direct = EditorInfo().also { onMain { v.onCreateInputConnection(it) } }; assertTrue(direct.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        private("terminal") { it == direct.inputType }
        find(By.desc(s(R.string.search))).click(); private("search") { plain(it) && it != direct.inputType }; find(By.desc(s(R.string.cancel))).click(); find(By.desc(s(R.string.back))).click()
        // An editor screen and a dialog, which is a window of its own
        find(By.text(s(R.string.identities))).click(); find(By.desc(s(R.string.add))).click(); find(By.clazz("android.widget.EditText").hasDescendant(By.text(s(R.string.password)))).click(); private("password", password)
        find(By.clazz("android.widget.EditText").hasDescendant(By.text(s(R.string.name)))).click(); private("name", plain); d.pressBack(); Thread.sleep(700)
        find(By.text(s(R.string.paste))).click(); find(By.pkg(app.packageName).clazz("android.widget.EditText").hasDescendant(By.textStartsWith("-----"))).click(); private("private key") { password(it) && it and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 }
    }

    /** Android 13 and later shows what was copied; a terminal may contain a password. */
    @Test fun copiedTerminalTextIsSensitive() {
        runBlocking { app.dao.save(Connection(name = "sh", type = Protocol.LOCAL, port = 0)) }; find(By.text("sh")).click(); waitFor("shell") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }; val l = app.sessions.terminals.value.last()
        fun clip() = onMain { app.getSystemService(ClipboardManager::class.java).primaryClip }
        fun sensitive() = clip()!!.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
        onMain { l.onCopyTextToClipboard(l.terminal, "secret-1") }; assertEquals("secret-1", clip()!!.getItemAt(0).text.toString()); assertTrue(sensitive())
        onMain { l.terminal.write("printf '\\033]52;c;c2VjcmV0LTI=\\007'\r") }; waitFor("OSC 52") { clip()?.getItemAt(0)?.text?.toString() == "secret-2" }; assertTrue(sensitive())
        onMain { app.copy("public") }; assertFalse("an ordinary copy stays visible", sensitive())
    }

    /** The key is hidden while it is pasted, and its line breaks survive. */
    @Test fun pastedKeyIsHidden() {
        assertTrue(pem.lines().size > 3); val part = pem.lines()[1].take(24)
        find(By.text(s(R.string.identities))).click(); find(By.desc(s(R.string.add))).click(); find(By.text(s(R.string.paste))).click()
        onMain { copyText("key", pem, true) }; val box = By.pkg(app.packageName).clazz("android.widget.EditText").hasDescendant(By.textStartsWith("-----")); find(box).click(); d.pressKeyCode(android.view.KeyEvent.KEYCODE_V, android.view.KeyEvent.META_CTRL_ON)
        waitFor("pasted") { find(box).text.orEmpty().length >= pem.length }; val x = java.io.ByteArrayOutputStream().also { d.dumpWindowHierarchy(it) }.toString(); assertFalse("the key can be read on the screen", part in x || part in find(box).text)
        d.pressBack(); find(By.text(s(R.string.ok))).click(); find(By.textStartsWith("SHA256:")); find(By.textStartsWith("ssh-ed25519 "))
    }
}
