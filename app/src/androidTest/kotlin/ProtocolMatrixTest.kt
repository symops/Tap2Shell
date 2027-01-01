package com.symo.tap2shell

import android.util.Log
import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.ssh.*
import com.symo.tap2shell.transport.telnet.TelnetTransport
import org.junit.*
import org.junit.Assert.*
import java.io.*
import java.net.*

/** Every protocol against every server version. Errors are collected so that one server does not hide the others. */
class ProtocolMatrixTest {
    @Before fun permissions() = grant()
    private val old = setOf("lenny", "wheezy") // before OpenSSH 6.7: no SHA-2 in ssh-rsa signatures and no modern kex

    private fun each(what: String, skip: Set<String> = emptySet(), f: (Server) -> Unit) {
        servers.filter { it.name in skip }.forEach { Log.i("T2S", "$what ${it.name}: SKIPPED, not supported by the server") }
        val bad = servers.filter { it.name !in skip }.mapNotNull { s ->
            val t = System.currentTimeMillis()
            val e = runCatching { f(s) }.exceptionOrNull()
            Log.i("T2S", "$what ${s.name}: ${if (e == null) "OK" else "FAIL $e"} ${System.currentTimeMillis() - t} ms")
            e?.let { "${s.name}: ${it.message ?: it}" }
        }
        if (bad.isNotEmpty()) fail("$what\n" + bad.joinToString("\n"))
    }
    private fun ep(s: Server, off: Int = 0, c: Credentials = Credentials(USER, PASS), legacy: Boolean = s.name in old, via: Endpoint? = null) = Endpoint(HOST, s.base + off, c, via, legacy)

    private fun shellCheck(e: Endpoint) {
        val t = SshTransport(SessionSpec(Protocol.SSH, e), Answers().env); val p = Probe(t).start(91, 33)
        p.type("stty size; echo \$TERM-\$((6*7))\n"); p.expect("33 91"); p.expect("xterm-256color-42")
        t.resize(PtySize(120, 40)); Thread.sleep(200); p.type("stty size\n"); p.expect("40 120")
        p.type("exit 3\n"); assertEquals(3 to null, p.closed.get(10, java.util.concurrent.TimeUnit.SECONDS))
    }
    @Test fun openSshPassword() = each("OpenSSH/password") { shellCheck(ep(it)) }
    @Test fun openSshRsaKey() = each("OpenSSH/RSA") { shellCheck(ep(it, c = Credentials(USER, privateKey = key("rsa")))) }
    @Test fun openSshEd25519() = each("OpenSSH/ED25519", old) { shellCheck(ep(it, c = Credentials(USER, privateKey = key("ed")))) }
    @Test fun dropbearPassword() = each("Dropbear") { shellCheck(ep(it, 1, legacy = it.name in old + "jessie")) }

    @Test fun legacyIsRefusedByDefault() = servers.filter { it.name == "lenny" }.forEach { s ->
        val e = assertThrows(IOException::class.java) { SshLink(ep(s, legacy = false), Answers().env).use { it.connect() } }
        assertTrue(e.message, e.message!!.contains("negotiation", true))
    }
    @Test fun ssh1IsRefusedClearly() = servers.filter { it.name in old }.forEach { s ->
        val t = System.currentTimeMillis()
        val e = assertThrows(IOException::class.java) { SshLink(ep(s, 3), Answers().env).use { it.connect() } }
        Log.i("T2S", "SSH-1 ${s.name}: ${e.message}"); assertTrue(e.message, "SSH-1" in e.message!!); assertTrue(System.currentTimeMillis() - t < 10_000)
    }
    @Test fun wrongPasswordEnds() { val a = Answers("wrong"); assertThrows(IOException::class.java) { SshLink(ep(servers.last(), c = Credentials(USER, "bad")), a.env).use { it.connect() } }; assertTrue(a.asked.isNotEmpty()) }

