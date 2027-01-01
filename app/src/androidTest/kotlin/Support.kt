package com.symo.tap2shell

import android.app.UiAutomation
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.symo.tap2shell.transport.*
import org.junit.Assert.*
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

val inst get() = InstrumentationRegistry.getInstrumentation()
/** Without FLAG_DONT_SUPPRESS… the system would turn off other services; only the tree matters here. */
val ui: UiAutomation get() = inst.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
private val args get() = InstrumentationRegistry.getArguments()
fun key(name: String): ByteArray = Base64.getDecoder().decode(args.getString(name)!!)
const val HOST = "10.0.2.2"
const val USER = "tester"; const val PASS = "t2s-pass"

class Server(val name: String, val base: Int)
/** The servers of testbed/matrix.sh; the argument servers=trixie,lenny limits the list. */
val servers = listOf("lenny", "wheezy", "jessie", "stretch", "buster", "bullseye", "bookworm", "trixie").mapIndexed { i, n -> Server(n, 42000 + i * 10) }
    .filter { s -> args.getString("servers")?.split(',')?.contains(s.name) ?: true }

fun grant() {
    val l = buildList { if (Build.VERSION.SDK_INT >= 33) add("android.permission.POST_NOTIFICATIONS"); if (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK") }
    l.forEach { ui.grantRuntimePermission(app.packageName, it) }
}
fun shell(cmd: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { String(it.readBytes()) }

fun waitFor(what: String, ms: Long = 15_000, f: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (!f()) { if (System.currentTimeMillis() > end) fail("timed out: $what"); Thread.sleep(50) }
}
fun <T> onMain(f: () -> T): T { val r = CompletableFuture<T>(); Handler(Looper.getMainLooper()).post { try { r.complete(f()) } catch (e: Throwable) { r.completeExceptionally(e) } }; return r.get(20, TimeUnit.SECONDS) }

/** Old Android sometimes keeps showing tests an outdated screen. Setting the service info drops that cache. */
/** Repeats an action whose object vanished while the screens were changing. */
fun <T> steadily(f: () -> T): T { repeat(4) { try { return f() } catch (_: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(300) } }; return f() }
fun androidx.test.uiautomator.UiDevice.findFresh(by: androidx.test.uiautomator.BySelector, ms: Long): androidx.test.uiautomator.UiObject2 {
    val u = androidx.test.uiautomator.Until.findObject(by); wait(u, ms / 2)?.let { o -> Thread.sleep(60); try { o.visibleBounds; return o } catch (_: androidx.test.uiautomator.StaleObjectException) {} } // of a screen that is leaving
    android.util.Log.i("T2S", "refreshing the screen for $by"); runCatching { ui.serviceInfo = ui.serviceInfo }
    wait(u, ms - ms / 2)?.let { return it }
    // Android 17 may ask about wireless debugging, which Shizuku turns on, over the app at any moment
    val sys = androidx.test.uiautomator.By.pkg("com.android.systemui")
    if (hasObject(sys.textStartsWith("Allow wireless debugging"))) { runCatching { findObject(androidx.test.uiautomator.By.pkg("com.android.systemui").text("Cancel"))?.click() }; Thread.sleep(700); wait(u, ms)?.let { return it } }
    throw AssertionError("not on screen: $by")
}

class Answers(private val password: String? = PASS) : Prompter, HostKeyStore {
    val asked = ArrayList<String>(); private val keys = HashMap<String, HostKeyInfo>()
    override fun askText(title: String, message: String, secret: Boolean): String? { synchronized(asked) { asked += message }; return password }
    override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>) = known.isEmpty()
    override fun find(host: String) = listOfNotNull(keys[host])
    override fun replace(key: HostKeyInfo) { keys[key.host] = key }
    val log = java.util.Collections.synchronizedList(ArrayList<String>())
    val env get() = TransportEnv(this, this, { log += it })
}

/** A terminal without a screen: collects the output of the transport. */
class Probe(private val t: TerminalTransport) : TerminalTransport.Sink {
    private val buf = StringBuilder(); val closed = CompletableFuture<Pair<Int, String?>>()
    val text get() = synchronized(buf) { buf.toString() }
    override fun onData(data: ByteArray, offset: Int, length: Int) { synchronized(buf) { buf.append(String(data, offset, length)) } }
    override fun onClosed(exitCode: Int, error: String?) { closed.complete(exitCode to error) }
    fun start(c: Int = 80, r: Int = 24) = apply { t.start(PtySize(c, r), this) }
    fun type(s: String) = s.toByteArray().let { t.write(it, 0, it.size) }
    fun expect(s: String, ms: Long = 15_000) = try { waitFor("\"$s\"", ms) { s in text } } catch (e: AssertionError) { throw AssertionError("${e.message}; received: ${text.takeLast(400)}; closed: ${closed.getNow(null)}") }
}

/** [::1]:[port] -> the same service of the test server over IPv4. */
class TcpRelay(target: Int) : java.io.Closeable {
    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("::1")); val port get() = server.localPort
    init { bg { while (true) { val a = server.accept(); val b = java.net.Socket(HOST, target)
        for ((x, y) in listOf(a to b, b to a)) bg { try { x.getInputStream().copyTo(y.getOutputStream()) } finally { a.close(); b.close() } } } } }
    override fun close() = server.close()
}
/** The same for the UDP of Mosh; the port must match because mosh-server reports it. */
class UdpRelay(port: Int) : java.io.Closeable {
    private val a = java.net.DatagramSocket(port, java.net.InetAddress.getByName("::1")); private val b = java.net.DatagramSocket(); @Volatile private var peer: java.net.SocketAddress? = null
    private fun pump(from: java.net.DatagramSocket, to: java.net.DatagramSocket, dst: () -> java.net.SocketAddress?) = bg { val buf = ByteArray(65536)
        while (true) { val p = java.net.DatagramPacket(buf, buf.size); from.receive(p); if (from === a) peer = p.socketAddress; dst()?.let { to.send(java.net.DatagramPacket(buf, p.length, it)) } } }
    init { val server = java.net.InetSocketAddress(HOST, port); pump(a, b) { server }; pump(b, a) { peer } }
    override fun close() { a.close(); b.close() }
}
private fun bg(f: () -> Unit) { kotlin.concurrent.thread(isDaemon = true) { runCatching(f) } }

/** Answers A queries for the given names; the rest do not exist. */
class FakeDns(private val names: Map<String, String>) : java.io.Closeable {
    private val s = java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")); val port get() = s.localPort
    init { bg { while (true) { val p = java.net.DatagramPacket(ByteArray(1500), 1500); s.receive(p); val q = p.data.copyOf(p.length)
        var i = 12; val l = ArrayList<String>(); while (q[i] > 0) { l += String(q, i + 1, q[i].toInt()); i += q[i] + 1 }
        val ip = names[l.joinToString(".")]; val a = if (ip != null && q[i + 2].toInt() == 1) java.net.InetAddress.getByName(ip).address else null
        q[2] = 0x81.toByte(); q[3] = (if (ip == null) 0x83 else 0x80).toByte(); if (a != null) q[7] = 1
        val r = if (a == null) q else q + byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4) + a; s.send(java.net.DatagramPacket(r, r.size, p.socketAddress)) } } }
    override fun close() = s.close()
}

