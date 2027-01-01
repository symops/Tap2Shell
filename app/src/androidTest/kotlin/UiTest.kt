package com.symo.tap2shell

import android.content.Intent
import android.graphics.Color
import android.util.Log
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.test.uiautomator.*
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.Credentials
import com.symo.tap2shell.transport.Endpoint
import com.symo.tap2shell.transport.IpFamily
import com.symo.tap2shell.transport.Protocol
import com.symo.tap2shell.transport.ssh.SshLink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class UiTest {
    private val d = UiDevice.getInstance(inst); private val pkg get() = app.packageName
    private fun s(id: Int) = app.getString(id)
    private fun find(by: BySelector, ms: Long = 15_000): UiObject2 = d.findFresh(by, ms)
    private fun tap(id: Int) = steadily { runCatching { find(By.text(s(id)), 1500) }.getOrElse { find(By.desc(s(id))) }.click() }
    /** Each Android version uses its own server, because some tests kill all connections there. */
    private val mine = servers[(servers.size - if (android.os.Build.VERSION.SDK_INT >= 30) 1 else 2).coerceAtLeast(0)]
    private val live get() = app.sessions.terminals.value.last()
    private fun screen(l: LiveSession = live) = onMain { l.terminal.emulator?.screen?.transcriptText.orEmpty() }
    private fun type(t: String) = onMain { live.terminal.write(t) }
    private fun bounds() = onMain { android.graphics.Rect().also { r -> val p = IntArray(2); live.host!!.getLocationOnScreen(p); r.set(p[0], p[1], p[0] + live.host!!.width, p[1] + live.host!!.height) } }
    private fun imeShown() = onMain { androidx.core.view.ViewCompat.getRootWindowInsets(live.host!!)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true }

    @get:Rule val onFailure = Snapshot()
    private fun field(id: Int, v: String) = steadily { find(By.clazz("android.widget.EditText").hasDescendant(By.text(s(id)))).text = v }
    /** Precisely timed touches: UiDevice waits for the idle state between gestures. */
    private fun touch(x: Int, y1: Int, y2: Int, steps: Int) {
        val t0 = android.os.SystemClock.uptimeMillis()
        fun ev(a: Int, y: Float) = android.view.MotionEvent.obtain(t0, android.os.SystemClock.uptimeMillis(), a, x.toFloat(), y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }.let { ui.injectInputEvent(it, false); it.recycle() }
        ev(0, y1.toFloat()); for (i in 1..steps) { Thread.sleep(8); ev(2, y1 + (y2 - y1) * i / steps.toFloat()) }; Thread.sleep(8); ev(1, y2.toFloat())
    }
    @Before fun start() {
        Configurator.getInstance().waitForIdleTimeout = 300; Configurator.getInstance().uiAutomationFlags = android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        grant(); d.wakeUp(); shell("wm dismiss-keyguard"); shell("cmd statusbar collapse")
        onMain { app.sessions.closeAll(); app.settings.setPin(null); if (android.os.Build.VERSION.SDK_INT >= 33) app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.getEmptyLocaleList(); app.settings.update { Prefs(hideFromAccessibility = false, topBar = true) }; app.lock.locked.value = false; MainActivity.pending.value = null }
        app.deleteAll()
        restartApp(); closeSystemQuestion(); assertNotNull("the app did not appear", d.wait(Until.findObject(By.pkg(pkg)), 60_000))
        find(By.text("Tap2Shell"))
    }
    /** After the airplane mode test Shizuku turns wireless debugging on, and Android 17 asks about it over the app. */
    private fun closeSystemQuestion() = repeat(3) { if (d.wait(Until.hasObject(By.pkg("com.android.systemui").textStartsWith("Allow wireless debugging")), 700) == true) { try { d.findObject(By.pkg("com.android.systemui").text("Cancel"))?.click() } catch (_: androidx.test.uiautomator.StaleObjectException) {}; Thread.sleep(700) } }
    private fun openLocal() { d.openLocalShell(); waitFor("shell") { app.sessions.terminals.value.isNotEmpty() && live.host != null && live.state.value == State.CONNECTED && screen().contains("$") } }

    /** What is typed in a connection survives a detour to a new identity and the loss of the screen. */
    @Test fun unsavedConnectionIsNotLost() {
        fun typed(w: String) { for (t in listOf("draft", "draft.example", "2022")) assertNotNull("$w: $t is lost", d.wait(Until.findObject(By.clazz("android.widget.EditText").text(t)), 10_000)) }
        find(By.desc(s(R.string.add))).click(); field(R.string.name, "draft"); field(R.string.address, "draft.example"); field(R.string.port, "2022")
        if (keyboardOpen()) d.pressBack(); find(By.text(s(R.string.ask_every_time))).click(); find(By.text(s(R.string.new_item))).click()
        find(By.text(s(R.string.private_key))); d.wait(Until.gone(By.text(s(R.string.address))), 5000); field(R.string.name, "fresh"); field(R.string.username, USER); find(By.desc(s(R.string.save))).click(); find(By.text(s(R.string.connection))); typed("after a new identity")
        onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate() }; Thread.sleep(3000); typed("after the loss of the screen")
        find(By.text(s(R.string.ask_every_time))).click(); find(By.text("fresh")).click(); find(By.desc(s(R.string.save))).click(); find(By.text("draft"))
        val (c, i) = runBlocking { app.dao.allConnections().single() to app.dao.allIdentities().single() }; assertEquals(listOf("draft", "draft.example", 2022, i.id), listOf(c.name, c.host, c.port, c.identityId))
        // An existing connection is loaded once and then keeps the changes
        steadily { find(By.desc(s(R.string.more))).click() }; steadily { find(By.text(s(R.string.edit))).click() }; typed("existing"); field(R.string.name, "changed"); onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single().recreate() }; Thread.sleep(3000)
        find(By.clazz("android.widget.EditText").text("changed")); find(By.desc(s(R.string.save))).click(); find(By.text("changed")); assertEquals(1, runBlocking { app.dao.allConnections() }.size)
    }

    private val activity get() = onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single() }
    private fun loseScreen() { val a = activity; onMain { a.recreate() }; Thread.sleep(3000) }
    private fun lockAndUnlock(meanwhile: () -> Unit = {}) {
        d.pressHome(); waitFor("locked") { app.lock.locked.value }; app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        find(By.text(s(R.string.unlock))); meanwhile(); field(R.string.pin, "1234"); pressUnlock(); Thread.sleep(1000)
    }
    private fun typedIs(w: String, vararg v: String) { for (t in v) assertNotNull("$w: $t is lost", d.wait(Until.findObject(By.clazz("android.widget.EditText").text(t)), 8000)) }

    /** Going to a password manager locks the app: the form, its secrets and an open terminal must be there after unlocking. */
    @Test fun nothingIsLostBehindTheLock() {
        onMain { app.settings.setPin("1234"); app.settings.update { it.copy(lock = true, lockAfterSec = 0) } }
        d.openTab(R.string.identities); Thread.sleep(1000); find(By.desc(s(R.string.add))).click(); field(R.string.name, "guarded"); field(R.string.username, "guard"); field(R.string.password, "s3cret-word")
        if (keyboardOpen()) d.pressBack(); tap(R.string.generate); find(By.textStartsWith("ED25519")).click(); val print = find(By.textStartsWith("SHA256:")).text
        // The state leaves the process, so secrets must be encrypted in it
        val a = activity; val raw = onMain { android.os.Bundle().let { b -> inst.callActivityOnSaveInstanceState(a, b); android.os.Parcel.obtain().run { writeBundle(b); marshall().also { recycle() } } } }
        for (c in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) { val t = String(raw, Charsets.ISO_8859_1); val has = { x: String -> t.contains(String(x.toByteArray(c), Charsets.ISO_8859_1)) }; assertFalse("the password is in the saved state", has("s3cret-word")); assertFalse("the key is in the saved state", has("PRIVATE KEY")) }
        lockAndUnlock(); typedIs("after the lock", "guarded", "guard"); assertEquals(print, find(By.textStartsWith("SHA256:")).text)
        loseScreen(); assertFalse("locked again for no reason", app.lock.locked.value); typedIs("after the loss of the screen", "guarded", "guard")
        lockAndUnlock { loseScreen() }; typedIs("after both", "guarded", "guard"); find(By.desc(s(R.string.save))).click(); find(By.text("guarded"))
        val i = runBlocking { app.dao.allIdentities() }.single(); assertEquals(listOf("guard", "s3cret-word", print), listOf(i.username, Vault.openText(i.password), i.fingerprint)); assertTrue("the key", String(Vault.open(i.privateKey!!)).contains("PRIVATE KEY"))
        runBlocking { app.dao.save(Connection(name = "sh", type = Protocol.LOCAL, port = 0)) }; find(By.text(s(R.string.connections))).click(); find(By.text("sh")).click(); waitFor("shell") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }; find(By.desc(s(R.string.keyboard)))
        lockAndUnlock(); assertNotNull("the terminal is left", d.wait(Until.findObject(By.desc(s(R.string.keyboard))), 8000)); assertEquals(1, app.sessions.terminals.value.size)
    }

    /** The app locks as soon as the system file picker opens, and when the user leaves during a long transfer. Neither may break the transfer. */
    @Test fun filesAreTransferredBehindTheLock() {
        // The emulator itself may lose its Wi-Fi, and that does break a transfer off: once more, but only then
        val began = app.network.changes
        try { transferBehindTheLock() } catch (e: AssertionError) { if (app.network.changes == began) throw e; android.util.Log.w("T2S", "the network was lost, once more", e); start(); transferBehindTheLock() }
    }
    private fun transferBehindTheLock() {
        val tag = "t2s-${android.os.Build.VERSION.SDK_INT}-lock"; val home = "/home/$USER/$tag"; val l = SshLink(Endpoint(HOST, mine.base, Credentials(USER, PASS)), Answers().env); l.connect()
        l.exec("rm -rf $home; mkdir $home; head -c 300000 /dev/urandom > $home/$tag-small; head -c 60000000 /dev/urandom > $home/$tag-big; cat $home/$tag-big $home/$tag-big $home/$tag-big $home/$tag-big > $home/x; mv $home/x $home/$tag-big", 60_000)
        fun local(n: String) = "/sdcard/Download/$n"
        fun sum(n: String) = shell("md5sum ${local(n)}").take(32)
        fun size(n: String) = shell("stat -c %s ${local(n)}").trim().toLongOrNull() ?: 0L
        fun remote(n: String) = l.exec("md5sum $home/$n", 60_000).take(32)
        fun unlock() { find(By.text(s(R.string.unlock)), 30_000); field(R.string.pin, "1234"); pressUnlock() }
        try {
            shell("rm -f ${local("$tag-small")} ${local("$tag-big")}"); runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = i)) }
            find(By.text("bench")); find(By.desc(s(R.string.more))).click(); find(By.text(s(R.string.files))).click(); find(By.text(s(R.string.trust)), 20_000).click(); find(By.text("/home/$USER"), 30_000); find(By.text(tag)).click(); find(By.text(home))
            onMain { app.settings.setPin("1234"); app.settings.update { it.copy(lock = true, lockAfterSec = 0) } }
            find(By.text("$tag-small")).click(); saveInPicker(); unlock(); waitFor("the small file", 30_000) { size("$tag-small") == 300_000L }; assertEquals(remote("$tag-small"), sum("$tag-small")); find(By.text(home), 20_000)
            steadily { find(By.text("$tag-big")).click() }; saveInPicker(); unlock(); waitFor("the transfer goes", 30_000) { size("$tag-big") > 0 }; d.pressHome(); waitFor("locked") { app.lock.locked.value }
            val then = size("$tag-big"); assertTrue("the file is too small for this test: $then", then < 240_000_000L); app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); find(By.text(s(R.string.unlock)), 30_000)
            waitFor("the big file arrives behind the lock", 240_000) { size("$tag-big") == 240_000_000L }; unlock(); find(By.text(home), 20_000); assertEquals(remote("$tag-big"), sum("$tag-big")); assertEquals("one connection", 1, app.sessions.files.value.size)
            waitFor("ready", 20_000) { !d.hasObject(By.clazz("android.widget.ProgressBar")) }; find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings))); waitFor("closed") { app.sessions.files.value.isEmpty() }
        } finally { shell("rm -f ${local("$tag-small")} ${local("$tag-big")}"); runCatching { l.exec("rm -rf $home", 20_000) }; l.close() }
    }

    /** The button is enabled a moment after the PIN is typed, and a tap before that does nothing. The check of the PIN takes seconds here, with the button disabled. A lost tap is written to taps.txt. */
    private fun pressUnlock() {
        val ready = By.enabled(true).clickable(true).hasDescendant(By.text(s(R.string.unlock))); fun open() = !app.lock.locked.value
        repeat(3) { n ->
            assertTrue("the button is not enabled", d.wait(Until.hasObject(ready), 10_000) || open()); if (!open()) tap(R.string.unlock); val from = System.currentTimeMillis(); fun past(ms: Long) = System.currentTimeMillis() - from > ms
            while (!open() && !past(60_000) && !(past(3000) && d.hasObject(ready))) Thread.sleep(50)
            if (open()) return
            java.io.File(app.getExternalFilesDir(null), "taps.txt").appendText("${java.time.LocalTime.now()} attempt $n, unlock: nothing happened, enabled: ${d.hasObject(ready)}, focus: ${shell("dumpsys window").lines().filter { "mCurrentFocus" in it }.joinToString { it.trim() }}\n")
        }
        throw AssertionError("not unlocked")
    }

    /** Every system picker leaves the app, so it locks at once. What was picked must still arrive after unlocking. */
    @Test fun pickersWorkBehindTheLock() {
        val tag = "lock${android.os.Build.VERSION.SDK_INT}"; val docs = java.util.regex.Pattern.compile(".*documentsui"); val own = app.getExternalFilesDir(null)
        fun put(n: String, b: ByteArray) { java.io.File(own, n).writeBytes(b); shell("cp $own/$n /sdcard/Download/$n") }
        fun unlock() { find(By.text(s(R.string.unlock)), 30_000); field(R.string.pin, "1234"); pressUnlock() }
        fun pick(n: String) { find(By.pkg(docs).text(n), 20_000).click(); unlock() }
        fun scrollTo(id: Int) { repeat(15) { if (!d.hasObject(By.text(s(id)))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }; find(By.text(s(id)), 20_000).click() }
        shell("find /sdcard/Download -name tap2shell-*.t2s -delete"); put("$tag.txt", "from $tag".toByteArray()); put("$tag.key", key("ed"))
        try {
            // A file into the terminal
            openSsh(); type("rm -f ~/.tap2shell/$tag*; clear; echo ready-$((1 + 1))\r"); waitFor("clean") { screen().contains("ready-2") }
            onMain { app.settings.setPin("1234"); app.settings.update { it.copy(lock = true, lockAfterSec = 0) } }
            // The emulator itself may lose its Wi-Fi; the app reconnects, but the command line is gone
            fun attach() { type("cat "); find(By.desc(s(R.string.attach))).click(); pick("$tag.txt"); waitFor("path typed", 30_000) { screen().replace("\n", "").contains("/home/$USER/.tap2shell/$tag") }; Thread.sleep(300); type("\r"); waitFor("contents") { screen().contains("from $tag") } }
            val losses = { app.logs.lines(app.logs.key(live.connection!!)).value.count { "connection lost" in it } }; val before = losses()
            try { attach() } catch (e: AssertionError) { if (losses() == before) throw e; android.util.Log.w("T2S", "the network was lost, once more"); waitFor("connected again", 60_000) { live.state.value == State.CONNECTED }; Thread.sleep(2000); attach() }
            type("rm -f ~/.tap2shell/$tag*\r"); Thread.sleep(500); onMain { app.sessions.closeAll() }; runBlocking { app.dao.unlinkConnections(); app.dao.clearConnections(); app.dao.clearIdentities() }; restartApp(); unlock(); /* the old window locks the app when it goes */ find(By.desc(s(R.string.settings)))
            // A key for an identity that is being filled in
            d.openTab(R.string.identities); Thread.sleep(1000); find(By.desc(s(R.string.add))).click(); field(R.string.name, "filed"); field(R.string.username, USER); if (keyboardOpen()) d.pressBack()
            tap(R.string.from_file); pick("$tag.key"); find(By.textStartsWith("SHA256:"), 20_000); typedIs("the identity", "filed", USER); find(By.desc(s(R.string.save))).click(); find(By.text("filed")); assertNotNull(runBlocking { app.dao.allIdentities() }.single().privateKey)
            // A backup and back
            find(By.desc(s(R.string.settings))).click(); scrollTo(R.string.export_file); field(R.string.backup_password, "12345678"); field(R.string.repeat_password, "12345678"); find(By.text(s(R.string.save))).click(); saveInPicker(); unlock()
            waitFor("backup written", 60_000) { shell("ls -s /sdcard/Download").lines().any { it.contains(".t2s") && !it.trim().startsWith("0 ") } }
            runBlocking { app.dao.clearIdentities() }; find(By.text(s(R.string.settings)), 20_000); scrollTo(R.string.import_file); find(By.pkg(docs).text(java.util.regex.Pattern.compile("tap2shell-.*t2s")), 20_000).click(); unlock()
            field(R.string.backup_password, "12345678"); tap(R.string.ok); find(By.text(app.getString(R.string.backup_contents, 0, 1, 0, 0)), 90_000); tap(R.string.ok); waitFor("identity restored") { runBlocking { app.dao.allIdentities() }.any { it.name == "filed" } }
        } finally { shell("rm -f /sdcard/Download/$tag.txt /sdcard/Download/$tag.key"); shell("find /sdcard/Download -name tap2shell-*.t2s -delete") }
    }

    /** A port forward from the screen: on, a busy port, a new port while it works, deletion while it works. */
    @Test fun forwardFromTheScreen() {
        val user = runBlocking { app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))) }; val c = runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = user)) }
        val id = runBlocking { app.dao.save(PortForward(name = "tunnel", connectionId = c, localPort = 18031, host = "127.0.0.1", remotePort = 22)) }
        fun banner(p: Int) = runCatching { java.net.Socket("127.0.0.1", p).use { it.soTimeout = 3000; it.getInputStream().bufferedReader().readLine() } }.getOrNull().orEmpty().startsWith("SSH-2.0")
        fun toggle() = find(By.checkable(true)).click()
        d.openTab(R.string.forwards); find(By.text("tunnel"))
        java.net.ServerSocket(18031, 1, java.net.InetAddress.getByName("127.0.0.1")).use { toggle(); tap(R.string.trust); waitFor("refused: the port is busy", 30_000) { app.sessions.forwards.value.isEmpty() } }; assertTrue("still open", MainActivity.visible)
        Thread.sleep(1000); toggle(); waitFor("works", 30_000) { banner(18031) }
        find(By.text("tunnel")).click(); field(R.string.local_port, "18032"); find(By.desc(s(R.string.save))).click(); waitFor("the old port is closed", 20_000) { app.sessions.forwards.value.isEmpty() && !banner(18031) }; waitFor("saved") { runBlocking { app.dao.forward(id)!!.localPort } == 18032 }
        waitFor("the form is closed") { d.findObject(By.desc(s(R.string.save))) == null }; Thread.sleep(1000); toggle(); waitFor("works on the new port", 30_000) { banner(18032) }
        find(By.text("tunnel")).click(); find(By.desc(s(R.string.delete))).click(); find(By.text(s(R.string.delete_sure))); find(By.text(s(R.string.delete))).click(); waitFor("deleted and closed", 20_000) { app.sessions.forwards.value.isEmpty() && !banner(18032) && runBlocking { app.dao.forward(id) } == null }
    }

    /** A snippet from the menu runs line by line, also with foreign letters and Windows line ends; the snippet of a connection runs once after the login. */
    @Test fun snippetsRun() {
        val (user, first) = runBlocking { app.dao.save(Snippet(name = "many", content = "echo one-$((1 + 1))\r\necho \u00e4\u6f22-$((2 + 1))\n\necho last-$((3 + 1))\n"))
            app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))) to app.dao.save(Snippet(name = "hello", content = "echo first-$((4 + 1))")) }
        runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = user, snippetId = first)) }
        find(By.text("bench")).click(); tap(R.string.trust); waitFor("the first command", 30_000) { screen().contains("\nfirst-5") }
        find(By.desc(s(R.string.snippets))).click(); find(By.text("many")).click(); waitFor("all the lines") { listOf("one-2", "\u00e4\u6f22-3", "last-4").all { "\n" + it in screen() } }
        Thread.sleep(1000); assertEquals("once", 1, Regex("\nfirst-5").findAll(screen()).count()); assertEquals("once", 1, Regex("\nlast-4").findAll(screen()).count())
        // The same from the button over the terminal when the bars are hidden
        onMain { app.settings.update { it.copy(topBar = false) } }; waitFor("the bar is hidden") { d.findObject(By.desc(s(R.string.snippets))) == null }; val r = bounds(); d.click(r.centerX(), r.centerY())
        find(By.desc(s(R.string.more))).click(); find(By.text(s(R.string.snippets))).click(); find(By.text("many")).click(); waitFor("once more") { Regex("\nlast-4").findAll(screen()).count() == 2 }
    }

    /** A refused key is not stored; a trusted one is listed with its fingerprint and not asked about again; once deleted, the app asks anew. */
    @Test fun knownHostKeysList() {
        runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = i)) }
        fun hosts() = runBlocking { app.dao.hosts().first() }
        find(By.text("bench")).click(); find(By.text(s(R.string.new_host))); tap(R.string.cancel); waitFor("refused") { live.state.value == State.CLOSED }; assertTrue("nothing is stored", hosts().isEmpty())
        onMain { app.sessions.closeAll() }; find(By.desc(s(R.string.settings))); find(By.text("bench")).click(); tap(R.string.trust); waitFor("logged in", 30_000) { live.state.value == State.CONNECTED }; val saved = hosts().single(); assertTrue(saved.fingerprint, saved.fingerprint.startsWith("SHA256:"))
        onMain { app.sessions.closeAll() }; find(By.desc(s(R.string.settings))); find(By.text("bench")).click(); waitFor("no question the second time", 30_000) { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CONNECTED }
        onMain { app.sessions.closeAll() }; find(By.desc(s(R.string.settings))).click(); repeat(15) { if (!d.hasObject(By.text(s(R.string.known_hosts)))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }
        find(By.text(s(R.string.known_hosts))).click(); find(By.textContains(saved.fingerprint)); find(By.text(saved.host)); find(By.desc(s(R.string.delete))).click(); steady(By.clickable(true).hasDescendant(By.text(s(R.string.delete)))); waitFor("deleted") { hosts().isEmpty() }
        find(By.desc(s(R.string.back))).click(); find(By.text(s(R.string.settings))); Thread.sleep(700); find(By.desc(s(R.string.back))).click(); find(By.text("bench")).click(); find(By.text(s(R.string.new_host))); tap(R.string.trust); waitFor("logged in again", 30_000) { live.state.value == State.CONNECTED }
    }

    /** The field above the list: filters by name and address, and connects to an address typed there. Groups are shown with their names. */
    @Test fun searchGroupsAndQuickConnect() {
        runBlocking { val g = app.dao.save(Group(name = "Home lab")); app.dao.save(Connection(name = "alpha", host = "10.1.1.1", groupId = g)); app.dao.save(Connection(name = "beta", host = "10.2.2.2")) }
        find(By.text("Home lab")); find(By.text("alpha")); find(By.text(s(R.string.no_group))); find(By.text("beta"))
        fun search(t: String) = steadily { find(By.clazz("android.widget.EditText")).text = t }
        fun only(shown: String, hidden: String) { find(By.text(shown)); waitFor("$hidden is filtered out") { !d.hasObject(By.text(hidden)) } }
        search("ALP"); only("alpha", "beta"); search("10.2."); only("beta", "alpha"); search("nothing-like-this"); waitFor("empty") { !d.hasObject(By.text("alpha")) && !d.hasObject(By.text("beta")) }; search(""); find(By.text("alpha")); find(By.text("beta"))
        // An address connects at once and is not added to the list
        search("$USER@$HOST:${mine.base}"); find(By.desc(s(R.string.connect))).click(); tap(R.string.trust); field(R.string.password, PASS); tap(R.string.ok); waitFor("logged in", 30_000) { live.state.value == State.CONNECTED && screen().contains("$") }
        type("echo quick-$((1 + 1))\r"); waitFor("reply") { screen().contains("\nquick-2") }; assertEquals(2, runBlocking { app.dao.connections().first() }.size)
        find(By.desc(s(R.string.back))).click(); find(By.text(s(R.string.active_sessions))); find(By.text("alpha")); find(By.text("beta")) // the field is empty again
    }

    /** Deleting something that is in use must break neither the open session nor the other connections. */
    @Test fun deletingWhatIsInUse() {
        val user = runBlocking { app.dao.save(Identity(name = "keeper", username = USER, password = Vault.seal(PASS))) }
        val bench = runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = user)) }; runBlocking { app.dao.save(Connection(name = "behind", host = "127.0.0.1", port = 22, identityId = user, viaId = bench)) }
        // A jump host is kept, and the reason is shown
        find(By.text("behind")); find(By.text("bench")).longClick(); find(By.clazz("android.widget.EditText").text("bench")); find(By.desc(s(R.string.delete))).click(); find(By.text(s(R.string.delete_sure))); find(By.text(s(R.string.delete))).click()
        find(By.text(app.getString(R.string.used_as_jump, "behind"))); assertNotNull(runBlocking { app.dao.connection(bench) }); if (d.findObject(By.desc(s(R.string.save))) != null) find(By.desc(s(R.string.back))).click()
        waitFor("the form is closed") { d.findObject(By.desc(s(R.string.save))) == null }; Thread.sleep(1000)
        // The identity goes away while the session is open: the session lives on, the next login asks
        find(By.text("bench")).click(); tap(R.string.trust); waitFor("logged in", 30_000) { live.state.value == State.CONNECTED && screen().contains("$") }
        find(By.desc(s(R.string.back))).click(); d.openTab(R.string.identities); find(By.text("keeper")).click(); find(By.desc(s(R.string.delete))).click(); find(By.text(s(R.string.delete_sure))); find(By.text(s(R.string.delete))).click()
        waitFor("the identity is gone") { runBlocking { app.dao.identity(user) } == null }; assertNull(runBlocking { app.dao.connection(bench)!!.identityId }); assertEquals(State.CONNECTED, live.state.value)
        type("echo still-$((1 + 1))\r"); waitFor("the session answers") { screen().contains("\nstill-2") }
        // The connection goes away while the session is open
        runBlocking { app.dao.connections().first().forEach { if (it.viaId != null) app.dao.delete(it) }; app.dao.delete(app.dao.connection(bench)!!) }
        type("echo alone-$((1 + 1))\r"); waitFor("the session answers") { screen().contains("\nalone-2") }; find(By.text(s(R.string.connections))).click(); find(By.text(s(R.string.active_sessions))); find(By.text("bench")).click(); find(By.desc(s(R.string.keyboard)))
    }

    /** The largest system font: the forms and the terminal stay usable. A copy of a connection is independent of the original. */
    @Test fun largestFontAndCopyOfConnection() {
        val old = shell("settings get system font_scale").trim(); shell("settings put system font_scale 2.0")
        try {
            waitFor("large font", 15_000) { activity.resources.configuration.fontScale > 1.9f }
            runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, useCount = 7)) }; find(By.text("bench"))
            tap(R.string.more); tap(R.string.duplicate); find(By.clazz("android.widget.EditText").text("bench 2")); find(By.desc(s(R.string.save))).click(); find(By.text("bench 2"))
            val all = runBlocking { app.dao.connections().first() }; assertEquals(2, all.size); val copy = all.single { it.name == "bench 2" }; assertEquals(HOST to mine.base, copy.host to copy.port)
            runBlocking { app.dao.delete(all.single { it.name == "bench" }) }; waitFor("the original is gone") { d.findObject(By.text("bench")) == null }
            waitFor("the form is closed") { d.findObject(By.desc(s(R.string.save))) == null }; Thread.sleep(1000)
            find(By.text("bench 2")).click(); field(R.string.username, USER); tap(R.string.ok); tap(R.string.trust); field(R.string.password, PASS); tap(R.string.ok)
            waitFor("logged in", 30_000) { live.state.value == State.CONNECTED && screen().contains("$") }; for (k in listOf("Esc", "Ctrl", "Fn")) assertTrue(k, find(By.text(k)).visibleBounds.let { it.width() > 0 && it.bottom <= d.displayHeight })
            type("echo large-$((1 + 1))\r"); waitFor("reply") { screen().contains("\nlarge-2") }
        } finally { if (old == "null" || old.isEmpty()) shell("settings delete system font_scale") else shell("settings put system font_scale $old") }
    }

    /** The app may lock while the server waits for an answer, and a program may end meanwhile. */
    @Test fun loginAndExitBehindTheLock() {
        runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = mine.base)) }; onMain { app.settings.setPin("1234"); app.settings.update { it.copy(lock = true, lockAfterSec = 0) } }
        find(By.text("bench")).click(); find(By.text(s(R.string.username)), 20_000); lockAndUnlock(); field(R.string.username, USER); tap(R.string.ok)
        find(By.text(s(R.string.trust)), 20_000); lockAndUnlock(); tap(R.string.trust); find(By.text(s(R.string.password)), 20_000); lockAndUnlock(); field(R.string.password, PASS); tap(R.string.ok)
        waitFor("logged in", 30_000) { live.state.value == State.CONNECTED && screen().contains("$") }; assertEquals("one session", 1, app.sessions.terminals.value.size); find(By.desc(s(R.string.keyboard)))
        // A normal exit returns to the menu, also when nobody was looking
        type("sleep 3; exit\r"); lockAndUnlock { waitFor("ended", 20_000) { app.sessions.terminals.value.none { it.state.value == State.CONNECTED } } }
        find(By.desc(s(R.string.settings)), 10_000); find(By.text("bench"))
    }

    /** The same for the other forms, and for the loss of the screen. */
    @Test fun unsavedSnippetAndForwardAreNotLost() {
        val c = runBlocking { app.dao.save(Connection(name = "hop", host = HOST, port = mine.base)) }
        d.openTab(R.string.snippets); Thread.sleep(1000); find(By.desc(s(R.string.add))).click(); field(R.string.name, "sn"); field(R.string.commands, "uptime -p"); loseScreen(); typedIs("snippet", "sn", "uptime -p")
        find(By.desc(s(R.string.save))).click(); find(By.text("sn")); assertEquals("uptime -p", runBlocking { app.dao.allSnippets() }.single().content)
        d.openTab(R.string.forwards); Thread.sleep(1000); find(By.desc(s(R.string.add))).click(); field(R.string.name, "fw"); field(R.string.local_port, "9191"); field(R.string.target_host, "inner.example"); field(R.string.remote_port, "8443")
        if (keyboardOpen()) d.pressBack(); find(By.text(s(R.string.connection)).clazz("android.widget.TextView")).click(); find(By.text("hop")).click(); loseScreen(); typedIs("forward", "fw", "9191", "inner.example", "8443")
        find(By.desc(s(R.string.save))).click(); find(By.text("fw")); val f = runBlocking { app.dao.allForwards() }.single(); assertEquals(listOf(c, 9191, "inner.example", 8443), listOf(f.connectionId, f.localPort, f.host, f.remotePort))
    }

    @Test fun createConnectionByHandAndLogIn() {
        find(By.desc(s(R.string.add))).click()
        field(R.string.name, "bench"); field(R.string.address, HOST); field(R.string.port, "${mine.base}")
        find(By.desc(s(R.string.save))).click(); find(By.desc(s(R.string.settings))); d.wait(Until.gone(By.desc(s(R.string.save))), 5000); find(By.text("bench")).click()
        field(R.string.username, USER); tap(R.string.ok)
        find(By.text(s(R.string.new_host))); tap(R.string.trust)
        find(By.text("$USER@$HOST")); field(R.string.password, PASS); tap(R.string.ok)
        waitFor("login") { live.state.value == State.CONNECTED && screen().contains("$") }
        type("echo r-$((40 + 2))\r"); waitFor("reply") { screen().contains("r-42") }
        exitToMenu()
    }

    /** The keyboard does not open by itself at launch or on return from the terminal. */
    @Test fun keyboardStaysHiddenUntilAsked() {
        fun shown() = shell("dumpsys input_method").contains("mInputShown=true")
        Thread.sleep(2000); assertFalse("opened at launch", shown())
        openLocal(); Thread.sleep(1500); assertFalse("opened in the terminal", shown())
        find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.add))); Thread.sleep(1500); assertFalse("opened after returning", shown())
        find(By.clazz("android.widget.EditText")).click(); waitFor("keyboard on tap") { shown() }
        d.pressBack(); waitFor("keyboard hidden") { !shown() }
    }

    /** Rotation changes the size but keeps the session; two sessions do not mix up their input. */
    @Test fun rotationAndTwoSessions() {
        openLocal(); val first = live; type("echo one-$((1 + 1)); X=first\r"); waitFor("first") { screen(first).contains("\none-2") }
        val cols = onMain { first.terminal.emulator!!.mColumns }
        try {
            d.setOrientationLeft(); waitFor("width after rotation") { onMain { first.terminal.emulator!!.mColumns } > cols }
            assertEquals(State.CONNECTED, first.state.value); assertTrue("output kept", screen(first).contains("one-2"))
        } finally { d.setOrientationNatural() }
        waitFor("width restored") { onMain { first.terminal.emulator!!.mColumns } == cols }; d.unfreezeRotation()
        find(By.desc(s(R.string.back))).click(); d.openLocalShell()
        waitFor("second session") { app.sessions.terminals.value.size == 2 && live !== first && live.host != null && live.state.value == State.CONNECTED && screen().contains("$") }
        type("echo [\$X]\r"); waitFor("second is independent") { screen().contains("\n[]") }
        onMain { first.terminal.write("echo [\$X]\r") }; waitFor("first is alive") { screen(first).contains("\n[first]") }; assertFalse(screen().contains("[first]"))
    }

    /** Server substitution: the app must warn and must not send the password without consent. */
    @Test fun changedHostKeyWarns() {
        fun connect() { app.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("ssh://$USER@$HOST:${mine.base}"), app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); tap(R.string.connect) }
        connect(); find(By.text(s(R.string.new_host))); tap(R.string.trust); field(R.string.password, PASS); tap(R.string.ok); waitFor("login") { live.state.value == State.CONNECTED }
        val good = runBlocking { app.dao.hosts().first() }.also { assertTrue("key saved", it.isNotEmpty()) }
        fun flipped(k: String) = java.util.Base64.getDecoder().decode(k).let { it[it.size - 1] = (it.last() + 1).toByte(); java.util.Base64.getEncoder().encodeToString(it) }
        for (broken in listOf(false, true)) { // a substituted key and an unreadable record
        good.forEach { app.dao.save(it.copy(keyBase64 = if (broken) "AAAA" else flipped(it.keyBase64), fingerprint = "SHA256:old")) }
        onMain { app.sessions.closeAll() }; find(By.desc(s(R.string.settings))); connect()
        find(By.text(s(R.string.key_changed))); assertNull("no password prompt expected", d.findObject(By.text(s(R.string.password)))); tap(R.string.cancel)
        waitFor("refusal") { live.state.value == State.CLOSED }; assertEquals("SHA256:old", runBlocking { app.dao.hosts().first() }.first().fingerprint)
        }
    }

    /** Bug 1 of the original app: the keyboard opened by itself when scrolling. */
    @Test fun scrollingNeverOpensKeyboard() {
        openLocal(); type("i=0; while [ \$i -lt 1500 ]; do echo line \$i; i=\$((i+1)); done\r"); waitFor("output") { screen().contains("line 1499") }
        val r = bounds(); val x = r.centerX()
        assertFalse(imeShown())
        repeat(12) { i ->
            touch(x, r.top + 200, r.bottom - 200, 8) // a quick swipe with a fling…
            Thread.sleep(20L + i * 15); touch(x, r.centerY(), r.centerY(), 1) // …and a touch that stops it
            Thread.sleep(500); assertFalse("swipe $i opened the keyboard", imeShown())
        }
        // The end of the history: the screen no longer moves, but a touch between swipes is still not a tap.
        onMain { live.view!!.run { setTopRow(-mEmulator.screen.activeTranscriptRows); invalidate() } }; Thread.sleep(500)
        repeat(8) { i ->
            touch(x, r.top + 200, r.bottom - 200, 8); Thread.sleep(20L + i * 25); touch(x, r.centerY(), r.centerY(), 1)
            Thread.sleep(500); assertFalse("swipe $i at the end of the history opened the keyboard", imeShown())
        }
        assertTrue("the history did not scroll", onMain { live.view!!.topRow } < 0)
        // Ordinary taps: single, double, in different places
        for (y in listOf(r.top + 60, r.centerY(), r.bottom - 60)) { Thread.sleep(700); d.click(x, y); Thread.sleep(700); assertFalse("a tap opened the keyboard", imeShown()) }
        d.click(x, r.centerY()); d.click(x, r.centerY()); Thread.sleep(800); assertFalse("a double tap opened the keyboard", imeShown())
        find(By.desc(s(R.string.keyboard))).click(); waitFor("keyboard opened by the icon") { imeShown() }
        d.click(x, r.top + 100); Thread.sleep(800); assertTrue("a tap closed the keyboard", imeShown())
        find(By.desc(s(R.string.keyboard))).click(); waitFor("the icon hides it") { !imeShown() }
        repeat(6) { d.swipe(x, r.centerY() + 200, x, r.centerY() - 200, 12); Thread.sleep(400); assertFalse(imeShown()) }
    }

    private fun openSsh(base: Int = mine.base): LiveSession {
        runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", host = HOST, port = base, identityId = i)) }
        find(By.text("bench")).click(); find(By.text(s(R.string.new_host))); tap(R.string.trust)
        waitFor("login", 30_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }; return live
    }

    /** Hundreds of kilobytes with characters of every length arrive byte for byte, and the screen does not freeze meanwhile. */
    @Test fun bigPasteArrivesWhole() {
        val l = openSsh(); val t = (1..6000).joinToString("") { "$it \u0441\u0442\u0440\u043e\u043a\u0430 漢字 😀 \$HOME 'q' \"w\" \\\\n\n" }; val md = java.security.MessageDigest.getInstance("MD5").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        onMain { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("t", t)) }
        type("cat > ~/t2s-paste; echo end-\$((40 + 2))\r"); Thread.sleep(1500); val from = System.currentTimeMillis(); onMain { l.paste() }; val took = System.currentTimeMillis() - from; assertTrue("the interface was blocked for $took ms", took < 1500)
        waitFor("everything is echoed", 90_000) { screen().contains("\n6000 \u0441\u0442\u0440\u043e\u043a\u0430") }; Thread.sleep(1500); type("\u0004"); waitFor("the end", 30_000) { screen().contains("\nend-42") }
        assertEquals(md, onServer("md5sum < ~/t2s-paste; rm -f ~/t2s-paste").trim().substringBefore(' ')); assertEquals(State.CONNECTED, l.state.value); exitToMenu()
    }

    /** A drop: the same session on screen, the history intact, no password prompt, vim modes reset. */
    @Test fun sshReconnectsAfterDrop() {
        val l = openSsh(); type("echo before-$((40 + 2))\r"); waitFor("output") { screen().contains("before-42") }
        type("printf '\\033[?1049h\\033[?1000h\\033[2;5rVIM'; kill -9 \$PPID\r"); waitFor("drop noticed") { screen().contains(s(R.string.reconnecting)) }
        waitFor("reconnected", 40_000) { l.state.value == State.CONNECTED && screen().contains(s(R.string.reconnected)) }
        assertSame(l, live); assertTrue("the history is gone", screen().contains("before-42")); assertTrue(app.prompts.queue.value.isEmpty()); assertFalse("the mouse mode is still on", onMain { l.terminal.emulator!!.isMouseTrackingActive })
        Thread.sleep(500); type("echo after-$((50 + 1))\r"); waitFor("new shell") { screen().contains("after-51") }
        // A normal exit is not treated as a drop
        exitToMenu()
    }
    @Test fun reconnectCanBeTurnedOff() {
        onMain { app.settings.update { it.copy(reconnect = false) } }; val l = openSsh(); type("kill -9 \$PPID\r"); waitFor("closed") { l.state.value == State.CLOSED }; assertFalse(screen().contains(s(R.string.reconnecting)))
    }
    @Test fun forwardReconnectsAfterDrop() {
        val l = openSsh(); val c = runBlocking { app.dao.allConnections().first() }; val f = runBlocking { app.dao.forward(app.dao.save(PortForward(name = "f", connectionId = c.id, localPort = 18022, host = "127.0.0.1", remotePort = 22)))!! }
        fun banner() = runCatching { java.net.Socket("127.0.0.1", 18022).use { it.soTimeout = 3000; it.getInputStream().bufferedReader().readLine() } }.getOrNull().orEmpty()
        onMain { app.sessions.startForward(f) }; waitFor("forward") { banner().startsWith("SSH-2.0") }
        // Break the connection of the forward but not the terminal itself
        type("for p in \$(pgrep -u $USER sshd); do [ \$p = \$PPID ] || kill -9 \$p; done\r"); waitFor("drop") { app.sessions.forwards.value[f.id]?.state?.value != State.CONNECTED }
        waitFor("forward restored", 40_000) { app.sessions.forwards.value[f.id]?.state?.value == State.CONNECTED && banner().startsWith("SSH-2.0") }; assertEquals(State.CONNECTED, l.state.value)
        onMain { app.sessions.stopForward(f.id) }; waitFor("stopped") { app.sessions.forwards.value.isEmpty() }
    }
    /** No attempts without a network; the connection returns by itself once the network does. */
    @Test fun sshSurvivesAirplaneMode() {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30); val l = openSsh(); type("echo before-$((40 + 2))\r"); waitFor("output") { screen().contains("before-42") }
        try {
            shell("cmd connectivity airplane-mode enable"); waitFor("network lost") { !app.network.online }; waitFor("drop noticed at once, not after a timeout", 15_000) { l.state.value == State.CONNECTING && screen().contains(s(R.string.reconnecting)) }
            Thread.sleep(3000); assertEquals(State.CONNECTING, l.state.value)
        } finally { shell("cmd connectivity airplane-mode disable") }
        waitFor("reconnected", 90_000) { l.state.value == State.CONNECTED }; Thread.sleep(500); type("echo after-$((50 + 1))\r"); waitFor("new shell") { screen().contains("after-51") }; assertTrue(screen().contains("before-42"))
    }

    @Test fun searchInHistory() {
        openLocal(); type("seq 1 300 | sed 's/^/Line-/'; echo end-$((40 + 2))\r"); waitFor("output") { screen().contains("end-42") }
        find(By.desc(s(R.string.search))).click(); val box = find(By.clazz("android.widget.EditText")); fun top() = onMain { live.view!!.topRow }
        fun found() = onMain { live.host!!.foundIndex to live.host!!.foundCount }
        // Ignoring case: 30 and 300, the one nearest to the bottom is selected
        box.text = "line-30"; waitFor("found: ${found()}") { found() == 1 to 2 }; find(By.text("2/2")); assertEquals(0, top())
        find(By.desc(s(R.string.previous))).click(); waitFor("up") { found().first == 0 && top() < -200 }; find(By.text("1/2"))
        fun seen() = onMain { val t = live.view!!.topRow; val m = live.terminal.emulator!!; m.screen.getSelectedText(0, t, m.mColumns, t + m.mRows - 1) }.lines().contains("Line-30")
        waitFor("match on screen") { seen() }
        // The keyboard changes the height and row numbers, but the selected match stays in view
        repeat(2) { val shown = imeShown(); val key = By.pkg(pkg).desc(s(R.string.keyboard)); find(key).click()
            // Under load Android 17 may lose a request made while the previous one is still being carried out; then a second tap must work
            try { waitFor("keyboard toggled", 8000) { imeShown() != shown } } catch (e: AssertionError) { android.util.Log.w("T2S", "the system lost a keyboard request, tapping again"); find(key).click(); waitFor("keyboard toggled by the second tap") { imeShown() != shown } }
            Thread.sleep(700); assertTrue("the match left the screen", seen()); assertEquals(0 to 2, found()) }
        find(By.desc(s(R.string.next))).click(); waitFor("down") { found().first == 1 }
        // A word split by a line wrap, and new output during a search
        val cols = onMain { live.terminal.emulator!!.mColumns }; type("clear; printf '%${cols - 3}s' x; echo needle\r"); box.text = "needle"; waitFor("across a line wrap") { found().second >= 1 }
        val n = found().second; type("echo NEEDLE\r"); waitFor("new output picked up") { found().second >= n + 1 }
        box.text = "нет-такого"; waitFor("nothing found") { found() == -1 to 0 }
        find(By.desc(s(R.string.cancel))).click(); find(By.desc(s(R.string.paste))); waitFor("keyboard gone") { !imeShown() }; assertEquals(0, found().second)
        shell("input text echo%sback"); waitFor("input is back in the terminal") { screen().contains("echo back") }
    }

    @Test fun keysCanBeCustomized() {
        find(By.desc(s(R.string.settings))).click()
        fun scrollTo(t: String) { repeat(15) { if (!d.hasObject(By.text(t))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }; find(By.text(t)) }
        scrollTo(s(R.string.edit_keys)); find(By.text(s(R.string.edit_keys))).click()
        // The panel is above the list of all keys, where every key is found too
        fun saved() = KeyLayout.parse(app.settings.prefs.value.keys)
        fun panel(t: String): UiObject2 { find(By.text(t)); return d.findObjects(By.text(t)).minBy { it.visibleBounds.top } }
        panel("Home").click(); find(By.text(s(R.string.delete))).click(); waitFor("deleted") { "HOME" !in saved()[0] }
        val tilde = KeyLayout.text("~"); find(By.desc(s(R.string.add_key) + " 1")).click(); find(By.text(s(R.string.own_text))); d.findObjects(By.text("~")).last().click(); waitFor("added") { saved()[0].last() == tilde }; d.wait(Until.gone(By.text(s(R.string.own_text))), 5000)
        panel("~").click(); find(By.text(s(R.string.other_row))).click(); waitFor("moved to the other row") { saved()[1].last() == tilde }
        panel("~").click(); find(By.text(s(R.string.move_left))).click(); waitFor("moved left") { saved()[1].takeLast(2) == listOf(tilde, "KBD") }
        // Dragging: within a row, to another page, from the list into the panel, out of the panel, and to nowhere
        fun drag(from: android.graphics.Point, x: Int, y: Int, what: String, ok: () -> Boolean) { Thread.sleep(500); d.drag(from.x, from.y, x, y, 60); waitFor(what + " " + saved()) { ok() } }
        val esc = panel("Esc").visibleCenter; val pgdn = panel("PgDn").visibleCenter
        drag(esc, pgdn.x, esc.y, "within a row") { saved()[0].let { it[0] == KeyLayout.text("/") && "ESC" in it.drop(5) } }
        drag(panel("Esc").visibleCenter, panel("F1").visibleCenter.x, panel("F1").visibleCenter.y, "to another page") { "ESC" !in saved()[0] && saved()[2].take(2) == listOf("ESC", "F1") }
        val ins = find(By.text("Ins")).visibleCenter; val f7 = panel("F7").visibleCenter
        Thread.sleep(500); d.swipe(arrayOf(ins, ins, android.graphics.Point(f7.x, (ins.y + f7.y) / 2), f7, f7), 150); waitFor("from the list") { saved()[3].take(2) == listOf("INS", "F7") }
        assertTrue("the list scrolled along", d.findObjects(By.text("Ins")).size == 2); drag(panel("Ins").visibleCenter, ins.x, ins.y, "removed") { "INS" !in saved()[3] }; assertTrue(d.hasObject(By.text("Ins")))
        val same = saved(); val f8 = panel("F8").visibleCenter; Thread.sleep(500); d.drag(f8.x, f8.y, d.displayWidth / 2, d.displayHeight / 12, 40); Thread.sleep(700); assertEquals("dropped on the title", same, saved())
        // Sideways everything still fits
        fun left(t: String) = d.findObjects(By.text(t)).minBy { it.visibleBounds.left }.visibleCenter // the list is on the right
        d.setOrientationLeft(); try { waitFor("landscape") { d.displayWidth > d.displayHeight }; Thread.sleep(1500); find(By.text("F7")); val a = left("F7"); val b = left("F8"); drag(a, b.x, b.y, "in landscape") { saved()[3].take(2) == listOf("F8", "F7") } } finally { d.setOrientationNatural(); d.unfreezeRotation() }; Thread.sleep(1500)
        find(By.desc(s(R.string.add_key) + " 1")).click(); find(By.clazz("android.widget.EditText")).text = "echo own %+1"; find(By.text(s(R.string.add))).click(); find(By.text("echo own %+1"))
        find(By.desc(s(R.string.back))).click(); find(By.text(s(R.string.settings))); find(By.desc(s(R.string.back))).click(); openLocal()
        find(By.text("echo own %+1")).click(); waitFor("custom text") { screen().contains("echo own %+1") }; find(By.text("~")).click(); waitFor("character") { screen().contains("%+1~") }; assertFalse(d.hasObject(By.text("Home")))
        // The keyboard icon is removed from the panel, so it must appear at the top: there is no other way to open the keyboard
        onMain { app.settings.update { it.copy(keys = "ESC") } }; waitFor("icon at the top") { d.findObjects(By.desc(s(R.string.keyboard))).size == 1 }; find(By.desc(s(R.string.keyboard))).click(); waitFor("keyboard") { imeShown() }
        onMain { app.settings.update { it.copy(keys = "") } }; waitFor("an empty panel does no harm") { !d.hasObject(By.text("Esc")) }
    }

    /** Saves with the keyboard of the picker open: Android 8 used to leave it over the app. */
    private fun saveInPicker() {
        val p = java.util.regex.Pattern.compile(".*documentsui"); val save = By.pkg(p).text(java.util.regex.Pattern.compile("(?i)save")); find(save, 20_000); find(By.pkg(p).clazz("android.widget.EditText")).click()
        waitFor("keyboard of the picker") { keyboardOpen() }; Thread.sleep(700); find(save).click()
    }
    private fun keyboardOpen() = shell("dumpsys input_method").contains("mInputShown=true")
    private fun keyboardIsClosed() { Thread.sleep(1500); assertFalse("the keyboard is left open", keyboardOpen()) }

    /** Saves in the picker after the system has destroyed the screen that asked for it. */
    private fun saveAfterLoss() {
        val old = onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().let { m -> androidx.test.runner.lifecycle.Stage.entries.flatMap { m.getActivitiesInStage(it) } }.filterIsInstance<MainActivity>().last { !it.isDestroyed }.also { it.recreate() } }
        saveInPicker(); waitFor("the old screen is destroyed", 30_000) { onMain { old.isDestroyed } }; Thread.sleep(6000)
    }
    /** The system may destroy the app's screen while the user picks a place. An empty file must not stay there and pass for a backup. */
    @Test fun interruptedSaveLeavesNoEmptyFile() {
        val list = "ls -s /sdcard/Download"; shell("find /sdcard/Download -name tap2shell-*.t2s -delete"); find(By.desc(s(R.string.settings))).click()
        repeat(15) { if (!d.hasObject(By.text(s(R.string.export_file)))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }; find(By.text(s(R.string.export_file))).click()
        field(R.string.backup_password, "12345678"); field(R.string.repeat_password, "12345678"); find(By.text(s(R.string.save))).click(); val p = java.util.regex.Pattern.compile(".*documentsui"); find(By.pkg(p).text(java.util.regex.Pattern.compile("(?i)save")), 20_000); Thread.sleep(1000)
        saveAfterLoss()
        val left = shell(list).lines().filter { ".t2s" in it }; assertTrue("left: $left", left.isEmpty())
    }

    /** The whole path by hand, through the system file picker. */
    @Test fun backupThroughSystemPicker() {
        runBlocking { app.dao.save(Connection(name = "moved", host = "h")) }; shell("find /sdcard/Download -name tap2shell-*.t2s -delete")
        fun menu(t: String) { find(By.desc(s(R.string.settings))).click(); repeat(15) { if (!d.hasObject(By.text(t))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }; find(By.text(t)).click() }
        menu(s(R.string.export_file)); val save = By.text(s(R.string.save))
        field(R.string.backup_password, "12345678"); field(R.string.repeat_password, "12345679"); assertFalse("different passwords", find(By.clickable(true).hasDescendant(save)).isEnabled)
        field(R.string.repeat_password, "12345678"); find(save).click()
        saveInPicker()
        waitFor("file written") { shell("ls /sdcard/Download").contains(".t2s") && shell("ls -s /sdcard/Download").lines().any { it.contains(".t2s") && !it.trim().startsWith("0 ") } }
        find(By.text(s(R.string.settings))); keyboardIsClosed()
        find(By.desc(s(R.string.back))).click(); runBlocking { app.dao.clearConnections() }
        menu(s(R.string.import_file)); find(By.text(java.util.regex.Pattern.compile("tap2shell-.*t2s")), 20_000).click()
        find(By.text(s(R.string.backup_password))); field(R.string.backup_password, "wrong-one"); tap(R.string.ok); find(By.text(s(R.string.backup_bad)), 90_000)
        field(R.string.backup_password, "12345678"); waitFor("error cleared") { !d.hasObject(By.text(s(R.string.backup_bad))) }; Thread.sleep(500); tap(R.string.ok); find(By.text(app.getString(R.string.backup_contents, 1, 0, 0, 0)), 90_000); tap(R.string.ok)
        waitFor("connection restored") { runBlocking { app.dao.allConnections() }.any { it.name == "moved" } }; shell("find /sdcard/Download -name tap2shell-*.t2s -delete")
    }

    /**
     * The buttons fade after 3 s, and on a loaded machine a tap may arrive late or even turn into a long press, so the step is repeated.
     * If a tap really brings up nothing, every attempt fails.
     */
    private fun tapThen(button: androidx.test.uiautomator.BySelector, done: () -> Boolean) {
        val r = bounds(); var last: Throwable? = null
        repeat(5) {
            onMain { live.view!!.stopTextSelectionMode() }; d.click(r.centerX(), r.top + 400)
            last = runCatching { find(button, 2500).click(); waitFor("result of the button", 3000, done) }.exceptionOrNull() ?: return
        }
        throw AssertionError("the button does not work", last)
    }

    /** The top bar is hidden by default; even without both bars everything stays reachable, and a tap does not open the keyboard. */
    @Test fun hiddenBarsKeepEverythingReachable() {
        assertFalse("hidden by default", Prefs().topBar); val menu = By.pkg(pkg).desc(s(R.string.more)); val kb = By.pkg(pkg).desc(s(R.string.keyboard))
        onMain { app.settings.update { it.copy(topBar = false) } }; openLocal(); assertFalse(d.hasObject(By.pkg(pkg).desc(s(R.string.disconnect))))
        waitFor("the button fades by itself") { !d.hasObject(menu) }; val r = bounds(); val x = r.centerX()
        waitFor("the button on a tap") { onMain { live.view!!.stopTextSelectionMode() }; d.click(x, r.centerY()); d.wait(androidx.test.uiautomator.Until.hasObject(menu), 1500) }; assertEquals("⌨ is already on the panel", 1, d.findObjects(kb).size); Thread.sleep(700); assertFalse("a tap opened the keyboard", imeShown()); assertEquals("the terminal moved", r, bounds())
        onMain { app.settings.update { it.copy(extraKeys = false) } }; waitFor("both faded") { !d.hasObject(menu) && !d.hasObject(kb) }
        d.click(x, r.centerY()); Thread.sleep(500); assertFalse(imeShown()); tapThen(kb) { imeShown() }
        tapThen(kb) { !imeShown() }
        // Scrolling does not bring up the buttons
        waitFor("faded") { !d.hasObject(menu) }; type("seq 1 200\r"); Thread.sleep(800); d.swipe(x, r.centerY() - 200, x, r.centerY() + 200, 15); Thread.sleep(400); assertFalse(d.hasObject(menu))
        Thread.sleep(500); tapThen(menu) { d.hasObject(By.text(s(R.string.search))) }; for (i in listOf(R.string.search, R.string.paste, R.string.snippets, R.string.disconnect)) find(By.text(s(i))); find(By.text(s(R.string.search))).click()
        find(By.clazz("android.widget.EditText")).text = "150"; waitFor("search from the menu") { onMain { live.host!!.foundCount } == 1 }; find(By.desc(s(R.string.cancel))).click()
        // Three ways to paste: the menu, a long press, a key of its own
        fun clip(t: String) = onMain { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("t", t)) }
        clip("from-menu "); Thread.sleep(700); tapThen(menu) { d.hasObject(By.text(s(R.string.paste))) }; find(By.text(s(R.string.paste))).click(); waitFor("paste from the menu") { screen().contains("from-menu") }
        clip("from-press "); waitFor("selection", 30_000) { d.swipe(x, r.top + 300, x, r.top + 300, 200); Thread.sleep(500); onMain { live.view!!.isSelectingText } }
        // Before Android 9 services cannot see this menu, and neither can the test: only check that it was invoked
        if (android.os.Build.VERSION.SDK_INT >= 28) { find(By.text(java.util.regex.Pattern.compile("(?i)paste"))).click(); waitFor("paste by long press") { screen().contains("from-press") } } else onMain { live.view!!.stopTextSelectionMode() }
        clip("from-key "); onMain { app.settings.update { it.copy(extraKeys = true, keys = "ESC PASTE") } }; find(By.pkg(pkg).desc(s(R.string.paste))).click(); waitFor("paste by key") { screen().contains("from-key") }
        onMain { app.settings.update { it.copy(extraKeys = false) } }; d.pressKeyCode(KeyEvent.KEYCODE_U, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON); assertFalse(imeShown())
        // After a drop the button does not fade
        exitToMenu(); onMain { app.settings.update { it.copy(reconnect = false) } }; openSsh(); type("kill -9 \$PPID\r"); waitFor("closed") { live.state.value == State.CLOSED }; Thread.sleep(4000); val old = live; find(menu).click(); find(By.text(s(R.string.reconnect))).click(); waitFor("new session") { app.sessions.terminals.value.lastOrNull()?.let { it !== old && it.state.value == State.CONNECTED } == true }
        d.pressBack(); find(By.desc(s(R.string.settings))); assertEquals("Back must not end the session", State.CONNECTED, live.state.value)
    }

    /** The menu is on screen, and the finished session stays in the list. */
    private fun exitToMenu(how: String = "exit\r") { val l = live; type(how); waitFor("closed") { l.state.value == State.CLOSED }; find(By.desc(s(R.string.settings))); assertTrue(l in app.sessions.terminals.value); Thread.sleep(500); assertFalse(d.hasObject(By.clazz("com.termux.view.TerminalView"))) }

    @Test fun normalExitReturnsToMenu() {
        openLocal(); val other = live; d.pressBack(); find(By.desc(s(R.string.settings))); openLocal()
        find(By.pkg(pkg).desc(s(R.string.keyboard))).click(); waitFor("keyboard") { imeShown() }; Thread.sleep(3000)
        exitToMenu("exit 3\r"); assertFalse("the keyboard is still open", shell("dumpsys input_method").contains("mInputShown=true")); assertEquals("the other session is untouched", State.CONNECTED, other.state.value)
        // The finished session can be opened from the list and does not return to the menu again
        val done = live; find(By.text(s(R.string.closed))).click(); waitFor("reopened") { done.view != null }; Thread.sleep(1500); assertTrue(done.view != null && screen().contains(app.getString(R.string.session_exit, 3))); d.pressBack(); find(By.desc(s(R.string.settings)))
        // No duplicates: a new session replaces the finished one, and of several finished ones the latest stays
        openLocal(); val third = live; assertEquals(listOf(other, third), app.sessions.terminals.value); Thread.sleep(500); exitToMenu(); onMain { other.terminal.write("exit\r") }
        waitFor("one finished session") { app.sessions.terminals.value == listOf(other) && other.state.value == State.CLOSED }; waitFor("one finished session on the screen") { d.findObjects(By.text(s(R.string.closed))).size == 1 }
        // A shell that fails at once keeps its message on screen
        openLocal(); type("exit 1\r"); waitFor("closed") { live.state.value == State.CLOSED }; Thread.sleep(500); assertTrue(screen(), screen().contains(app.getString(R.string.session_exit, 1)))
    }
    /** Hiding from services also blocks screenshots, so the main switch comes first. */
    @Test fun hidingSwitchIsAboveScreenshots() {
        find(By.desc(s(R.string.settings))).click(); assertTrue(find(By.text(s(R.string.hide_a11y))).visibleBounds.bottom <= find(By.text(s(R.string.block_screenshots))).visibleBounds.top)
    }
    /** The log explains success and failure, contains no password, and can be copied. */
    @Test fun connectionLog() {
        openSsh(); fun log() = d.findObjects(By.textContains("---")).joinToString("\n") { it.text }
        find(By.text(java.util.regex.Pattern.compile("bench.*"))).click(); find(By.text(s(R.string.conn_log))).click(); waitFor("log") { "logged in to $HOST as $USER" in log() }
        val t = log(); for (x in listOf("Tap2Shell ${BuildConfig.VERSION_NAME}", "DNS: system", "connected to $HOST port ${mine.base}", "OpenSSH", "kex: ", "SHA256:", ", new", "host key accepted", "using the saved password", "Authentication succeeded")) assertTrue("no \"$x\" in $t", x in t)
        assertFalse("the password is in the log", PASS in t); find(By.desc(s(R.string.copy_log))).click(); waitFor("copied") { onMain { app.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() } == t }
        d.pressBack(); waitFor("the terminal is back") { live.view != null }; assertEquals(State.CONNECTED, live.state.value); exitToMenu()
        val c = runBlocking { app.dao.allConnections().single() }; val f = app.logs.lines(app.logs.key(c)); waitFor("the end is logged") { f.value.last().endsWith("session closed, exit code 0") }
        runBlocking { app.dao.save(c.copy(port = 1)) }; find(By.text("ssh · $HOST:1")).click(); waitFor("the failure is logged") { f.value.any { "$HOST port 1: " in it } && "session ended: " in f.value.last() }
        assertEquals("one header per attempt", 2, f.value.count { "---" in it })
    }
    /** The new connection is used after a drop, and nothing is typed into a session that has ended. */
    @Test fun attachAfterReconnect() {
        val file = java.io.File(app.filesDir, "again${android.os.Build.VERSION.SDK_INT}.txt").apply { writeText("after-drop") }; val uri = android.net.Uri.fromFile(file); val l = openSsh()
        type("kill -9 \$PPID\r"); waitFor("restored", 60_000) { screen().contains(s(R.string.reconnected)) && l.state.value == State.CONNECTED }; Thread.sleep(1500)
        type("cat "); runBlocking { l.attach(listOf(uri, uri)) }; waitFor("both paths", 30_000) { screen().replace("\n", "").let { "/${file.name}" in it && "/${file.nameWithoutExtension}-2.txt" in it } }; Thread.sleep(500); type("\r"); waitFor("contents") { screen().contains("after-dropafter-drop") }
        type("rm -f ~/.tap2shell/${file.nameWithoutExtension}*; exit\r"); waitFor("closed") { l.state.value == State.CLOSED }; val before = screen(l)
        runBlocking { l.attach(listOf(uri)) }; find(By.text(s(R.string.not_connected))); assertEquals(before, screen(l)); assertNull(l.upload.value); file.delete()
    }
    /** Runs a command on the test server, past the app. */
    private fun onServer(c: String): String { val yes = object : com.symo.tap2shell.transport.HostKeyStore, com.symo.tap2shell.transport.Prompter { override fun find(host: String) = emptyList<com.symo.tap2shell.transport.HostKeyInfo>(); override fun replace(key: com.symo.tap2shell.transport.HostKeyInfo) {}; override fun askText(title: String, message: String, secret: Boolean): String? = null; override fun confirmHostKey(key: com.symo.tap2shell.transport.HostKeyInfo, known: List<com.symo.tap2shell.transport.HostKeyInfo>) = true }
        return com.symo.tap2shell.transport.ssh.SshLink(com.symo.tap2shell.transport.Endpoint(HOST, mine.base, com.symo.tap2shell.transport.Credentials(USER, PASS)), com.symo.tap2shell.transport.TransportEnv(yes, yes)).use { it.connect(); it.exec("export LC_ALL=C.UTF-8; $c", 10_000) } }
    private fun keeping(type: Protocol, snippet: Long? = null) = runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { onServer("tmux kill-server; pkill -u $USER mosh-server; true") }; val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS)))
        app.dao.save(Connection(name = "kept", type = type, host = HOST, port = mine.base, identityId = i, keepSession = true, snippetId = snippet, moshCommand = if (type == Protocol.MOSH) "mosh-server new -s -c 256 -p ${mine.base + 4} -l LANG=C.UTF-8 -l LC_ALL=C.UTF-8" else "")) }
    private fun openKept(first: Boolean) { find(By.text("kept")).click(); if (first) { find(By.text(s(R.string.new_host)), 30_000); tap(R.string.trust) }; waitFor("login", 40_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") } }
    /** A key made in the phone: login without a password; with confirmation the system asks for the screen lock first. */
    @Test fun keyInPhone() {
        val lock = android.os.Build.VERSION.SDK_INT >= 30; if (lock) shell("locksettings set-pin 1234")
        try { for (confirm in if (lock) listOf(false, true) else listOf(false)) {
            app.deleteAll(); restartApp(); Thread.sleep(1500); d.openTab(R.string.identities); Thread.sleep(700); find(By.desc(s(R.string.add))).click(); field(R.string.name, "phone"); field(R.string.username, USER)
            if (d.findObject(By.text(s(R.string.generate))) == null) d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 4, 20)
            tap(R.string.generate); tap(R.string.gen_phone); find(By.text(s(R.string.gen_phone_hint))); val sw = find(By.checkable(true).pkg(pkg)); assertEquals(lock, sw.isEnabled); assertEquals(lock, sw.isChecked); if (sw.isChecked && !confirm) sw.click()
            tap(R.string.generate); find(By.textStartsWith("ecdsa-sha2-nistp256 "), 30_000); find(By.desc(s(R.string.save))).click(); find(By.text("phone")); val i = runBlocking { app.dao.allIdentities().single() }; assertNull(i.privateKey); assertNotNull(com.symo.tap2shell.data.PhoneKeys.place(i.phoneKey!!))
            onServer("cp -n ~/.ssh/authorized_keys ~/.ssh/before; echo '${i.publicKey}' >> ~/.ssh/authorized_keys"); runBlocking { app.dao.save(Connection(name = "bykey", host = HOST, port = mine.base, identityId = i.id)) }
            find(By.text(s(R.string.connections))).click(); find(By.text("bykey")).click(); if (d.wait(Until.findObject(By.text(s(R.string.new_host))), 8000) != null) tap(R.string.trust)
            if (confirm) { find(By.text(s(R.string.confirm_key)), 20_000); Thread.sleep(1500); shell("input text 1234"); shell("input keyevent 66") }
            waitFor("login", 30_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }; assertTrue("$confirm", app.logs.lines(app.logs.key(live.connection!!)).value.none { "password" in it && "using" in it })
            onMain { app.sessions.closeAll() } }
            // The key is erased with its identity
            val gone = runBlocking { app.dao.allIdentities().single().phoneKey!! }; runBlocking { app.dao.unlinkConnections(); app.dao.clearConnections() }; restartApp(); Thread.sleep(1500); d.openTab(R.string.identities); Thread.sleep(1000); find(By.text("phone")).click(); find(By.desc(s(R.string.delete))).click(); tap(R.string.delete); waitFor("erased") { com.symo.tap2shell.data.PhoneKeys.place(gone) == null }
        } finally { if (lock) shell("locksettings clear --old 1234"); onServer("[ -f ~/.ssh/before ] && mv ~/.ssh/before ~/.ssh/authorized_keys; true") }
    }

    /** The program keeps running through a drop, a disconnection and a new login; the history is scrolled with a finger. */
    @Test fun sessionIsKeptOnServer() {
        val sn = runBlocking { app.dao.save(com.symo.tap2shell.data.Snippet(name = "v", content = "V=kept-value\necho first-\$((1+1))")) }; keeping(Protocol.SSH, sn); openKept(true); waitFor("command after login") { screen().contains("first-2") }
        type("echo \$V-\$((2+3)); seq 1 300\r"); waitFor("output") { screen().contains("300") }
        val r = bounds(); repeat(3) { d.swipe(r.centerX(), r.top + 200, r.centerX(), r.bottom - 200, 20) }; waitFor("history of tmux") { !screen().lines().any { it.trim() == "300" } }; Thread.sleep(1000); waitFor("back to the prompt") { if (!Regex("\\[\\d+/\\d+]").containsMatchIn(screen())) true else { type("q"); Thread.sleep(700); false } }
        type("clear; kill -9 \$(ps -o ppid= -p \$(tmux display-message -p '#{client_pid}'))\r"); waitFor("the drop was noticed", 20_000) { live.state.value != State.CONNECTED || screen().contains(s(R.string.reconnected)) }
        waitFor("restored", 60_000) { live.state.value == State.CONNECTED && live.transport.kept == com.symo.tap2shell.transport.Kept.RESUMED }; Thread.sleep(1000); type("echo again-\$V\r"); waitFor("the same shell") { screen().contains("again-kept-value") }; assertFalse("the command after login must not run twice", screen().contains("first-2"))
        onMain { app.sessions.closeAll() }; find(By.desc(s(R.string.settings))); openKept(false); waitFor("still the same shell") { screen().contains("again-kept-value") }
        type("exit\r"); find(By.desc(s(R.string.settings)))
    }
    /** The server knows only the certificate authority. The certificate is pasted on the identity screen; one of another key is refused there. */
    @Test fun certificateFromIdentityScreen() {
        fun certify(line: String) = onServer("cd ~/t2s-ca && rm -f u*; echo '$line' > u.pub; ssh-keygen -q -s ca -I t2s -n $USER -V +1h u.pub && cat u-cert.pub").trim()
        onServer("rm -rf ~/t2s-ca; mkdir ~/t2s-ca; ssh-keygen -q -t ed25519 -N '' -f ~/t2s-ca/ca; cp -n ~/.ssh/authorized_keys ~/.ssh/before-ca; echo \"cert-authority \$(cat ~/t2s-ca/ca.pub)\" >> ~/.ssh/authorized_keys")
        try {
            val k = com.symo.tap2shell.transport.ssh.Keys.generate(com.symo.tap2shell.transport.ssh.KeyKind.ED25519, "ui"); val good = certify(k.publicKey!!); val other = certify(com.symo.tap2shell.transport.ssh.Keys.generate(com.symo.tap2shell.transport.ssh.KeyKind.ED25519, "other").publicKey!!); assertTrue(good, "-cert-v01@" in good)
            runBlocking { val i = app.dao.save(com.symo.tap2shell.data.Identity(name = "signed", username = USER, privateKey = com.symo.tap2shell.data.Vault.seal(k.privateKey), publicKey = k.publicKey, fingerprint = k.fingerprint)); app.dao.save(Connection(name = "bycert", host = HOST, port = mine.base, identityId = i)) }
            d.openTab(R.string.identities); Thread.sleep(1000); find(By.text("signed")).click(); val field = By.clazz("android.widget.EditText").hasDescendant(By.text(s(R.string.certificate))); find(By.text(s(R.string.username)))
            repeat(6) { if (!d.hasObject(field)) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(400) } }
            find(field).text = other; find(By.desc(s(R.string.save))).click(); find(By.text(s(R.string.bad_certificate))); find(field).text = good; find(By.desc(s(R.string.save))).click(); waitFor("saved") { runBlocking { app.dao.allIdentities() }.single().certificate == good }
            Thread.sleep(1000); find(By.text(s(R.string.connections))).click(); find(By.text("bycert")).click(); find(By.text(s(R.string.new_host)), 30_000); tap(R.string.trust); waitFor("login", 30_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }
        } finally { onServer("[ -f ~/.ssh/before-ca ] && mv ~/.ssh/before-ca ~/.ssh/authorized_keys; rm -rf ~/t2s-ca; true") }
    }
    /** tmux passes the bell on; a program in it calls the user as in an ordinary session. */
    @Test fun programInTmuxCalls() {
        val m = app.getSystemService(android.app.NotificationManager::class.java); m.cancelAll(); keeping(Protocol.SSH); openKept(true); type("sleep 5; printf '\\a'\r"); Thread.sleep(300); d.pressHome(); waitFor("notification", 20_000) { m.activeNotifications.any { it.id >= 100 } }
        m.activeNotifications.first { it.id >= 100 }.notification.contentIntent.send(); waitFor("the session is shown") { MainActivity.visible && live.host != null }; type("exit\r"); find(By.desc(s(R.string.settings)), 30_000)
    }
    @Test fun moshSessionIsKeptOnServer() {
        keeping(Protocol.MOSH); openKept(true); type("W=mosh-kept; echo a-\$W\r"); waitFor("output") { screen().contains("a-mosh-kept") }
        onMain { app.sessions.closeAll() }; Thread.sleep(1000); onServer("pkill -u $USER mosh-server; true"); find(By.desc(s(R.string.settings))); openKept(false); type("clear; echo b-\$W\r"); waitFor("the same shell") { screen().contains("b-mosh-kept") }; type("exit\r"); find(By.desc(s(R.string.settings)), 30_000)
    }

    /** Mosh carries only the screen, so the file goes over a separate login; Telnet has no way at all. */
    @Test fun attachOverMoshAndLocally() {
        val name = "my ${android.os.Build.VERSION.SDK_INT}.txt"; val file = java.io.File(app.filesDir, name).apply { writeText("over-mosh") }
        runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", type = Protocol.MOSH, host = HOST, port = mine.base, identityId = i, moshCommand = "mosh-server new -s -c 256 -p ${mine.base + 4} -l LANG=C.UTF-8 -l LC_ALL=C.UTF-8")) }
        find(By.text("bench")).click(); find(By.text(s(R.string.new_host)), 30_000); tap(R.string.trust); waitFor("login", 40_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }; val m = live
        fun attach(l: LiveSession, path: String) { onMain { l.terminal.write("cat ") }; runBlocking { l.attach(listOf(android.net.Uri.fromFile(file))) }; waitFor("path", 30_000) { screen(l).replace("\n", "").contains(path) }; Thread.sleep(500); onMain { l.terminal.write("\r") }; waitFor("contents") { screen(l).replace("cat ", "").contains("over-mosh") } }
        attach(m, "cat /home/$USER/.tap2shell/my_"); onMain { m.terminal.write("rm -f ~/.tap2shell/my_*; exit\r") }; waitFor("closed", 30_000) { m.state.value == State.CLOSED }; find(By.desc(s(R.string.settings)))
        openLocal(); val home = java.io.File(app.filesDir, "home").path; attach(live, ".tap2shell/my_"); /* the Android shell shifts a long line sideways */ java.io.File(home, ".tap2shell").deleteRecursively(); file.delete()
    }
    /** A file from the picker and a copied picture arrive on the server, and their paths are typed into the shell. */
    @Test fun attachInTerminal() {
        val tag = "att${android.os.Build.VERSION.SDK_INT}"; val text = "file-${System.nanoTime()}"; shell("rm -f /sdcard/Download/$tag.txt")
        java.io.File(app.getExternalFilesDir(null), tag).writeText(text); shell("cp ${app.getExternalFilesDir(null)}/$tag /sdcard/Download/$tag.txt")
        fun pick() { find(By.desc(s(R.string.attach))).click(); find(By.pkg(java.util.regex.Pattern.compile(".*documentsui")).text("$tag.txt"), 20_000).click() }
        openSsh(); type("rm -f ~/.tap2shell/$tag*; clear; echo ready-$((1 + 1))\r"); waitFor("clean") { screen().contains("ready-2") }
        try {
            type("cat "); pick(); waitFor("path typed", 30_000) { screen().replace("\n", "").contains("cat /home/$USER/.tap2shell/$tag.txt") }; Thread.sleep(300); type("\r"); waitFor("contents") { screen().contains(text) }
            // The same name does not replace the first file
            type("clear; cat "); pick(); waitFor("another name", 30_000) { screen().replace("\n", "").contains("$tag-2.txt") }; Thread.sleep(300); type("\r"); waitFor("contents") { screen().contains(text) }; assertNull(live.upload.value)
            // A copied picture. Before Android 10 the test cannot create one: the app has no right to write to the storage
            if (android.os.Build.VERSION.SDK_INT < 29) return
            val png = byteArrayOf(-119, 80, 78, 71) + ByteArray(5000) { it.toByte() }
            val uri = app.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, android.content.ContentValues().apply { put("_display_name", "$tag.png"); put("mime_type", "image/png") })!!
            try {
                app.contentResolver.openOutputStream(uri)!!.use { it.write(png) }
                onMain { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newUri(app.contentResolver, "picture", uri)) }
                type("clear; wc -c "); Thread.sleep(500); find(By.desc(s(R.string.paste))).click()
                waitFor("picture path", 30_000) { screen().replace("\n", "").contains("/.tap2shell/$tag.png") }; Thread.sleep(300); type("\r"); waitFor("size") { screen().contains("5004 /home") }
            } finally { app.contentResolver.delete(uri, null, null) }
        } finally { type("\u0003rm -f ~/.tap2shell/$tag*\r"); shell("rm -f /sdcard/Download/$tag.txt") }
        exitToMenu()
    }
    /** The keyboard opens late on a slow device and moves the dialog, so a tap must wait until the button stands still. */
    private fun steady(by: BySelector) { var last: android.graphics.Rect? = null; var since = 0L; val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) { val b = runCatching { find(by).visibleBounds }.getOrNull(); if (b == null || b != last) { last = b; since = System.currentTimeMillis() } else if (System.currentTimeMillis() - since > 1500) break; Thread.sleep(150) }
        find(by).click() }
    /** Enters a file name; if the list does not get it, tells everything that was on the screen meanwhile. */
    private fun name(v: String) {
        val edit = By.clazz("android.widget.EditText"); find(edit).text = v; steady(By.text(s(R.string.ok))); val t0 = System.currentTimeMillis(); val seen = LinkedHashSet<String>()
        while (System.currentTimeMillis() - t0 < 15_000) {
            val open = d.hasObject(edit); if (!open && d.hasObject(By.text(v))) return
            val now = runCatching { d.findObjects(By.pkg(pkg).text(java.util.regex.Pattern.compile("(?s).+"))).map { it.text } }.getOrDefault(emptyList()).toString(); if (seen.add(now)) Log.i("T2S", "name $v, dialog $open: $now"); Thread.sleep(100)
        }
        throw AssertionError("no $v; seen: $seen")
    }
    /** On old Android the keyboard may stay after a dialog, and then the first Back only hides it. */
    private fun backTo(by: BySelector) { d.pressBack(); if (d.wait(Until.findObject(by), 4000) == null) { d.pressBack(); find(by) } }
    /** The whole file screen through the system picker: upload, no silent overwrite, download, new folder, rename, delete. */
    @Test fun filesScreenOverScp() = filesScreen(true)
    @Test fun filesScreenOverSftp() = filesScreen(false)
    private fun filesScreen(scp: Boolean) {
        val base = mine.base
        val tag = "t2s-${android.os.Build.VERSION.SDK_INT}-${if (scp) "scp" else "sftp"}"; val local = "$tag.txt"; val text = "file-${System.nanoTime()}"
        val l = SshLink(Endpoint(HOST, base, Credentials(USER, PASS)), Answers().env); l.connect(); val home = "/home/$USER/$tag"; l.exec("rm -rf $home; mkdir $home; mkdir $home/sub", 10_000)
        shell("rm -f /sdcard/Download/$local /sdcard/Download/$tag-two"); java.io.File(app.getExternalFilesDir(null), local).writeText(text); shell("cp ${app.getExternalFilesDir(null)}/$local /sdcard/Download/$local"); assertTrue(shell("cat /sdcard/Download/$local").trim() == text)
        try {
            runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", host = HOST, port = base, identityId = i)) }
            find(By.text("bench")); find(By.desc(s(R.string.more))).click(); find(By.text(s(if (scp) R.string.files_scp else R.string.files))).click(); find(By.text(s(R.string.trust)), 20_000).click(); find(By.text("/home/$USER"), 30_000); find(By.text(tag)).click(); find(By.text(home))
            fun row(name: String, action: Int) { val y = find(By.text(name)).visibleBounds.centerY(); d.findObjects(By.desc(s(R.string.more))).minBy { kotlin.math.abs(it.visibleBounds.centerY() - y) }.click(); find(By.text(s(action))).click() }
            fun pick() { find(By.desc(s(R.string.upload))).click(); find(By.pkg(java.util.regex.Pattern.compile(".*documentsui")).text(local), 20_000).click() }
            pick(); find(By.pkg(pkg).text(local), 20_000); assertEquals(text, l.exec("cat $home/$local", 10_000))
            l.exec("echo -n mine > $home/$local", 10_000); pick(); find(By.text(app.getString(R.string.file_exists, local)), 20_000); assertEquals("overwritten", "mine", l.exec("cat $home/$local", 10_000)); d.wait(Until.gone(By.text(app.getString(R.string.file_exists, local))), 15_000)
            row(local, R.string.rename); name("$tag-two"); assertEquals(setOf("sub", "$tag-two"), l.exec("ls -1 $home", 10_000).trim().lines().toSet())
            shell("rm -f /sdcard/Download/$local /sdcard/Download/$tag-two"); row("$tag-two", R.string.download); saveInPicker()
            waitFor("downloaded", 20_000) { shell("cat /sdcard/Download/$tag-two").trim() == "mine" }; find(By.text(home)); keyboardIsClosed()
            // The same, but the screen is destroyed meanwhile: either the whole file or none, and the app stays usable
            shell("rm -f /sdcard/Download/$tag-two"); row("$tag-two", R.string.download); find(By.pkg(java.util.regex.Pattern.compile(".*documentsui")).text(java.util.regex.Pattern.compile("(?i)save")), 20_000); Thread.sleep(1000); saveAfterLoss()
            assertTrue("an empty file is left", "$tag-two" !in shell("ls /sdcard/Download") || shell("cat /sdcard/Download/$tag-two").trim() == "mine"); find(By.text(home), 20_000)
            // The folder itself may be gone by then
            find(By.text("sub")).click(); find(By.text("$home/sub")); l.exec("rmdir $home/sub", 10_000)
            val same = app.sessions.files.value.single(); loseScreen(); find(By.text("$home/sub")); assertSame("the connection is kept", same, app.sessions.files.value.single())
            // As in a new process: only the name of the folder is left
            val now = activity; onMain { Browsers.closeAll(); now.recreate() }; find(By.text("/home/$USER"), 30_000); assertEquals(1, app.sessions.files.value.size)
            l.exec("mkdir $home/sub", 10_000); find(By.text(tag)).click(); find(By.text(home))
            find(By.desc(s(R.string.new_folder))).click(); name("it's new"); find(By.text("it's new"), 15_000).click(); find(By.text("$home/it's new")); backTo(By.text(home))
            row("it's new", R.string.delete); find(By.text("$home/it's new")); steady(By.clickable(true).hasDescendant(By.text(s(R.string.delete)))); assertTrue(d.wait(Until.gone(By.text("it's new")), 15_000)); find(By.text("sub")); assertFalse("it's new" in l.exec("ls $home", 10_000))
            // The server drops the connection: an error, and the screen can be left
            l.exec("pkill -u $USER -f '[s]shd.*notty' ; true", 10_000)
            val before = app.sessions.files.value.single(); waitFor("drop noticed", 20_000) { !before.link!!.isConnected }; onMain { app.settings.update { it.copy(reconnect = false) } }; find(By.text("sub")).click(); waitFor("not hanging", 25_000) { !d.hasObject(By.clazz("android.widget.ProgressBar")) }; find(By.text(home))
            // With reconnecting on, the same tap restores the connection
            onMain { app.settings.update { it.copy(reconnect = true) } }; Thread.sleep(3500); find(By.text("sub")).click(); find(By.text("$home/sub"), 30_000); assertTrue(before.link!!.isConnected); find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings))); waitFor("closed") { app.sessions.files.value.isEmpty() }
        } finally { shell("rm -f /sdcard/Download/$local /sdcard/Download/$tag-two"); l.close(); SshLink(Endpoint(HOST, base, Credentials(USER, PASS)), Answers().env).use { it.connect(); it.exec("rm -rf $home", 10_000) } }
    }
    /** The server drops the connection in the middle of a big file: the transfer goes on by itself, and the file is the same. */
    @Test fun brokenTransferGoesOnOverSftp() = brokenTransfer(false)
    @Test fun brokenTransferGoesOnOverScp() = brokenTransfer(true)
    private fun brokenTransfer(scp: Boolean) {
        val tag = "cut${android.os.Build.VERSION.SDK_INT}${if (scp) "scp" else "sftp"}"; val home = "/home/$USER/$tag"; val local = "/sdcard/Download/$tag.bin"; val full = 120_000_000L; val docs = java.util.regex.Pattern.compile(".*documentsui")
        onServer("rm -rf $home; mkdir $home; head -c 30000000 /dev/urandom > $home/p; cat $home/p $home/p $home/p $home/p > $home/$tag.bin; rm $home/p"); shell("rm -f $local")
        fun size() = shell("stat -c %s $local").trim().toLongOrNull() ?: 0L
        fun there() = onServer("stat -c %s $home/$tag.bin 2>/dev/null; true").trim().toLongOrNull() ?: 0L
        fun sums() = onServer("md5sum $home/$tag.bin").take(32) to shell("md5sum $local").take(32)
        fun cut(what: String, now: () -> Long) {
            val live = app.sessions.files.value.single(); val old = live.link!!; val t = System.nanoTime(); val first = now(); waitFor("$what goes", 30_000) { now() > 5_000_000 }; val speed = (now() - first) * 1000.0 / (System.nanoTime() - t)
            runCatching { onServer("pkill -u $USER -f '[s]shd.*notty'; true") }; waitFor("$what: drop noticed", 20_000) { !old.isConnected }
            val at = now(); assertTrue("$what ended before the drop: $at", at < full); waitFor("$what: a new connection", 60_000) { live.link !== old && live.link!!.isConnected }; val again = System.nanoTime(); val from = now(); waitFor("$what ends", 240_000) { Thread.sleep(300); now() == full }; android.util.Log.i("T2S", "$tag, $what: $speed MB/s before the drop at $at, ${(full - from) * 1000.0 / (System.nanoTime() - again)} MB/s after")
        }
        try {
            runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = i)) }
            find(By.text("bench")); find(By.desc(s(R.string.more))).click(); find(By.text(s(if (scp) R.string.files_scp else R.string.files))).click(); find(By.text(s(R.string.trust)), 20_000).click(); find(By.text("/home/$USER"), 30_000); find(By.text(tag)).click(); find(By.text(home))
            steadily { find(By.text("$tag.bin")).click() }; saveInPicker(); cut("download") { size() }; waitFor("idle", 30_000) { !d.hasObject(By.clazz("android.widget.ProgressBar")) }; sums().let { (a, b) -> assertEquals("downloaded", a, b) }
            onServer("rm $home/$tag.bin"); find(By.desc(s(R.string.upload))).click(); find(By.pkg(docs).text("$tag.bin"), 20_000).click(); cut("upload") { there() }; find(By.pkg(pkg).text("$tag.bin"), 60_000); sums().let { (a, b) -> assertEquals("uploaded", b, a) }
            assertEquals("one connection", 1, app.sessions.files.value.size); find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings))); waitFor("closed") { app.sessions.files.value.isEmpty() }
        } finally { shell("rm -f $local"); runCatching { onServer("rm -rf $home") } }
    }
    /** A server without the SFTP program: SCP is first in the menu, the SFTP error explains itself and leads to SCP without another login. */
    @Test fun filesOverScpWhenThereIsNoSftp() {
        val port = mine.base + 3; runBlocking { app.dao.save(Connection(name = "bench", host = HOST, port = port)) }
        fun menu(id: Int) { find(By.text("bench")); find(By.desc(s(R.string.more))).click(); val a = find(By.text(s(R.string.files_scp))).visibleBounds.top; assertTrue("SCP must be above SFTP", a < find(By.text(s(R.string.files))).visibleBounds.top); find(By.text(s(id))).click() }
        fun login() { field(R.string.username, USER); tap(R.string.ok); if (d.wait(Until.hasObject(By.text(s(R.string.trust))), 6000)) tap(R.string.trust); find(By.text("$USER@$HOST")); field(R.string.password, PASS); tap(R.string.ok) }
        // Several times: the drop that JSch may cause depends on timing
        repeat(4) { menu(R.string.files); login(); find(By.text(s(R.string.sftp_missing)), 20_000); tap(R.string.ok); find(By.desc(s(R.string.settings))) }
        menu(R.string.files); login(); find(By.text(s(R.string.sftp_missing)), 20_000); assertEquals("the connection is kept", 1, app.sessions.files.value.size)
        find(By.text(s(R.string.use_scp))).click(); find(By.text("/home/$USER"), 20_000); assertFalse("asked for the password again", d.hasObject(By.text(s(R.string.password))))
        find(By.text("..")).click(); find(By.text(USER)); find(By.text("/home")); find(By.text(USER)).click(); find(By.text("/home/$USER"))
        find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings))); waitFor("disconnected") { app.sessions.files.value.isEmpty() }
        menu(R.string.files_scp); login(); find(By.text("/home/$USER"), 20_000); find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings)))
        val log = app.logs.lines(app.logs.key(runBlocking { app.dao.allConnections().single() })).value.joinToString("\n"); assertTrue(log, "SFTP: failed: There is no SFTP program" in log && "SCP: opening" in log)
        // The log can be opened from the error
        menu(R.string.files); login(); find(By.text(s(R.string.sftp_missing)), 20_000); find(By.text(s(R.string.conn_log))).click(); find(By.textContains("SFTP: failed:")); waitFor("disconnected") { app.sessions.files.value.isEmpty() }
    }
    /** The button in the notification opens the app with a question instead of dropping everything at once. */
    @Test fun disconnectAllIsConfirmed() {
        val button = By.text(java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(s(R.string.disconnect_all)), java.util.regex.Pattern.CASE_INSENSITIVE)); val sure = By.text(s(R.string.disconnect_all_sure)); val yes = By.clickable(true).hasDescendant(By.text(s(R.string.disconnect_all)))
        openLocal(); d.pressBack(); find(By.desc(s(R.string.settings))); openLocal(); assertEquals(2, app.sessions.activeCount)
        fun press() { d.pressHome(); Thread.sleep(1000); d.openNotification()
            // Next to other notifications ours is collapsed, and the button is hidden until it is expanded
            val row = find(By.textContains(app.resources.getQuantityString(R.plurals.active, 2, 2))).visibleBounds.centerY()
            if (d.wait(Until.findObject(button), 2000) == null) d.findObjects(By.desc("Expand")).minBy { kotlin.math.abs(it.visibleBounds.centerY() - row) }.click()
            find(button).click(); find(sure, 20_000)
        }
        press(); assertEquals("nothing is dropped before the answer", 2, app.sessions.activeCount); find(By.text(s(R.string.cancel))).click(); Thread.sleep(700); assertEquals(2, app.sessions.activeCount); assertFalse(d.hasObject(sure))
        press(); find(yes).click(); waitFor("all disconnected") { app.sessions.activeCount == 0 }; find(By.desc(s(R.string.settings))); assertFalse(d.hasObject(sure))
    }
    /** Disconnecting asks first, everywhere; removing a finished session does not. */
    @Test fun disconnectIsConfirmed() {
        openLocal(); val first = live; val x = By.pkg(pkg).desc(s(R.string.disconnect)); val sure = By.textContains(s(R.string.disconnect_sure))
        find(x).click(); find(sure); find(By.text(s(R.string.cancel))).click(); Thread.sleep(500); assertEquals(State.CONNECTED, first.state.value); assertNotNull(first.view)
        d.pressBack(); find(By.desc(s(R.string.settings))); find(x).click(); find(sure); find(By.text(s(R.string.cancel))).click(); Thread.sleep(500); assertEquals(State.CONNECTED, first.state.value)
        find(x).click(); find(sure); find(By.clickable(true).hasDescendant(By.text(s(R.string.disconnect)))).click(); waitFor("removed from the list") { app.sessions.terminals.value.isEmpty() }; Thread.sleep(500)
        openLocal(); find(x).click(); find(sure); find(By.clickable(true).hasDescendant(By.text(s(R.string.disconnect)))).click(); waitFor("disconnected") { app.sessions.terminals.value.isEmpty() }; find(By.desc(s(R.string.settings)))
        openLocal(); Thread.sleep(500); exitToMenu(); find(x).click(); waitFor("removed without a question") { app.sessions.terminals.value.isEmpty() }
    }
    /** There is no button for it on the main screen: it is an ordinary connection. */
    @Test fun localShellIsAddedAsConnection() {
        assertFalse(d.hasObject(By.desc(s(R.string.local_shell)))); find(By.desc(s(R.string.add))).click(); find(By.text("SSH")).click(); find(By.text(s(R.string.local_shell))).click()
        find(By.desc(s(R.string.save))).click(); find(By.desc(s(R.string.settings))); assertEquals(Protocol.LOCAL, runBlocking { app.dao.allConnections() }.single().type); openLocal()
    }
    @Test fun ownDnsServers() {
        FakeDns(mapOf("bench.t2s.test" to HOST)).use { dns ->
            find(By.desc(s(R.string.settings))).click(); repeat(15) { if (!d.hasObject(By.text(s(R.string.dns_servers)))) { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25); Thread.sleep(300) } }
            field(R.string.dns_servers, "dns.google"); Thread.sleep(500); assertEquals("names are not accepted", "", app.settings.prefs.value.dns); val at = "127.0.0.1:${dns.port}"
            find(By.clazz("android.widget.EditText").text("dns.google")).text = at; waitFor("saved") { app.settings.prefs.value.dns == at }; find(By.desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings)))
            runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.save(Connection(name = "byname", host = "bench.t2s.test", port = mine.base, identityId = i)); app.dao.save(Connection(name = "unknown", host = "nowhere.t2s.test", identityId = i)) }
            find(By.text("byname")).click(); find(By.text(s(R.string.new_host))); tap(R.string.trust); waitFor("login", 30_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }; Thread.sleep(500); exitToMenu()
            find(By.text("unknown")).click(); waitFor("explained") { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CLOSED && screen().replace("\n", "").contains(s(R.string.dns_not_found)) }
        }
    }

    /** The choice is saved, takes effect, explains itself, and is hidden for hosts behind a jump host. */
    @Test fun ipVersionOfConnection() {
        val c = runBlocking { val i = app.dao.save(Identity(name = "t", username = USER, password = Vault.seal(PASS))); app.dao.connection(app.dao.save(Connection(name = "bench", host = HOST, port = mine.base, identityId = i)))!! }
        fun edit() { steadily { find(By.text("bench")).longClick() }; find(By.text(s(R.string.address))) }
        edit(); find(By.text(s(R.string.ip_auto))).click(); find(By.text(s(R.string.ip_v6))).click(); find(By.desc(s(R.string.save))).click()
        waitFor("saved") { runBlocking { app.dao.connection(c.id) }!!.family == IpFamily.V6 }; find(By.desc(s(R.string.settings)))
        find(By.text("bench")).click(); waitFor("explained") { app.sessions.terminals.value.lastOrNull()?.state?.value == State.CLOSED && screen().replace("\n", "").contains(s(R.string.no_ipv6)) }
        onMain { app.sessions.closeAll() }; runBlocking { app.dao.save(c.copy(family = IpFamily.V4)) }; restartApp()
        find(By.text("bench")).click(); find(By.text(s(R.string.new_host))); tap(R.string.trust); waitFor("login over IPv4", 30_000) { app.sessions.terminals.value.isNotEmpty() && live.state.value == State.CONNECTED && screen().contains("$") }
        onMain { app.sessions.closeAll() }; runBlocking { val j = app.dao.save(Connection(name = "jump", host = "j")); app.dao.save(c.copy(viaId = j)) }; restartApp()
        edit(); find(By.text(s(R.string.address))); assertFalse(d.hasObject(By.text(s(R.string.ip_version))))
    }

    /** The visible part, not the buffer: at the bottom the screen follows the output, in the history the text stays in place. */
    @Test fun outputIsFollowedAtBottomAndHeldInHistory() {
        openLocal(); fun top() = onMain { live.view!!.topRow }
        fun visible() = onMain { val e = live.terminal.emulator!!; val t = live.view!!.topRow; e.screen.getSelectedText(0, t, e.mColumns, t + e.mRows - 1) }
        type("seq 1 300; echo end-$((40 + 2))\r"); waitFor("output") { screen().contains("end-42") }; Thread.sleep(300)
        assertEquals("the screen did not follow the output", 0, top()); assertTrue(visible().contains("end-42"))
        type("for i in 1 2 3 4 5 6 7 8; do sleep 0.4; echo later-\$i; done\r"); val r = bounds(); d.swipe(r.centerX(), r.centerY() - 300, r.centerX(), r.centerY() + 300, 20); Thread.sleep(900)
        val held = visible(); assertTrue("scrolled", top() < 0); waitFor("new lines") { screen().contains("later-8\n") }; assertEquals("the text in the history moved", held, visible())
        find(By.text("End")).click(); waitFor("a key returns to the bottom") { top() == 0 }
    }

    /** The language changes at once, reaches the notification, keeps the session alive and is saved. */
    @Test fun languages() {
        val word = mapOf("id" to "Setelan", "de" to "Einstellungen", "en" to "Settings", "es" to "Ajustes", "fr" to "Paramètres", "it" to "Impostazioni", "nl" to "Instellingen", "pl" to "Ustawienia", "pt" to "Configurações",
            "vi" to "Cài đặt", "tr" to "Ayarlar", "be" to "Налады", "ru" to "Настройки", "uk" to "Налаштування", "zh" to "设置", "ja" to "設定", "ko" to "설정")
        assertEquals(Languages.all.map { it.first }.toSet(), word.keys)
        onMain { app.settings.update { it.copy(blockScreenshots = false) } }
        openLocal(); type("echo kept-$((40 + 2))\r"); waitFor("output") { screen().contains("kept-42") }; val session = live
        find(By.pkg(pkg).desc(s(R.string.back))).click(); val system = s(R.string.settings); find(By.desc(system)).click()
        fun pick(label: String, item: String) {
            val r = d.wait(Until.findObject(By.scrollable(true)), 5000)
            repeat(12) { if (!d.hasObject(By.text(label))) { r.setGestureMargin(300); runCatching { d.swipe(d.displayWidth / 2, d.displayHeight * 3 / 4, d.displayWidth / 2, d.displayHeight / 3, 25) }; Thread.sleep(400) } }
            find(By.text(label)).click(); Thread.sleep(500)
            repeat(12) { if (!d.hasObject(By.text(item))) { d.findObjects(By.scrollable(true)).firstOrNull { !it.hasObject(By.text(label)) }?.visibleBounds?.let { b -> d.swipe(b.centerX(), b.bottom - 60, b.centerX(), b.centerY(), 30) }; Thread.sleep(400) } }
            find(By.text(item)).click()
        }
        // By hand, through the list
        pick(s(R.string.language), "Deutsch"); find(By.text("Einstellungen")); waitFor("translation outside the window") { s(R.string.settings) == "Einstellungen" }
        waitFor("notification") { shell("dumpsys notification --noredact").contains("1 aktive Verbindung") }
        pick("Sprache", "日本語"); find(By.text("設定"))
        // The others take the same path as the list
        val dir = app.getExternalFilesDir(null)!!
        for ((code, _) in Languages.all) {
            onMain { Languages.choose(androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first() as MainActivity, code) }
            find(By.text(word.getValue(code))); assertEquals(code, Languages.chosen(app)); waitFor("$code outside the window") { s(R.string.settings) == word.getValue(code) }
            Thread.sleep(300); d.takeScreenshot(java.io.File(dir, "set-$code.png"))
            find(By.pkg(pkg).desc(s(R.string.back))).click(); find(By.desc(s(R.string.settings))); Thread.sleep(300); d.takeScreenshot(java.io.File(dir, "home-$code.png")); find(By.desc(s(R.string.settings))).click(); find(By.text(word.getValue(code)))
            waitFor("window $code") { onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).isNotEmpty() } }
        }
        onMain { Languages.choose(androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first() as MainActivity, "") }
        find(By.text(system)); assertEquals("", Languages.chosen(app))
        assertEquals("the session survived", State.CONNECTED, session.state.value); onMain { session.terminal.write("echo still-$((50 + 1))\r") }; waitFor("the session works") { screen(session).contains("still-51") }
    }

    /** The keys and their order are as in JuiceSSH, and the keys really send their input. */
    @Test fun extraKeysLikeOriginal() {
        openLocal()
        fun row(vararg k: String) = k.map { find(By.text(it)).visibleCenter }.also { l -> assertTrue("one row: ${k.toList()}", l.all { kotlin.math.abs(it.y - l[0].y) < 8 }); assertEquals("order: ${k.toList()}", l.sortedBy { it.x }, l) }
        val top = row("Esc", "/", "|", "-", "Home", "↑", "End", "PgUp", "Fn"); val low = row("Tab", "Ctrl", "Alt", "←", "↓", "→", "PgDn")
        assertTrue("↑ above ↓", kotlin.math.abs(top[5].x - low[4].x) < 8 && top[5].y < low[4].y)
        type("cat -v\r"); Thread.sleep(500)
        for (k in listOf("/", "|", "-", "Esc", "Home", "↑", "End", "PgUp", "PgDn")) find(By.text(k)).click()
        d.pressEnter(); waitFor("keys of the first page: ${screen()}") { Regex("""/\|-\^\[(\^\[\S+){5}""").containsMatchIn(screen().replace("\n", "")) }
        find(By.text("Fn")).click(); val f = row("F1", "F2", "F3", "F4", "F5", "F6"); assertTrue(row("F7", "F8", "F9", "F10", "F11", "F12")[0].y > f[0].y)
        find(By.text("F5")).click(); find(By.text("F12")).click(); d.pressEnter(); waitFor("F5 and F12: ${screen()}") { screen().contains("^[[15~^[[24~") }
        d.findObjects(By.pkg(pkg).desc(s(R.string.back))).maxBy { it.visibleCenter.y }.click(); find(By.text("Ctrl")).click(); d.pressKeyCode(KeyEvent.KEYCODE_C)
        // Holding a key repeats it
        val c = find(By.text("-")).visibleCenter; d.swipe(c.x, c.y, c.x, c.y, 200); waitFor("repeat") { screen().contains("------") }
    }

    /** A hardware keyboard works at once, without touching the terminal, and after the panel buttons. */
    @Test fun hardwareKeyboardWorksWithoutTouch() {
        openLocal(); waitFor("focus on the terminal") { onMain { live.view!!.hasFocus() } }
        shell("input text echo%shw-ok"); waitFor("text from the keyboard") { screen().contains("echo hw-ok") }; d.pressEnter(); waitFor("input from the keyboard") { screen().contains("\nhw-ok") }
        type("sleep 60\r"); Thread.sleep(500); find(By.text("Ctrl")).click(); d.pressKeyCode(KeyEvent.KEYCODE_C)
        type("echo after-$((1 + 1))\r"); waitFor("CTRL+C interrupted the command") { screen().contains("\nafter-2") }
    }

    /** Bug 2 of the original app: the interface stopped responding when scrolling. */
    /** The history is full, so every new line drops the oldest one, along with the selection; the reader must not end up at the bottom. */
    @Test fun selectionInFullHistoryKeepsPosition() {
        openLocal(); type("seq 1 9000\r"); waitFor("full history", 60_000) { screen().contains("\n9000\n") }; val v = live.view!!; val r = bounds()
        onMain { v.topRow = -live.terminal.emulator!!.screen.activeTranscriptRows; v.invalidate() }; val top = onMain { v.topRow }; assertTrue("$top", top < -4000)
        waitFor("selection", 30_000) { d.swipe(r.centerX(), r.top + 300, r.centerX(), r.top + 300, 200); Thread.sleep(500); onMain { v.isSelectingText } }; assertEquals(top, onMain { v.topRow })
        onMain { live.terminal.write("seq 1 300\r") }; waitFor("the selected text is gone") { onMain { !v.isSelectingText } }; Thread.sleep(1500); val now = onMain { v.topRow }; assertTrue("was $top, now $now", now < -4000)
    }

    @Test fun uiStaysResponsiveWhileScrollingUnderHeavyOutput() {
        openLocal(); type("while true; do echo flood-\$RANDOM-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa; done\r"); Thread.sleep(1500)
        var run = true
        // On an overloaded machine a slow swipe turns into a long press; opening the selection toolbar is not scrolling.
        var selecting = false; fun touched(m: String): Boolean { val now = live.view?.isSelectingText == true; val t = now || selecting || "GestureHandler" in m; selecting = now; return t }
        // Long messages of the main thread: total time, CPU time, and the stack at the moment of the pause
        val cpu = AtomicLong(); val heavy = AtomicLong(); val began = AtomicLong(); val main = android.os.Looper.getMainLooper()
        onMain { var c0 = 0L; main.setMessageLogging { m -> val c = android.os.SystemClock.currentThreadTimeMillis(); if (m.startsWith(">")) { c0 = c; began.set(System.nanoTime()) } else { if (!touched(m)) { cpu.accumulateAndGet(c - c0, ::maxOf); if (c - c0 >= 100) heavy.incrementAndGet() }; val ms = (System.nanoTime() - began.getAndSet(0)) / 1_000_000; if (ms in 101..60_000) android.util.Log.i("T2S", "$ms ms, of which CPU ${c - c0} ms: ${m.takeLast(110)}") } } }
        thread(isDaemon = true) { var seen = 0L; while (run) { val b = began.get(); if (b != 0L && b != seen && System.nanoTime() - b > 200_000_000) { seen = b; android.util.Log.i("T2S", "STACK ${main.thread.state} " + main.thread.stackTrace.take(9).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }) }; Thread.sleep(20) } }
        val r = bounds(); val worst = AtomicLong()
        val w = thread { while (run) { val t = System.nanoTime(); onMain { }; worst.accumulateAndGet((System.nanoTime() - t) / 1_000_000, ::maxOf); Thread.sleep(20) } }
        val rows = ArrayList<Int>()
        repeat(30) { i -> d.swipe(r.centerX(), if (i % 3 != 0) r.top + 200 else r.bottom - 200, r.centerX(), if (i % 3 != 0) r.bottom - 200 else r.top + 200, 5); rows += onMain { live.view!!.topRow } }
        val top = onMain { live.view!!.topRow }; android.util.Log.i("T2S", "top rows: $rows, now $top"); assertTrue("output reset the scroll position: $rows, now $top", top < 0)
        run = false; w.join(); onMain { android.os.Looper.getMainLooper().setMessageLogging(null) }; android.util.Log.i("T2S", "worst delay of the main thread: ${worst.get()} ms")
        // Total time also depends on the software rendering of the emulator, while CPU time depends only on our code.
        android.util.Log.i("T2S", "heaviest operation: ${cpu.get()} ms of CPU"); assertTrue("${heavy.get()} operations took up to ${cpu.get()} ms of CPU", heavy.get() <= 1 && cpu.get() < 300) // one may coincide with a garbage collection
        assertTrue("the main thread was blocked for ${worst.get()} ms", worst.get() < 3000)
        find(By.text("Ctrl")).click(); Thread.sleep(500); d.pressKeyCode(KeyEvent.KEYCODE_C); Thread.sleep(500) // a busy main thread may handle a key sooner than a tap
        type("echo alive-$((1 + 1))\r"); waitFor("reply after scrolling") { screen().contains("\nalive-2") }
        find(By.desc(s(R.string.back))).click(); find(By.text(s(R.string.active_sessions)))
    }

    /** A red screen must show up in Recents only when both the switch and the lock are off; screenshots keep working either way. */
    @Test fun recentsPreview() {
        onMain { app.settings.update { it.copy(blockScreenshots = false) } }; openLocal(); type("printf '\\033[41m\\033[2J'; sleep 1000\r")
        fun red(): Double { val b = (ui.takeScreenshot() ?: return 0.0).copy(android.graphics.Bitmap.Config.ARGB_8888, false); var n = 0; var all = 0
            for (x in 0 until b.width step 9) for (y in 0 until b.height step 9) { all++; val c = b.getPixel(x, y); if (Color.red(c) > 140 && Color.green(c) < 60 && Color.blue(c) < 60) n++ }; return n.toDouble() / all }
        // Recents may open late: wait for a picture that must be there, and look several times for one that must not
        fun seen(hidden: Boolean): Double { var m = 0.0; repeat(if (hidden) 4 else 12) { m = maxOf(m, red()); if (m > 0.1) return m; Thread.sleep(800) }; return m }
        fun recents(hidden: Boolean, f: (Prefs) -> Prefs) {
            onMain { app.settings.update(f) }; Thread.sleep(1500); val normal = red(); assertTrue("screenshots must work: $normal", normal > 0.4)
            d.pressHome(); Thread.sleep(2500); d.pressRecentApps(); Thread.sleep(3500); val r = seen(hidden)
            java.io.File(app.getExternalFilesDir(null), "recents-${if (hidden) "hidden" else "shown"}.png").outputStream().use { ui.takeScreenshot()!!.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
            assertTrue("preview, hidden=$hidden: $r", if (hidden) r < 0.001 else r > 0.1)
            // Straight from the app: newer systems show the live window here, without pausing the activity
            d.pressHome(); Thread.sleep(1000); app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("terminal") { live.view != null && red() > 0.4 }
            d.pressRecentApps(); Thread.sleep(3500); val direct = seen(hidden); assertTrue("live window, hidden=$hidden: $direct", if (hidden) direct < 0.001 else direct > 0.1)
            d.pressHome(); Thread.sleep(1000); app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("back in the terminal") { live.view != null && red() > 0.25 }; Thread.sleep(1500); assertFalse("returning opened the keyboard", imeShown())
        }
        recents(false) { it.copy(hideRecents = false) }; recents(true) { it.copy(hideRecents = true) }; recents(false) { it.copy(hideRecents = false) }
        // A menu of the app itself takes the focus too, but must not cover anything
        onMain { app.settings.update { it.copy(hideRecents = true) } }; find(By.desc(s(R.string.snippets))).click(); find(By.text(s(R.string.no_snippets))); Thread.sleep(700); assertFalse(ScreenGuard.covered); assertTrue(red() > 0.4)
        // With screenshots blocked they are black either way, so check the cover itself. The open menu must be covered too
        onMain { app.settings.update { it.copy(blockScreenshots = true) } }; d.pressRecentApps(); waitFor("covered") { ScreenGuard.covered || !MainActivity.visible }
        d.pressHome(); Thread.sleep(1000); app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); 
        // A slow system may handle the Home key after the request to open the app: ask again
        var asked = System.currentTimeMillis(); waitFor("uncovered", 30_000) { if (!MainActivity.visible && System.currentTimeMillis() - asked > 8000) { asked = System.currentTimeMillis(); app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; !ScreenGuard.covered && MainActivity.visible }
        assertTrue("hidden by default", Prefs().hideRecents); assertTrue("the lock hides it too", ScreenGuard.hidesRecents(Prefs(hideRecents = false, blockScreenshots = false, hideFromAccessibility = false, lock = true)))
    }
    @Test fun screenshotAndAccessibilityGuard() {
        onMain { app.settings.update { it.copy(terminalTheme = "light", speakTerminal = true) } }; openLocal(); type("echo SECRET\r"); waitFor("output") { screen().contains("SECRET") }
        fun black(): Boolean { val b = ui.takeScreenshot() ?: return true; val c = b.copy(android.graphics.Bitmap.Config.ARGB_8888, false); return (0 until 400).all { c.getPixel((it * 37) % c.width, c.height / 6 + (it * 53) % (c.height * 2 / 3)) == Color.BLACK } }
        assertTrue("screenshots must be blocked by default", black()); onMain { app.settings.update { it.copy(blockScreenshots = false) } }; Thread.sleep(1200)
        assertFalse("screenshots must work without protection", black()); assertNotNull(d.findObject(By.text("Ctrl"))); assertNotNull(d.findObject(By.descContains("SECRET")))
        onMain { app.settings.update { it.copy(blockScreenshots = true) } }; Thread.sleep(1200)
        assertTrue("the screenshot was not blocked", black()); assertNotNull("the tree must remain", d.findObject(By.text("Ctrl")))
        onMain { app.settings.update { it.copy(blockScreenshots = false, hideFromAccessibility = true) } }; Thread.sleep(1200)
        assertTrue(black()); assertNull("the content is visible to services", d.findObject(By.text("Ctrl"))); assertNull(d.findObject(By.descContains("SECRET")))
        assertNull("the menu window must be protected too", run { val c = bounds(); d.click(c.width() * 3 / 4 + 20, c.top - 60); Thread.sleep(700); d.findObject(By.text(s(R.string.no_snippets))) }); d.pressBack()
        onMain { app.settings.update { it.copy(hideFromAccessibility = false) } }; Thread.sleep(1200)
        assertFalse(black()); assertNotNull(d.findObject(By.text("Ctrl")))
    }

    @Test fun pinLock() {
        onMain { app.settings.setPin("1234"); app.settings.update { it.copy(lock = true, lockAfterSec = 0) } }
        d.pressHome(); waitFor("app in the background") { !MainActivity.visible }; app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        find(By.text(s(R.string.unlock))); assertNull(d.findObject(By.text(s(R.string.connections))))
        field(R.string.pin, "9999"); tap(R.string.unlock); find(By.text(s(R.string.pin_wrong))); field(R.string.pin, "1234"); tap(R.string.unlock)
        find(By.text(s(R.string.connections)))
    }
}
fun App.deleteAll() = runBlocking {
    val db = Db.open(app); db.clearAllTables(); db.close()
}
