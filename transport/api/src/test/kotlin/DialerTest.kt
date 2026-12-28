package com.symo.tap2shell.transport

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class DialerTest {
    private fun ip(vararg s: String) = s.map { InetAddress.getByName(it) }
    private fun server(a: String, port: Int = 0, backlog: Int = 50) = ServerSocket(port, backlog, InetAddress.getByName(a))
    private fun ms(f: () -> Unit): Long { val t = System.nanoTime(); f(); return (System.nanoTime() - t) / 1_000_000 }
    /** Accepts nothing: with a full queue Linux drops further requests, so a connection attempt hangs. */
    private fun silent(port: Int, f: () -> Unit) = server("127.0.0.3", port, 1).use { s ->
        val fill = List(6) { Socket() }; try { fill.forEach { runCatching { it.connect(s.localSocketAddress, 100) } }; f() } finally { fill.forEach(Socket::close) }
    }

    @Test fun order() {
        val v4 = "192.0.2.1"; val v4b = "192.0.2.2"; val v6 = "2001:db8::1"; val v6b = "2001:db8::2"
        fun check(all: List<InetAddress>, f: IpFamily, vararg want: String) = assertEquals(ip(*want), Dialer.order(all, f))
        check(ip(v4, v4b, v6, v6b, v4), IpFamily.AUTO, v6, v4, v6b, v4b); check(ip(v4, v6), IpFamily.V4, v4); check(ip(v4, v6), IpFamily.V6, v6); check(ip(v4), IpFamily.V6)
        check(ip("127.0.0.1", v6), IpFamily.AUTO, v6); check(ip("0.0.0.0", "127.0.0.1", v4), IpFamily.AUTO, v4) // a placeholder in dynamic DNS
        check(ip("127.0.0.1", v6), IpFamily.V4, "127.0.0.1"); check(ip("127.0.0.1", "::1"), IpFamily.AUTO, "::1", "127.0.0.1")
    }
    @Test fun refusedAddressIsSkippedAtOnce() = server("127.0.0.1").use { s ->
        val t = ms { Dialer("h", s.localPort, resolve = { ip("127.0.0.2", "127.0.0.1") }).connect().use { assertEquals("127.0.0.1", it.inetAddress.hostAddress) } }; assertTrue("$t ms", t < 250)
    }
    @Test fun silentAddressDelaysOnlyBriefly() = server("127.0.0.1").use { s -> silent(s.localPort) {
        val t = ms { Dialer("h", s.localPort, resolve = { ip("127.0.0.3", "127.0.0.1") }).connect().use { assertEquals("127.0.0.1", it.inetAddress.hostAddress) } }; assertTrue("$t ms", t in 250..1500)
    } }
    @Test fun preferredAddressWinsWhenBothAnswer() = server("127.0.0.1").use { s -> server("127.0.0.2", s.localPort).use {
        repeat(20) { Dialer("h", s.localPort, resolve = { ip("127.0.0.2", "127.0.0.1") }).connect().use { c -> assertEquals("127.0.0.2", c.inetAddress.hostAddress) } }
    } }
    @Test fun errors() {
        val port = server("127.0.0.1").use { it.localPort }
        val e = assertThrows(DialException::class.java) { Dialer("h", port, resolve = { ip("127.0.0.1", "127.0.0.2") }).connect() }; assertTrue(e.message, "127.0.0.1: " in e.message!! && "127.0.0.2: " in e.message!!)
        assertEquals(Dialer.NO_V6, assertThrows(DialException::class.java) { Dialer("192.0.2.1", port, IpFamily.V6).connect() }.message)
        assertEquals(Dialer.NO_V4, assertThrows(DialException::class.java) { Dialer("2001:db8::1", port, IpFamily.V4).connect() }.message)
        silent(port) { val t = ms { assertThrows(IOException::class.java) { Dialer("h", port, resolve = { ip("127.0.0.3") }).connect(500) } }; assertTrue("$t ms", t in 400..2000) }
    }
    @Test fun closeAborts() { val port = server("127.0.0.1").use { it.localPort }; silent(port) {
        val d = Dialer("h", port, resolve = { ip("127.0.0.3") }); thread { Thread.sleep(200); d.close() }
        val t = ms { assertThrows(IOException::class.java) { d.connect() } }; assertTrue("$t ms", t < 2000)
    } }
}
