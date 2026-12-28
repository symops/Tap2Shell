package com.symo.tap2shell.transport

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.IDN
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom

/**
 * Asks the given DNS servers instead of the system ones: Android offers no API for that. Servers are tried in order;
 * the system resolver is never used as a fallback, since the user may have chosen the servers precisely to avoid it.
 */
class DnsClient(private val servers: List<InetSocketAddress>, private val timeoutMs: Int = 2_000) {
    fun resolve(name: String): List<InetAddress> {
        parseIp(name)?.let { return listOf(it) }
        if (':' in name || name.equals("localhost", true)) return InetAddress.getAllByName(name).toList() // an IPv6 address with a zone
        val host = runCatching { IDN.toASCII(name.trim().trimEnd('.')) }.getOrNull()?.takeIf { h -> h.length in 1..253 && h.split('.').all { it.length in 1..63 } } ?: throw DialException(NOT_FOUND)
        var last: IOException? = null
        for (s in servers) try { return ask(s, host).ifEmpty { throw DialException(NOT_FOUND) } } catch (e: DialException) { throw e } catch (e: IOException) { last = e }
        throw DialException(NO_ANSWER, last)
    }

    private class Reply(val code: Int, val truncated: Boolean, val addresses: List<InetAddress>)

    private fun ask(server: InetSocketAddress, host: String): List<InetAddress> = DatagramSocket().use { s ->
        s.connect(server) // the kernel then drops packets from other senders
        val wait = LinkedHashMap<Int, ByteArray>(); for (type in listOf(AAAA, A)) wait[type] = query(host, type)
        fun send() = wait.values.forEach { s.send(DatagramPacket(it, it.size)) }
        val found = ArrayList<InetAddress>(); var failed = false; val buf = ByteArray(4096); val start = System.nanoTime(); var end = timeoutMs.toLong(); var again = timeoutMs / 2L
        fun now() = (System.nanoTime() - start) / 1_000_000
        send()
        while (wait.isNotEmpty()) {
            val t = now(); if (t >= end) break
            if (t >= again) { send(); again = Long.MAX_VALUE }
            s.soTimeout = (minOf(end, again) - t).toInt().coerceAtLeast(1)
            val p = DatagramPacket(buf, buf.size); try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
            for ((type, q) in wait.entries.toList().map { it.key to it.value }) {
                var r = parse(buf.copyOf(p.length), q, host, type) ?: continue
                if (r.truncated) r = tcp(server, q, host, type)
                wait.remove(type); if (r.code == 0) found += r.addresses else if (r.code != NXDOMAIN) failed = true
                if (found.isNotEmpty()) end = minOf(end, now() + 500) // some servers never answer AAAA
                break
            }
        }
        if (found.isEmpty() && (failed || wait.isNotEmpty())) throw IOException("no usable answer from $server")
        found
    }

    private fun tcp(server: InetSocketAddress, q: ByteArray, host: String, type: Int): Reply = Socket().use { s ->
        s.connect(server, timeoutMs); s.soTimeout = timeoutMs
        DataOutputStream(s.getOutputStream().buffered()).run { writeShort(q.size); write(q); flush() }
        val i = DataInputStream(s.getInputStream()); val b = ByteArray(i.readUnsignedShort()); i.readFully(b)
        parse(b, q, host, type) ?: throw IOException("bad DNS reply")
    }

    private fun query(host: String, type: Int): ByteArray {
        val b = ByteArrayOutputStream(); val o = DataOutputStream(b)
        o.writeShort(random.nextInt(65536)); o.writeShort(0x0100) // recursion desired
        o.writeShort(1); repeat(3) { o.writeShort(0) }
        for (l in host.split('.')) { o.writeByte(l.length); o.writeBytes(l) }
        o.writeByte(0); o.writeShort(type); o.writeShort(1); return b.toByteArray()
    }

