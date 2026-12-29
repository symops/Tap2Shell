package com.symo.tap2shell.transport

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.*
import kotlin.concurrent.thread

class DnsClientTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private class Rr(val owner: String, val type: Int, val data: ByteArray)
    private fun name(n: String) = ByteArrayOutputStream().also { o -> n.split('.').forEach { o.write(it.length); o.write(it.toByteArray()) }; o.write(0) }.toByteArray()
    private fun a(owner: String, ip: String) = InetAddress.getByName(ip).address.let { Rr(owner, if (it.size == 4) 1 else 28, it) }
    private fun type(q: ByteArray) = q[q.size - 3].toInt()
    /** The owner "" is written as a compression pointer to the question. */
    private fun reply(q: ByteArray, rr: List<Rr> = emptyList(), code: Int = 0, tc: Boolean = false, id: Int = 0) = ByteArrayOutputStream().also { b -> val o = DataOutputStream(b)
        o.writeByte(q[0].toInt() xor id); o.writeByte(q[1].toInt()); o.writeByte(if (tc) 0x83 else 0x81); o.writeByte(0x80 or code); o.writeShort(1); o.writeShort(rr.size); o.writeInt(0); o.write(q, 12, q.size - 12)
        rr.forEach { if (it.owner == "") o.writeShort(0xC00C) else o.write(name(it.owner)); o.writeShort(it.type); o.writeShort(1); o.writeInt(60); o.writeShort(it.data.size); o.write(it.data) } }.toByteArray()
    private inner class Server(val tcp: ((ByteArray) -> ByteArray)? = null, val f: (ByteArray) -> List<ByteArray>) : Closeable {
        /* the number must be free for both protocols */ private val both = generateSequence { val t = ServerSocket(0, 5, lo); try { t to DatagramSocket(t.localPort, lo) } catch (e: java.net.BindException) { t.close(); null to null } }.first { it.first != null }; val t = both.first!!; val u = both.second!!; @Volatile var asked = 0; val at = InetSocketAddress(lo, t.localPort)
        init {
            thread(isDaemon = true) { runCatching { while (true) { val p = DatagramPacket(ByteArray(1500), 1500); u.receive(p); asked++; f(p.data.copyOf(p.length)).forEach { u.send(DatagramPacket(it, it.size, p.socketAddress)) } } } }
            thread(isDaemon = true) { runCatching { while (true) t.accept().use { s -> val i = DataInputStream(s.getInputStream()); val q = ByteArray(i.readUnsignedShort()).also(i::readFully); val r = tcp!!(q); DataOutputStream(s.getOutputStream()).run { writeShort(r.size); write(r); flush() } } } }
        }
        override fun close() { u.close(); t.close() }
    }
    private fun ask(vararg s: Server, name: String = "host.test") = DnsClient(s.map { it.at }, 600).resolve(name).map { it.hostAddress }
    private fun fails(m: String, f: () -> Unit) = assertEquals(m, assertThrows(DialException::class.java) { f() }.message)
    private val good = { q: ByteArray -> listOf(reply(q, listOf(if (type(q) == 1) a("", "192.0.2.7") else a("", "2001:db8::7")))) }

    @Test fun bothFamiliesAndAliases() {
        Server(f = good).use { assertEquals(setOf("192.0.2.7", "2001:db8:0:0:0:0:0:7"), ask(it).toSet()) }
        Server { q -> listOf(reply(q, if (type(q) == 1) listOf(a("b.test", "192.0.2.8"), Rr("a.test", 5, name("b.test")), Rr("", 5, name("a.test")), a("evil.test", "192.0.2.66")) else emptyList())) }.use { assertEquals(listOf("192.0.2.8"), ask(it)) }
        Server { q -> assertTrue(String(q, Charsets.ISO_8859_1).contains("xn--e1afmkfd")); good(q) }.use { assertEquals(2, ask(it, name = "пример.test").size) }
    }
    @Test fun nextServerIsUsedOnlyWhenNeeded() = Server(f = good).use { ok ->
        Server { emptyList() }.use { silent -> assertEquals(2, ask(silent, ok).size); assertEquals("two queries, each repeated once", 4, silent.asked) }
        Server { q -> listOf(reply(q, code = 2)) }.use { assertEquals(2, ask(it, ok).size) }
        val before = ok.asked; Server { q -> listOf(reply(q, code = 3)) }.use { nx -> fails(DnsClient.NOT_FOUND) { ask(nx, ok) } }; assertEquals("an unknown name is final", before, ok.asked)
        Server { emptyList() }.use { s -> fails(DnsClient.NO_ANSWER) { ask(s) } }
    }
    @Test fun forgedAndBrokenRepliesAreIgnored() {
        Server { q -> listOf(reply(q, listOf(a("", "192.0.2.66")), id = 1), byteArrayOf(1, 2, 3), reply(q, listOf(a("", "192.0.2.66"))).let { it.copyOf(it.size - 2) }) + good(q) }.use { assertEquals(setOf("192.0.2.7", "2001:db8:0:0:0:0:0:7"), ask(it).toSet()) }
        // A name that points to itself must not hang the parser
        Server { q -> listOf(reply(q, listOf(Rr("", 5, byteArrayOf(0xC0.toByte(), (q.size + 12).toByte()))))) }.use { s -> assertThrows(DialException::class.java) { ask(s) } }
    }
    @Test fun missingFamilyDoesNotDelayMuch() = Server { q -> if (type(q) == 1) good(q) else emptyList() }.use { s ->
        val t = System.nanoTime(); assertEquals(listOf("192.0.2.7"), DnsClient(listOf(s.at), 5000).resolve("host.test").map { it.hostAddress }); assertTrue((System.nanoTime() - t) / 1_000_000 < 1500)
    }
    @Test fun longReplyComesOverTcp() = Server({ q -> reply(q, List(200) { a("", if (type(q) == 1) "192.0.2.$it" else "2001:db8::$it") }) }) { q -> listOf(reply(q, tc = true)) }.use { assertEquals(400, ask(it).size) }

    @Test fun literals() {
        for (ok in listOf("1.2.3.4", "::", "::1", "2606:4700:4700::1111", "1:2:3:4:5:6:7:8", "64:ff9b::192.0.2.1", "fe80::")) assertEquals(ok, InetAddress.getByName(ok), DnsClient.parseIp(ok))
        for (bad in listOf("", "1.2.3", "1.2.3.256", "1.2.3.4.5", "a.b", "one", ":", ":::", "1::2::3", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "12345::", "g::", "1.2.3.4::", "::1%eth0")) assertNull(bad, DnsClient.parseIp(bad))
        assertEquals(listOf("192.0.2.1"), DnsClient(emptyList()).resolve("192.0.2.1").map { it.hostAddress })
        assertEquals(listOf(InetSocketAddress("1.1.1.1", 53), InetSocketAddress("2606:4700::1", 53), InetSocketAddress("9.9.9.9", 5353), InetSocketAddress("::1", 54), InetSocketAddress("::2", 53)), DnsClient.parseServers("1.1.1.1, 2606:4700::1 9.9.9.9:5353;[::1]:54,[::2]"))
        assertEquals(emptyList<Any>(), DnsClient.parseServers(" , ")); for (bad in listOf("dns.google", "1.1.1.1:0", "1.1.1.1:99999", "1.1.1.1, x")) assertNull(bad, DnsClient.parseServers(bad))
    }
}