/** Opens a new local shell from the main screen, adding the connection if needed. */
fun androidx.test.uiautomator.UiDevice.openLocalShell() {
    val name = app.getString(R.string.local_shell); val text = androidx.test.uiautomator.By.text(name)
    kotlinx.coroutines.runBlocking { if (app.dao.allConnections().none { it.type == Protocol.LOCAL }) app.dao.save(com.symo.tap2shell.data.Connection(name = name, type = Protocol.LOCAL, port = 0)) }
    // Its row has two such texts and comes after the active sessions
    waitFor("the local shell in the list") { findObjects(text).size >= app.sessions.terminals.value.count { it.title == name } + 2 }
    // The list may move under the finger when an active session disappears, so check that the tap has worked
    val before = app.sessions.terminals.value.size
    repeat(3) { findObjects(text).lastOrNull()?.click(); val end = System.currentTimeMillis() + 5000; while (System.currentTimeMillis() < end) { if (app.sessions.terminals.value.size != before || app.sessions.terminals.value.any { it.state.value != State.CLOSED && it.title == name }) return; Thread.sleep(100) } }
}

/** On failure, saves a screenshot and the view hierarchy to /sdcard/Android/data/<package>/files. */
class Snapshot(private val after: () -> Unit = {}) : org.junit.rules.TestWatcher() {
    /** An @After method would run before the snapshot. */
    override fun finished(t: org.junit.runner.Description) = after()
    override fun failed(e: Throwable, t: org.junit.runner.Description) { runCatching {
        onMain { app.settings.update { it.copy(blockScreenshots = false, hideFromAccessibility = false) } }; Thread.sleep(800)
        val dir = app.getExternalFilesDir(null)!!; val d = androidx.test.uiautomator.UiDevice.getInstance(inst); d.takeScreenshot(java.io.File(dir, t.methodName + ".png")); d.dumpWindowHierarchy(java.io.File(dir, t.methodName + ".xml"))
        val logs = kotlinx.coroutines.runBlocking { app.dao.allConnections() }.joinToString("\n") { "== ${it.title}\n" + app.logs.lines(app.logs.key(it)).value.joinToString("\n") }
        java.io.File(dir, t.methodName + ".log").writeText(logs + onMain { app.sessions.terminals.value.joinToString("") { "\n== screen ${it.title} ${it.state.value}\n" + it.terminal.emulator?.screen?.transcriptText.orEmpty().takeLast(1500) } })
    } }
}

