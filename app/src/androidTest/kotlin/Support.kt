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

class Answers(private val password: String? = PASS) : Prompter, HostKeyStore {
    val asked = ArrayList<String>(); private val keys = HashMap<String, HostKeyInfo>()
    override fun askText(title: String, message: String, secret: Boolean): String? { synchronized(asked) { asked += message }; return password }
    override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>) = known.isEmpty()
    override fun find(host: String) = listOfNotNull(keys[host])
    override fun replace(key: HostKeyInfo) { keys[key.host] = key }
    val env get() = TransportEnv(this, this)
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
