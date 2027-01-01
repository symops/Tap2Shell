package com.symo.tap2shell

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.core.content.getSystemService
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.SshConfig
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.io.IOException

/** Notifications, links, fonts, colour schemes, import of a configuration and the layout for wide screens. */
class FeaturesTest {
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val d = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()); private val pkg = app.packageName
    private fun s(id: Int, vararg a: Any) = app.getString(id, *a)
    private fun shell(c: String) = d.executeShellCommand(c)
    private fun find(by: BySelector, ms: Long = 15_000) = d.findFresh(by, ms)
    private val live get() = app.sessions.terminals.value.last()
    private fun screen() = onMain { live.terminal.emulator?.screen?.transcriptText.orEmpty() }
    private fun type(t: String) = onMain { live.terminal.write(t) }
    private val notes get() = app.getSystemService<NotificationManager>()!!.activeNotifications.filter { it.id >= 100 }.map { it.notification }
    private fun launch() = restartApp()

    @get:Rule val onFailure = Snapshot()
    @Before fun start() {
        Configurator.getInstance().waitForIdleTimeout = 300; grant(); d.wakeUp(); shell("wm dismiss-keyguard"); shell("cmd statusbar collapse")
        onMain { app.sessions.closeAll(); app.settings.setPin(null); app.settings.update { Prefs(hideFromAccessibility = false, topBar = true) }; app.lock.locked.value = false }
        app.getSystemService<NotificationManager>()!!.cancelAll(); app.deleteAll(); launch(); find(By.text("Tap2Shell"), 60_000)
    }
    private fun open() { d.openLocalShell(); waitFor("shell") { app.sessions.terminals.value.isNotEmpty() && live.host != null && live.state.value == State.CONNECTED && screen().contains("$") } }
    private fun away() { d.pressHome(); waitFor("the app is hidden") { !MainActivity.visible } }

    @Test fun programCallsFromBackground() {
        open(); type("printf '\\033]9;on screen\\007'; printf '\\a'; echo shown\r"); waitFor("output") { screen().contains("\nshown") }; Thread.sleep(1000); assertTrue("nothing while on the screen", notes.isEmpty())
        type("sleep 4; printf '\\033]777;notify;Claude;needs an answer\\007'\r"); away(); waitFor("notification", 20_000) { notes.isNotEmpty() }
        val n = notes.single(); assertEquals("Claude: needs an answer", n.extras.getCharSequence("android.text").toString()); assertNull("text on the lock screen", n.publicVersion.extras.getCharSequence("android.text"))
        n.contentIntent.send(); waitFor("the session is shown") { MainActivity.visible && live.host != null }; waitFor("the notification is removed") { notes.isEmpty() }
        onMain { app.settings.update { it.copy(notices = false) } }; type("sleep 3; printf '\\a'; echo rang\r"); away(); waitFor("bell", 20_000) { screen().contains("\nrang") }; Thread.sleep(1000); assertTrue("turned off", notes.isEmpty())
    }
    /** Closed and opened again at once: the old window may stop after the new one has started. */
    @Test fun newWindowIsNotTakenForHidden() {
        repeat(5) {
            app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
            Thread.sleep(3000); find(By.text("Tap2Shell"), 30_000); assertTrue("window $it is on the screen", MainActivity.visible)
        }
        open(); type("printf '\\a'; echo rang\r"); waitFor("bell") { screen().contains("\nrang") }; Thread.sleep(1000); assertTrue("nothing while on the screen", notes.isEmpty())
        away()
    }
    /** A server may send any number of messages of any length: one short notification, and the app keeps working. */
    @Test fun floodOfMessagesIsHarmless() {
        open(); type("sleep 4; x=\$(printf '%0900d' 7); i=0; while [ \$i -lt 3000 ]; do printf '\\033]9;%s\\007' \$x; i=\$((i+1)); done; echo flood-\$((40+2))\r"); Thread.sleep(300); away()
        waitFor("notification", 20_000) { notes.isNotEmpty() }; waitFor("the end of the output", 90_000) { screen().contains("flood-42") }
        assertEquals(1, notes.size); assertEquals(200, notes.single().extras.getCharSequence("android.text")!!.length); notes.single().contentIntent.send(); waitFor("the session is shown") { MainActivity.visible && live.host != null }
        type("echo alive-\$((50+1))\r"); waitFor("the shell answers") { screen().contains("alive-51") }
    }
    @Test fun tellsWhenFinished() {
        open(); find(By.textStartsWith(live.title)).click(); find(By.text(s(R.string.watch))).click(); waitFor("watched") { live.watched.value }
        Thread.sleep(7000); assertTrue("the user sees the prompt", live.watched.value && notes.isEmpty())
        type("sleep 14; echo ready\r"); Thread.sleep(300); away(); Thread.sleep(9000); assertTrue("too early", notes.isEmpty()); waitFor("notification", 25_000) { notes.isNotEmpty() }
        assertTrue(screen().contains("\nready")); assertFalse(live.watched.value)
    }
    @Test fun linksAreOpenedAfterConfirmation() {
        open(); val cols = onMain { live.terminal.emulator!!.mColumns }; val url = "https://example.com/" + "a".repeat(cols) + "/end?x=1"
        type("clear; echo '($url).'\r"); waitFor("output") { screen().contains("end?x=1).\n") }; Thread.sleep(500)
        fun tapOn(text: String) {
            val p = onMain { val h = live.host!!; val v = h.terminal; val at = IntArray(2).also(v::getLocationOnScreen); val e = live.terminal.emulator!!
                val row = (0 until e.mRows).last { e.screen.getSelectedText(0, it, e.mColumns, it).contains(text) }; val col = e.screen.getSelectedText(0, row, e.mColumns, row).indexOf(text)
                val m = v.mRenderer; intArrayOf((at[0] + (col + 1.5f) * m.fontWidth).toInt(), (at[1] + (row + 0.7f) * m.fontLineSpacing + (m.fontLineSpacing * 0.2f)).toInt()) }; d.click(p[0], p[1])
        }
        for (part in listOf("https", "end?x")) { tapOn(part)
            // On a busy emulator a tap may last long enough to select the text instead
            if (d.wait(Until.findObject(By.text(url)), 5000) == null && d.hasObject(By.text(app.getString(android.R.string.copy)))) { android.util.Log.w("T2S", "the tap became a long one"); d.pressBack(); Thread.sleep(1000); tapOn(part) }
            find(By.text(url)); find(By.text(s(R.string.cancel))).click(); d.wait(Until.gone(By.text(url)), 5000) }
        // A program breaks the line by itself and indents the rest. Where the address ends is a guess, so the part before the break is offered too
        val head = "https://example.com/" + "b".repeat(cols - 28) + "/"; val tail = "Tail/releases/v1"
        type("clear; echo '* $head'; echo '  $tail'\r"); waitFor("two lines") { screen().contains("\n  $tail\n") }; Thread.sleep(500)
        for (part in listOf("https", "releases")) { tapOn(part); find(By.text(head + tail)); find(By.text(head)); find(By.text(s(R.string.cancel))).click(); d.wait(Until.gone(By.text(head)), 5000) }
        type("clear; echo plain text\r"); waitFor("text") { screen().lines().any { it.trim() == "plain text" } }; Thread.sleep(500); tapOn("plain"); assertNull(d.wait(Until.findObject(By.text(s(R.string.open_link))), 1500))
    }
    @Test fun fontAndSchemes() {
        open(); val usual = onMain { live.terminal.emulator!!.mColumns }
        val mono = File("/system/fonts/").listFiles()!!.first { it.name.contains("Mono") && it.extension == "ttf" }
        assertThrows(IOException::class.java) { Fonts.install("x.ttf", ByteArray(5000) { 7 }) }; assertThrows(IOException::class.java) { Fonts.install("r.ttf", File("/system/fonts/Roboto-Regular.ttf").readBytes()) }; assertEquals("", app.settings.prefs.value.font)
        Fonts.install(mono.name, mono.readBytes()); waitFor("font is used") { onMain { live.host!!.tag } == mono.name }; assertNotEquals(android.graphics.Typeface.MONOSPACE, Fonts.typeface(mono.name)); assertTrue(onMain { live.terminal.emulator!!.mColumns } > usual / 2)
        onMain { Fonts.reset() }; waitFor("system font") { onMain { live.host!!.tag } == "" && onMain { live.terminal.emulator!!.mColumns } == usual }
        for ((name, t) in TerminalThemes.all) { assertTrue(name, t.third == null || t.third!!.split(' ').size == 16); onMain { app.settings.update { it.copy(terminalTheme = name) } }; waitFor(name) { onMain { live.terminal.emulator!!.mColors.mCurrentColors[257] } == TerminalThemes.background(name) } }
    }
    @Test fun configurationIsImported() {
        val f = File(app.cacheDir, "config"); f.writeText("Host web\n HostName 10.0.0.5\n User admin\n Port 2222\n IdentityFile ~/.ssh/id_web\n ProxyJump gate,root@10.9.9.9:23\n LocalForward 8080 localhost:80\nHost gate\n HostName gate.example.com\n User admin\nHost old\n User me\nHost loop\n ProxyJump loop\n")
        runBlocking { app.dao.save(Connection(name = "old", host = "old.example.com")); app.dao.save(Identity(name = "admin", username = "admin", password = Vault.seal("secret"))) }
        val all = SshConfig.parse(f.readText()); find(By.desc(s(R.string.settings))).click()
        val a = onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first() as MainActivity }; onMain { a.files.hosts.value = all }
        find(By.text(s(R.string.config_there))); find(By.text("loop")).click(); find(By.text("gate")).click(); find(By.text(s(R.string.ok))).click(); waitFor("saved") { runBlocking { app.dao.allConnections() }.size == 4 }
        runBlocking { val c = app.dao.allConnections().associateBy { it.name }; val web = c.getValue("web"); assertEquals(listOf("10.0.0.5", 2222), listOf(web.host, web.port)); val hop = app.dao.connection(web.viaId!!)!!; assertEquals("10.9.9.9", hop.host); assertEquals(23, hop.port); assertEquals("gate", app.dao.connection(hop.viaId!!)!!.name)
            assertEquals("admin · id_web", app.dao.identity(web.identityId!!)!!.name); assertNull("a password for another server", app.dao.identity(c.getValue("gate").identityId!!)!!.password); app.dao.allForwards().single().let { assertEquals(web.id, it.connectionId); assertEquals(listOf(ForwardMode.LOCAL, 8080, "localhost", 80), listOf(it.mode, it.localPort, it.host, it.remotePort)) }
            assertThrows(Exception::class.java) { runBlocking { ConfigImport.save(app.dao, all, setOf("loop")) } }; assertEquals("nothing is left of a failed import", 4, app.dao.allConnections().size) }
    }
    /** Asks the real GitHub: the format of its answer is what matters here. */
    @Test fun newVersionIsReported() {
        val sp = app.getSharedPreferences("updates", 0); sp.edit().clear().commit()
        try {
            fun online(f: suspend () -> String?): String? { repeat(3) { try { return runBlocking { f() } } catch (_: java.io.IOException) { Thread.sleep(10_000) } }; return runBlocking { f() } } // github.com may be out of reach for a moment
            val v = online { Updates.check() }; val found = sp.getString("found", null)!!; assertTrue(found, Regex("\\d+(\\.\\d+)+").matches(found)); assertEquals(if (Updates.newer(found, BuildConfig.VERSION_NAME)) found else null, v)
            sp.edit().clear().commit(); runBlocking { Updates.checkDaily() }; assertFalse("off by default", sp.contains("at"))
            onMain { app.settings.update { it.copy(updates = true) } }; runBlocking { Updates.checkDaily() }; val at = sp.getLong("at", 0); assertTrue(at > 0); runBlocking { Updates.checkDaily() }; assertEquals("once a day", at, sp.getLong("at", 0))
            onMain { Updates.available.value = "99.0" }; find(By.text(s(R.string.new_version, "99.0"))); find(By.desc(s(R.string.hide))).click(); assertTrue(d.wait(Until.gone(By.text(s(R.string.new_version, "99.0"))), 5000)); assertEquals("99.0", sp.getString("dismissed", null))
        } finally { sp.edit().clear().commit(); onMain { Updates.available.value = null } }
    }
    @Test fun wideScreenShowsListAndSession() {
        val size = shell("wm size"); val density = shell("wm density")
        try {
            shell("wm size 2000x1500"); shell("wm density 220"); Thread.sleep(2000); launch(); find(By.text(s(R.string.pick_connection)), 30_000); open()
            val list = find(By.text(s(R.string.connections))); val t = onMain { IntArray(2).also(live.host!!::getLocationOnScreen)[0] }; assertTrue("side by side", list.visibleBounds.right <= t && t > 300)
            find(By.desc(s(R.string.settings))).click(); find(By.text(s(R.string.security))); find(By.text(s(R.string.connections))); d.pressBack(); waitFor("back to the session") { live.host != null }; type("echo wide-ok\r"); waitFor("session is alive") { screen().contains("\nwide-ok") }
        } finally { shell("wm size " + (Regex("Override size: (\\S+)").find(size)?.groupValues?.get(1) ?: "reset")); shell("wm density " + (Regex("Override density: (\\S+)").find(density)?.groupValues?.get(1) ?: "reset")); Thread.sleep(2000) }
    }
}