    /** null if this is not an answer to [q]. */
    private fun parse(b: ByteArray, q: ByteArray, host: String, type: Int): Reply? = try {
        fun u8(i: Int) = b[i].toInt() and 255
        fun u16(i: Int) = u8(i) shl 8 or u8(i + 1)
        fun name(at: Int): Pair<String, Int> { val s = StringBuilder(); var i = at; var next = -1; var jumps = 0
            while (true) { val n = u8(i)
                if (n == 0) return s.toString().lowercase() to if (next < 0) i + 1 else next
                if (n >= 192) { if (++jumps > 32) throw IndexOutOfBoundsException(); if (next < 0) next = i + 2; i = u16(i) and 0x3fff; continue }
                if (s.isNotEmpty()) s.append('.'); s.append(String(b, i + 1, n, Charsets.ISO_8859_1)); i += n + 1 } }
        val (asked, qEnd) = if (b.size >= 17 && b[0] == q[0] && b[1] == q[1] && u8(2) and 0x80 != 0 && u16(4) == 1) name(12) else "" to -1
        if (qEnd < 0 || asked != host.lowercase() || u16(qEnd) != type) null
        else if (u8(2) and 2 != 0) Reply(u8(3) and 15, true, emptyList())
        else { var i = qEnd + 4; val names = hashSetOf(asked); val out = ArrayList<InetAddress>(); val cnames = ArrayList<Pair<String, String>>(); val found = ArrayList<Pair<String, InetAddress>>()
            repeat(u16(6)) { val (owner, e) = name(i); val t = u16(e); val len = u16(e + 8); val d = e + 10
                if (t == CNAME) cnames += owner to name(d).first
                if (t == type && len == (if (type == A) 4 else 16)) found += owner to InetAddress.getByAddress(b.copyOfRange(d, d + len))
                i = d + len; if (i > b.size) throw IndexOutOfBoundsException() }
            do { val n = names.size; cnames.forEach { (a, c) -> if (a in names) names += c } } while (names.size > n)
            found.forEach { (o, a) -> if (o in names) out += a }; Reply(u8(3) and 15, false, out) }
    } catch (_: RuntimeException) { null }

    companion object {
        const val NOT_FOUND = "The DNS servers do not know this host"
        const val NO_ANSWER = "The DNS servers do not answer"
        private const val A = 1; private const val CNAME = 5; private const val AAAA = 28; private const val NXDOMAIN = 3
        private val random = SecureRandom()

        /** "1.1.1.1, [2606:4700:4700::1111]:53"; null if anything in the list is not an address. */
        fun parseServers(text: String): List<InetSocketAddress>? = text.split(',', ';', ' ', '\n').filter { it.isNotBlank() }.map { t ->
            parseIp(t)?.let { return@map InetSocketAddress(it, 53) }
            val m = Regex("""(?:\[(.+)]|([^:]+)):(\d{1,5})""").matchEntire(t) ?: Regex("""\[(.+)]()()""").matchEntire(t) ?: return null
            val port = m.groupValues[3].ifEmpty { "53" }.toInt(); if (port !in 1..65535) return null
            InetSocketAddress(parseIp(m.groupValues[1].ifEmpty { m.groupValues[2] }) ?: return null, port)
        }

        /** A literal address without any lookup, unlike InetAddress.getByName(). */
        fun parseIp(s: String): InetAddress? {
            fun v4(t: String): ByteArray? = t.split('.').takeIf { it.size == 4 && it.all { p -> p.length in 1..3 && p.all { c -> c in '0'..'9' } && p.toInt() < 256 } }?.map { it.toInt().toByte() }?.toByteArray()
            if (':' !in s) return v4(s)?.let(InetAddress::getByAddress)
            fun groups(t: String, end: Boolean): List<Byte>? { if (t.isEmpty()) return emptyList(); val p = t.split(':')
                return p.flatMapIndexed { i, g -> if ('.' in g) (if (end && i == p.lastIndex) v4(g)?.toList() else null) ?: return null
                    else { if (g.length !in 1..4 || g.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null; g.toInt(16).let { listOf((it shr 8).toByte(), it.toByte()) } } } }
            val half = s.split("::"); val h = groups(half[0], half.size == 1) ?: return null
            val all = when (half.size) { 1 -> h; 2 -> { val t = groups(half[1], true) ?: return null; if (h.size + t.size > 14) return null; h + List(16 - h.size - t.size) { 0.toByte() } + t }; else -> return null }
            return if (all.size == 16) InetAddress.getByAddress(all.toByteArray()) else null
        }
    }
}
