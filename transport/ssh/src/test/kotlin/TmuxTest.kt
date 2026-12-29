package com.symo.tap2shell.transport.ssh

import com.symo.tap2shell.transport.*
import org.junit.*
import org.junit.Assert.*
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A session in tmux of different ages on the servers of testbed/matrix.sh; skipped if they are not running. */
class TmuxTest {
    private val all = mapOf("lenny" to 42000, "wheezy" to 42010, "jessie" to 42020, "stretch" to 42030, "buster" to 42040, "bullseye" to 42050, "bookworm" to 42060, "trixie" to 42070)
    private class Trusting : HostKeyStore, Prompter {
        override fun find(host: String) = emptyList<HostKeyInfo>()
        override fun replace(key: HostKeyInfo) {}
        override fun askText(title: String, message: String, secret: Boolean): String? = null
        override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>) = true
    }
    private val env = Trusting().let { TransportEnv(it, it) }
    private fun ep(port: Int) = Endpoint("127.0.0.1", port, Credentials("tester", "t2s-pass"), legacyAlgorithms = true)
    private inner class Shell(port: Int, keep: String?, size: PtySize = PtySize(100, 30), first: String? = null) {
        val text = StringBuffer(); val done = CompletableFuture<Pair<Int, String?>>(); val t = SshTransport(SessionSpec(Protocol.SSH, ep(port), keep = keep, first = first), env)
        init { t.start(size, object : TerminalTransport.Sink {
            override fun onData(data: ByteArray, offset: Int, length: Int) { text.append(String(data, offset, length)) }
            override fun onClosed(exitCode: Int, error: String?) { done.complete(exitCode to error) }
        }) }
        fun type(s: String) = s.toByteArray().let { t.write(it, 0, it.size) }
        fun wait(what: String) { val end = System.nanoTime() + 10_000_000_000; while (what !in text.replace(Regex("\u001b\\[C"), " ")) { if (System.nanoTime() > end) fail("no \"$what\" in: ${text.takeLast(600)}"); Thread.sleep(50) } }
    }
    private fun ask(port: Int, c: String) = SshLink(ep(port), env).use { it.connect(); it.exec("export LC_ALL=C.UTF-8; $c", 10_000) }

    private fun each(skip: Set<String> = emptySet(), f: (Int) -> Unit) {
        val up = all.filter { (n, p) -> n !in skip && runCatching { Socket("127.0.0.1", p).close() }.isSuccess }; Assume.assumeTrue("the test servers are not running", up.isNotEmpty())
        val pool = Executors.newFixedThreadPool(4); val bad = up.map { (n, p) -> n to pool.submit { f(p) } }.mapNotNull { (n, r) -> try { r.get(90, TimeUnit.SECONDS); null } catch (e: Exception) { "$n: ${e.cause ?: e}" } }
        pool.shutdownNow(); println("servers: ${up.keys}"); assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun shellOutlivesConnection() = each(setOf("lenny")) { port ->
        val n = Tmux.name(7); ask(port, "tmux kill-session -t $n"); val a = Shell(port, n); assertEquals(Kept.CREATED, a.t.kept)
        a.type("V=still; echo \$V-here-\$((40+2)); stty size\r"); a.wait("still-here-42"); a.wait("30 100") // the whole screen: no status line
        // The connection vanishes in the middle of a running program
        a.type("sleep 3; echo late-\$((50+5))\r"); Thread.sleep(700); a.t.close()
        val b = Shell(port, n, PtySize(60, 20)); assertEquals(Kept.RESUMED, b.t.kept); b.wait("still-here-42"); b.wait("late-55")
        b.type("echo \$V-again; stty size\r"); b.wait("still-again"); b.wait("20 60")
        b.type("exit\r"); assertEquals(0 to null, b.done.get(10, TimeUnit.SECONDS)); assertFalse(n in ask(port, "tmux list-sessions -F '#S' 2>&1; true").lines())
    }

    /** The status line is hidden only in sessions of the app, and only until the user turns it on. */
    @Test fun statusLineOfOthersStays() = each(setOf("lenny")) { port ->
        val n = Tmux.name(5); ask(port, "tmux kill-session -t $n; tmux kill-session -t other-$port; tmux new-session -d -s other-$port"); val a = Shell(port, n, PtySize(80, 24)); a.type("stty size\r"); a.wait("24 80")
        fun status(s: String) = ask(port, "tmux show-options -t $s | grep '^status '; true")
        assertTrue("off" in status(n)); assertFalse("off" in status("other-$port")); ask(port, "tmux set-option -t $n status on"); a.t.close()
        val b = Shell(port, n, PtySize(70, 24)); Thread.sleep(1000); b.type("stty size\r"); b.wait("23 70"); b.type("exit\r"); b.done.get(10, TimeUnit.SECONDS); ask(port, "tmux kill-session -t other-$port")
    }

    /** A session made by an earlier build still has the line: it goes away at the next login. */
    @Test fun statusLineOfOldSessionIsHidden() = each(setOf("lenny")) { port ->
        val n = Tmux.name(4); ask(port, "tmux kill-session -t $n; tmux new-session -d -s $n -x 80 -y 24"); val a = Shell(port, n, PtySize(75, 24)); assertEquals(Kept.RESUMED, a.t.kept); Thread.sleep(1000); a.type("stty size\r"); a.wait("24 75"); a.type("exit\r"); a.done.get(10, TimeUnit.SECONDS)
    }

    /** The previous connection still hangs on the server; it must neither limit the window nor stay in the session. */
    @Test fun oldClientIsDetachedAndOthersStay() = each(setOf("lenny")) { port ->
        val n = Tmux.name(8); ask(port, "tmux kill-session -t $n"); val a = Shell(port, n, PtySize(50, 15)); a.type("echo one-\$((1+1))\r"); a.wait("one-2")
        val b = Shell(port, n, PtySize(90, 25)); b.wait("one-2"); a.done.get(10, TimeUnit.SECONDS); Thread.sleep(300); b.type("stty size\r"); b.wait(" 90")
        assertEquals(1, ask(port, "tmux list-clients -t $n").trim().lines().size); b.type("exit\r"); b.done.get(10, TimeUnit.SECONDS)
    }

    /** The command to run after login: once, whole, with any characters. */
    @Test fun firstCommandRunsOnce() = each(setOf("lenny")) { port ->
        val n = Tmux.name(6); ask(port, "tmux kill-session -t $n; rm -f ~/once-$port"); val c = "echo \"it's\" >> ~/once-$port\r\necho 'a \"b\"  \\$ %d' >> ~/once-$port\n"; val a = Shell(port, n, first = c); Thread.sleep(1500); a.t.close()
        val b = Shell(port, n, first = c); assertEquals(Kept.RESUMED, b.t.kept); Thread.sleep(700); b.type("exit\r"); b.done.get(10, TimeUnit.SECONDS)
        assertEquals("it's\na \"b\"  \\$ %d\n", ask(port, "cat ~/once-$port; rm -f ~/once-$port"))
    }

    @Test fun namesDoNotMix() = each(setOf("lenny")) { port ->
        val long = Tmux.name(99); val short = "tap2shell-9"; ask(port, "tmux kill-session -t $long; tmux kill-session -t $short"); val a = Shell(port, long); a.type("echo long-\$((1+1))\r"); a.wait("long-2")
        val b = Shell(port, short); assertEquals(Kept.CREATED, b.t.kept); b.type("echo short-\$((1+1))\r"); b.wait("short-2"); assertFalse("long-2" in b.text); listOf(a, b).forEach { it.type("exit\r"); it.done.get(10, TimeUnit.SECONDS) }
    }

    @Test fun ordinaryShellWithoutTmux() {
        Assume.assumeTrue(runCatching { Socket("127.0.0.1", 42000).close() }.isSuccess)
        val a = Shell(42000, Tmux.name(1)); assertEquals(Kept.NO_TMUX, a.t.kept); a.type("echo plain-\$((1+1))\r"); a.wait("plain-2"); a.t.close(); assertNull(Shell(42000, null).run { t.close(); t.kept })
    }

    @Test fun namesAreSafe() { listOf("a b", "x'y", "", "\$(id)").forEach { n -> assertThrows(IllegalArgumentException::class.java) { Tmux.attach(n) } }; assertEquals("tap2shell", Tmux.name(1)); assertEquals("tap2shell-2", Tmux.name(2)) }
}