/** Opens the app anew and waits for the new window: the old one looks the same, and a tap there would be lost. */
fun restartApp() {
    fun windows() = onMain { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().let { m -> listOf(androidx.test.runner.lifecycle.Stage.RESUMED, androidx.test.runner.lifecycle.Stage.PAUSED, androidx.test.runner.lifecycle.Stage.STOPPED, androidx.test.runner.lifecycle.Stage.STARTED, androidx.test.runner.lifecycle.Stage.CREATED).flatMap { m.getActivitiesInStage(it) } }.filterIsInstance<MainActivity>() }
    onMain { if (!app.settings.prefs.value.lock) app.lock.locked.value = false } // left by a test of the lock
    val old = windows().toSet(); app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
    waitFor("a new window", 60_000) { windows().any { it !in old && it.window.decorView.isLaidOut } && windows().none { it in old && it.hasWindowFocus() } }
    // A window that is drawn may still get no touches for seconds. Its own dialog may have the focus instead; before Android 10 there is no way to ask about it.
    val end = System.currentTimeMillis() + if (android.os.Build.VERSION.SDK_INT >= 29) 20_000 else 5_000
    fun focused() = windows().any { it !in old && it.hasWindowFocus() } || android.os.Build.VERSION.SDK_INT >= 29 && onMain { android.view.inspector.WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() } }
    while (!focused() && System.currentTimeMillis() < end) Thread.sleep(100)
    if (!focused()) android.util.Log.w("T2S", "the new window has no focus")
}

/** Opens a tab of the main screen. A lost tap is repeated and described in taps.txt; a tab that opened and then changed by itself is an error of the app, and the test goes on to fail. */
fun androidx.test.uiautomator.UiDevice.openTab(id: Int) {
    val name = androidx.test.uiautomator.By.pkg(app.packageName).text(app.getString(id)); fun open() = findObjects(name).size >= 2 // the title and the label
    repeat(3) { n ->
        val o = findFresh(name, 15_000); val at = o.visibleBounds; steadily { findFresh(name, 5000).click() }
        val end = System.currentTimeMillis() + 5000; while (System.currentTimeMillis() < end) { if (open()) return; Thread.sleep(100) }
        val now = runCatching { findObject(name)?.visibleBounds }.getOrNull()
        java.io.File(app.getExternalFilesDir(null), "taps.txt").appendText("${java.time.LocalTime.now()} attempt $n, ${app.getString(id)}: tapped at $at, now at $now, ${shell("dumpsys window").lines().filter { "mCurrentFocus" in it || "mFocusedApp" in it }.joinToString { it.trim() }}\n")
    }
    throw AssertionError("the tab does not open: ${app.getString(id)}")
}
