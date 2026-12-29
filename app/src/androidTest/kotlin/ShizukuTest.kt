package com.symo.tap2shell

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Needs Shizuku on the device (testbed/shizuku.sh start), otherwise it is skipped. */
@RunWith(AndroidJUnit4::class)
class ShizukuTest {
    private val d = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun s(id: Int) = app.getString(id)
    private fun find(by: BySelector, ms: Long = 15_000): UiObject2 = d.wait(Until.findObject(by), ms) ?: throw AssertionError("not on screen: $by")
    private fun screen(l: LiveSession) = onMain { l.terminal.emulator?.screen?.transcriptText.orEmpty() }
    private fun type(l: LiveSession, t: String) = onMain { l.terminal.write(t) }
    private fun privileged() = shell("ps -A -o UID,NAME").lines().filter { "${app.packageName}:shell" in it }

    @get:Rule val onFailure = Snapshot { onMain { app.sessions.closeAll() }; app.deleteAll() } // other tests look for their own local shell
    @Before fun start() {
        Assume.assumeTrue("Shizuku is not installed", shell("pm path moe.shizuku.privileged.api").isNotBlank())
        // Restarted by Android, the Shizuku app has no link to its server until it is opened. It must not stay in Recents, which another test looks at
        shell("am start -f 0x10800000 -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity"); Thread.sleep(3000); d.pressHome()
        grant(); d.wakeUp(); shell("wm dismiss-keyguard"); shell("cmd statusbar collapse")
        onMain { app.sessions.closeAll(); app.settings.update { Prefs(hideFromAccessibility = false, blockScreenshots = false, hideRecents = false, terminalTheme = "light", topBar = true) } }; app.deleteAll()
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); find(By.text("Tap2Shell"), 60_000)
    }
    private fun open(): LiveSession {
        val before = app.sessions.terminals.value.map { it.id }.toSet(); find(By.textContains(" · ADB")); Thread.sleep(700)
        // The list also shows open sessions, above the saved connections
        d.findObjects(By.textContains(" · ADB")).maxBy { it.visibleBounds.top }.click(); waitFor("session") { app.sessions.terminals.value.any { it.id !in before } }; // a finished session gives way to the new one
        val l = app.sessions.terminals.value.last()
        // The first time Shizuku asks the user
        val allow = By.pkg("moe.shizuku.privileged.api").clickable(true).text(java.util.regex.Pattern.compile("(?i)allow all the time")); val end = System.currentTimeMillis() + 40_000
        while (l.state.value == State.CONNECTING && System.currentTimeMillis() < end) { d.findObject(allow)?.click(); Thread.sleep(300) }
        return l
    }
    private fun home() { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); find(By.desc(s(R.string.settings)), 30_000) }
    private fun up() = shell("pidof shizuku_server").isNotBlank()

    @Test fun adbShell() {
        Assume.assumeTrue("Shizuku is not running", up())
        // Created by hand, with the switch in the editor
        find(By.desc(s(R.string.add))).click(); find(By.text("SSH")).click(); find(By.text(s(R.string.local_shell))).click(); find(By.text(s(R.string.adb_shell))); d.findObjects(By.checkable(true)).minBy { it.visibleBounds.top }.click(); Thread.sleep(500); find(By.desc(s(R.string.save))).click()
        waitFor("saved") { runBlocking { app.dao.allConnections() }.any { it.adb && it.type == Protocol.LOCAL } }
        val a = open(); waitFor("shell", 20_000) { a.state.value == State.CONNECTED && screen(a).isNotBlank() }
        type(a, "echo uid=$(id -u) tty=$(tty) term=\$TERM; settings get global device_name >/dev/null && echo may-$((40 + 2)); stty size\r")
        waitFor("adb permissions") { screen(a).contains("uid=2000 tty=/dev/pts/") && screen(a).contains("may-42") && screen(a).contains("term=xterm-256color") }
        val (r, c) = onMain { a.terminal.emulator!!.mRows to a.terminal.emulator!!.mColumns }; if (shell("which stty").isNotBlank()) waitFor("size") { screen(a).contains("$r $c") }; assertTrue("${privileged()}", privileged().size == 1 && privileged()[0].trim().startsWith("2000"))
        // Ctrl+C reaches the program, a second shell shares the process, a big output arrives whole
        type(a, "sleep 100\r"); Thread.sleep(700); type(a, "\u0003"); type(a, "echo after-$((50 + 1))\r"); waitFor("interrupted") { screen(a).contains("after-51") }
        home(); val b = open(); waitFor("second") { b.state.value == State.CONNECTED && screen(b).isNotBlank() }; assertNotSame(a, b); assertEquals(1, privileged().size)
        type(b, "seq 1 20000; echo end-$((60 + 1))\r"); waitFor("output", 40_000) { screen(b).contains("end-61") }; assertTrue(screen(b).contains("\n19999\n20000\n"))
        val path = "/sdcard/Android/data/${app.packageName}/files/attachments"; val p = b.transport.attachments!!.put("note.txt", "attached-text".byteInputStream(), 13) { true }!!; assertTrue("$p, $path", p.contains("attachments")); type(b, "cat $p\r"); waitFor("adb reads the attachment") { screen(b).contains("attached-text") }; java.io.File(p).delete()
        Thread.sleep(3000); type(b, "exit 7\r"); waitFor("closed") { b.state.value == State.CLOSED }; assertTrue(screen(b), screen(b).contains(app.getString(R.string.session_exit, 7))); assertEquals("the other shell lives", State.CONNECTED, a.state.value)
        onMain { app.sessions.close(a) }; waitFor("the privileged process ends with the last shell", 20_000) { privileged().isEmpty() }
        // And starts again
        home(); val e = open(); waitFor("again", 25_000) { e.state.value == State.CONNECTED && screen(e).isNotBlank() }; type(e, "echo again-$((70 + 1))\r"); waitFor("works again") { screen(e).contains("again-71") }
    }
    /** Runs last by name: afterwards Shizuku has to be started again. */
    @Test fun zStoppedShizukuIsExplained() {
        Assume.assumeTrue("Shizuku is not running", up()); runBlocking { app.dao.save(Connection(name = "adb", type = Protocol.LOCAL, host = Connection.ADB, port = 0)) }; home()
        val a = open(); waitFor("shell", 25_000) { a.state.value == State.CONNECTED && screen(a).isNotBlank() }
        shell("kill " + shell("pidof shizuku_server").trim()); waitFor("server gone") { !up() }
        onMain { app.sessions.close(a) }; home()
        val b = open(); waitFor("refused") { b.state.value == State.CLOSED }; waitFor("explained") { screen(b).replace("\n", "").contains(s(R.string.shizuku_off).take(24)) }
    }
}