    @Test fun sftp() = each("SFTP") { s -> SshLink(ep(s), Answers().env).use { l -> l.connect(); l.sftp().use(::fileCheck) } }
    @Test fun scp() = each("SCP") { s -> SshLink(ep(s), Answers().env).use { l -> l.connect(); l.scp().use(::fileCheck) } }
    @Test fun scpDropbear() = each("SCP/Dropbear") { s -> SshLink(ep(s, 1, legacy = s.name in old + "jessie"), Answers().env).use { l -> l.connect(); l.scp().use(::fileCheck) } }
    private fun fileCheck(f: RemoteFiles) {
            val d = f.join(f.home(), "t2s тест ${android.os.Build.VERSION.SDK_INT}"); f.list(f.home()).find { it.path == d }?.let(f::delete); f.mkdir(d)
            val data = ByteArray(1_500_000) { (it * 7).toByte() }
            f.upload(data.inputStream(), f.join(d, "a.bin"), data.size.toLong()) { true }; val o = ByteArrayOutputStream(); f.download(f.join(d, "a.bin"), o) { true }
            assertArrayEquals(data, o.toByteArray()); assertEquals(1_500_000L, f.list(d).single().size); assertEquals(1_500_000L, f.stat(f.join(d, "a.bin"))!!.size); assertNull(f.stat(f.join(d, "no")))
            // Both directions from the middle, as after a lost connection
            val part = ByteArrayOutputStream().apply { write(data, 0, 700_001) }; f.resumeDownload(f.join(d, "a.bin"), part, 700_001) { true }; assertArrayEquals("resumed download", data, part.toByteArray())
            f.upload(data.inputStream(0, 700_001), f.join(d, "b.bin"), 700_001) { true }; f.resumeUpload(data.inputStream(), f.join(d, "b.bin"), data.size.toLong()) { true }
            ByteArrayOutputStream().let { b -> f.download(f.join(d, "b.bin"), b) { true }; assertArrayEquals("resumed upload", data, b.toByteArray()) }; f.delete(f.list(f.home()).first { it.path == d })
    }
    @Test fun forwardsAndJump() = each("Forwards") { s ->
        SshLink(ep(s), Answers().env).use { l ->
            l.connect()
            fun free() = ServerSocket(0).use { it.localPort }
            fun banner(k: Socket) = k.use { it.soTimeout = 10_000; val b = BufferedReader(InputStreamReader(it.getInputStream())).readLine(); assertTrue(b, b.startsWith("SSH-")) }
            val a = free(); l.forward(ForwardSpec(ForwardMode.LOCAL, a, "127.0.0.1", 22)); banner(Socket("127.0.0.1", a))
            val c = free(); l.forward(ForwardSpec(ForwardMode.SOCKS, c)); banner(Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", c))).apply { connect(InetSocketAddress.createUnresolved("localhost", 22), 10_000) })
        }
        // Through a host to itself: nested encryption
        SshLink(Endpoint("127.0.0.1", 22, Credentials(USER, PASS), ep(s), s.name in old), Answers().env).use { it.connect(); assertEquals("ok", it.exec("echo ok", 5000).trim()) }
    }
    @Test fun telnet() = each("Telnet") { s ->
        val t = TelnetTransport(HOST, s.base + 2, "xterm-256color"); val p = Probe(t).start(97, 31)
        try { p.expect("login:", 40_000); p.type("$USER\r"); p.expect("assword"); Thread.sleep(300); p.type("$PASS\r"); p.expect("$", 20_000)
            p.type("stty size; echo \$TERM-\$((6*7))\r"); p.expect("31 97"); p.expect("xterm-256color-42") } finally { t.close() }
    }
    /** Each server has a single port for Mosh, and another device may be testing on it at the same moment. */
    private fun moshInTurn(spec: SessionSpec, a: Answers): Pair<TerminalTransport, Probe> {
        repeat(20) {
            val t = app.providers.getValue(Protocol.MOSH).create(spec, a.env)
            try { return t to Probe(t).start(88, 30) } catch (e: IOException) { t.close(); if ("Address already in use" !in e.message.orEmpty()) throw e; Thread.sleep(2000) }
        }
        throw AssertionError("the Mosh port is busy")
    }
    @Test fun mosh() = each("Mosh", setOf("lenny")) { s -> // Mosh appeared in 2012
        val spec = SessionSpec(Protocol.MOSH, ep(s), "mosh-server new -s -c 256 -p ${s.base + 4} -l LANG=C.UTF-8 -l LC_ALL=C.UTF-8")
        val a = Answers(); val (t, p) = moshInTurn(spec, a)
        val log = a.log.toList(); assertTrue("$log", log.any { "UDP port ${s.base + 4}" in it }); assertTrue("the session key is in the log", log.none { "MOSH CONNECT" in it || PASS in it })
        try { p.type("stty size; echo m-\$((6*7))\n"); p.expect("30 88"); p.expect("m-42"); t.resize(PtySize(70, 20)); Thread.sleep(500); p.type("clear; stty size\n"); p.expect("20 70")
            p.type("exit\n"); p.closed.get(15, java.util.concurrent.TimeUnit.SECONDS) } finally { t.close() }
    }
    /** The emulator network has no real IPv6, so relays on ::1 stand in for a server that has only IPv6. */
    @Test fun ipv6() { val s = servers.last()
        TcpRelay(s.base).use { ssh -> TcpRelay(s.base + 2).use { tel -> UdpRelay(s.base + 4).use {
            fun at(port: Int, f: IpFamily, host: String = "::1") = Endpoint(host, port, Credentials(USER, PASS), family = f)
            for (f in listOf(IpFamily.AUTO, IpFamily.V6)) SshLink(at(ssh.port, f), Answers().env).use { it.connect(); assertEquals("ok", it.exec("echo ok", 5000).trim()); assertTrue(it.remoteAddress, ':' in it.remoteAddress!!) }
            for ((h, f, m) in listOf(Triple("::1", IpFamily.V4, Dialer.NO_V4), Triple(HOST, IpFamily.V6, Dialer.NO_V6)))
                SshLink(at(ssh.port, f, h), Answers().env).use { l -> assertEquals(m, assertThrows(IOException::class.java) { l.connect() }.message) }
            val t = TelnetTransport("::1", tel.port, "xterm-256color", IpFamily.V6); try { Probe(t).start().expect("login:", 40_000) } finally { t.close() }
            val (m, p) = moshInTurn(SessionSpec(Protocol.MOSH, at(ssh.port, IpFamily.V6), "mosh-server new -s -c 256 -p ${s.base + 4} -l LANG=C.UTF-8 -l LC_ALL=C.UTF-8"), Answers())
            try { p.type("echo m-\$((6*7))\n"); p.expect("m-42"); p.type("exit\n"); p.closed.get(15, java.util.concurrent.TimeUnit.SECONDS) } finally { m.close() }
        } } }
    }
    @Test fun localShell() {
        val t = app.providers.getValue(Protocol.LOCAL).create(SessionSpec(Protocol.LOCAL), Answers().env); val p = Probe(t).start(77, 22)
        p.type("echo \$LINES \$COLUMNS; echo \$((6*7))-\$HOME\n"); p.expect("22 77"); p.expect("42-" + app.filesDir); p.type("exit 5\n"); assertEquals(5 to null, p.closed.get(10, java.util.concurrent.TimeUnit.SECONDS))
    }
}
