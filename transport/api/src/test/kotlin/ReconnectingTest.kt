package com.symo.tap2shell.transport

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.*

class ReconnectingTest {
    private class Net(@Volatile override var online: Boolean = true) : LinkMonitor {
        @Volatile override var changes = 0; val all = CopyOnWriteArrayList<() -> Unit>()
        override fun listen(f: () -> Unit): () -> Unit { all += f; return { all -= f } }
        fun change(on: Boolean) { online = on; changes++; all.forEach { it() } }
    }
    private class Fake(val fail: Exception? = null) : TerminalTransport {
        lateinit var sink: TerminalTransport.Sink; var size: PtySize? = null; val written = StringBuffer(); @Volatile var closed = false; @Volatile var net = 0
        override fun start(size: PtySize, sink: TerminalTransport.Sink) { this.size = size; fail?.let { throw it }; this.sink = sink }
        override fun write(data: ByteArray, offset: Int, length: Int) { written.append(String(data, offset, length)) }
        override fun resize(size: PtySize) { this.size = size }
        override fun close() { closed = true }
        override fun networkChanged() { net++ }
        fun say(s: String) = s.toByteArray().let { sink.onData(it, 0, it.size) }
        fun drop() = Thread { sink.onClosed(0, "connection lost") }.start()
    }
    private class Screen : TerminalTransport.Sink {
        val text = StringBuffer(); val end = CompletableFuture<Pair<Int, String?>>()
        override fun onData(data: ByteArray, offset: Int, length: Int) { text.append(String(data, offset, length)) }
        override fun onClosed(exitCode: Int, error: String?) { end.complete(exitCode to error) }
    }
    private val net = Net(); private val made = LinkedBlockingQueue<Fake>(); private val plan = ConcurrentLinkedQueue<Exception>(); private val screen = Screen(); private val restored = Semaphore(0)
    @Volatile private var on = true
    private val r = Reconnecting({ on }, net, object : Reconnecting.Events { override fun lost() = "[lost]"; override fun greeting() = "[back]"; override fun restored() { restored.release() } }) { Fake(plan.poll()).also { made += it } }
    private fun next() = made.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no new attempt")

    @Test fun restoresAndKeepsSession() {
        r.start(PtySize(80, 24), screen); val a = next(); a.say("one"); r.resize(PtySize(100, 30)); a.drop()
        val b = next(); assertTrue(restored.tryAcquire(5, TimeUnit.SECONDS)); assertEquals(PtySize(100, 30), b.size)
        b.say("two"); assertTrue(screen.text.toString(), Regex("(?s)one.*\\[lost]\\[back]two").containsMatchIn(screen.text)); assertFalse(screen.end.isDone)
        r.write("x".toByteArray(), 0, 1); assertEquals("x", b.written.toString()); assertEquals("", a.written.toString())
        r.close(); assertTrue(b.closed); assertTrue(net.all.isEmpty())
    }
    @Test fun cleanExitAndDisabledAreNotRetried() {
        r.start(PtySize(80, 24), screen); next().sink.onClosed(3, null); assertEquals(3 to null, screen.end.get(2, TimeUnit.SECONDS)); assertNull(made.poll(300, TimeUnit.MILLISECONDS)); assertTrue(net.all.isEmpty())
        on = false; val s = Screen(); r.start(PtySize(80, 24), s); next().drop(); assertEquals("connection lost", s.end.get(2, TimeUnit.SECONDS).second)
    }
    @Test fun firstFailureIsReportedAtOnce() {
        plan += IOException("refused"); assertEquals("refused", assertThrows(IOException::class.java) { r.start(PtySize(80, 24), screen) }.message); next(); assertNull(made.poll(300, TimeUnit.MILLISECONDS)); assertTrue(net.all.isEmpty())
    }
    @Test fun retriesThenStopsOnPermanentError() {
        r.start(PtySize(80, 24), screen); plan += IOException("timeout"); plan += PermanentError("Auth fail"); next().drop(); next(); next()
        assertEquals(1 to "Auth fail", screen.end.get(5, TimeUnit.SECONDS)); assertNull(made.poll(1500, TimeUnit.MILLISECONDS))
    }
    @Test fun waitsForNetworkAndWakesOnChange() {
        r.start(PtySize(80, 24), screen); val a = next(); net.change(false); assertEquals(1, a.net); a.drop()
        assertNull("attempt without a network", made.poll(1500, TimeUnit.MILLISECONDS)); val t = System.nanoTime(); net.change(true); next()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 1000)
    }
    @Test fun closeInterruptsWaiting() {
        r.start(PtySize(80, 24), screen); val a = next(); net.change(false); a.drop(); Thread.sleep(300); r.close()
        assertEquals(0 to null, screen.end.get(2, TimeUnit.SECONDS)); assertNull(made.poll(300, TimeUnit.MILLISECONDS))
    }
    @Test fun flappingServerIsNotHammered() {
        r.start(PtySize(80, 24), screen); next().drop(); next().also { Thread.sleep(50) }.drop(); assertNull("no pause", made.poll(600, TimeUnit.MILLISECONDS)); next(); r.close()
    }
    @Test fun passwordsAreRememberedCodesAreNot() {
        val asked = ArrayList<String>()
        val p = Remembering(object : Prompter { override fun askText(title: String, message: String, secret: Boolean): String { asked += message; return "a${asked.size}" }; override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>) = false })
        p.again(); assertEquals("a1", p.askText("h", "Password", true)); assertEquals("a2", p.askText("h", "Password", true)); p.askText("h", "Verification code:", true)
        p.again(); assertEquals("the last correct one", "a2", p.askText("h", "Password", true)); assertEquals("ask on a repeat", "a4", p.askText("h", "Password", true)); assertEquals("a5", p.askText("h", "Verification code:", true))
    }
}
