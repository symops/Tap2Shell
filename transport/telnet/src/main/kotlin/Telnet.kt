package com.symo.tap2shell.transport.telnet

import com.symo.tap2shell.transport.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket

object TelnetProvider : TransportProvider {
    override val protocol = Protocol.TELNET
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport {
        val e = requireNotNull(spec.endpoint)
        return TelnetTransport(e.host, e.port, spec.termType, e.family, env.log, env.resolve)
    }
}

class TelnetTransport(private val host: String, private val port: Int, private val term: String, family: IpFamily = IpFamily.AUTO, private val log: (String) -> Unit = {},
    resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }) : TerminalTransport {
    private val dialer = Dialer(host, port, family, log, resolve)
    @Volatile private var connected: Socket? = null
    private val socket get() = connected ?: throw IOException("closed")
    private var out: OutputStream? = null
    @Volatile private var closed = false
    @Volatile private var size = PtySize(80, 24)
    private var naws = false
    private val localOn = HashSet<Int>()
    private val remoteOn = HashSet<Int>()

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        this.size = size
        log("Telnet: $host port $port")
        val socket = dialer.connect(); connected = socket
        if (closed) { socket.close(); throw IOException("closed") }
        socket.tcpNoDelay = true
        socket.keepAlive = true
        out = socket.getOutputStream()
        Thread({
            var error: String? = null
            try { pump(sink) } catch (e: Exception) { if (!closed) error = e.message ?: e.toString() }
            close()
            sink.onClosed(0, error)
        }, "telnet-reader").start()
    }

    private fun pump(sink: TerminalTransport.Sink) {
        val input = socket.getInputStream()
        val buf = ByteArray(8192); val plain = ByteArray(8192)
        var state = 0; var cmd = 0; val sub = ByteArrayOutputStream()
        while (true) {
            val n = input.read(buf)
            if (n < 0) return
            var p = 0
            for (i in 0 until n) {
                val b = buf[i].toInt() and 0xff
                when (state) {
                    DATA -> if (b == IAC) state = COMMAND else plain[p++] = b.toByte()
                    COMMAND -> when (b) {
                        IAC -> { plain[p++] = b.toByte(); state = DATA }
                        WILL, WONT, DO, DONT -> { cmd = b; state = OPTION }
                        SB -> { sub.reset(); state = SUB }
                        else -> state = DATA
                    }
                    OPTION -> { negotiate(cmd, b); state = DATA }
                    SUB -> if (b == IAC) state = SUB_IAC else if (sub.size() < 1024) sub.write(b)
                    SUB_IAC -> when (b) {
                        IAC -> { sub.write(b); state = SUB }
                        else -> { if (b == SE) subnegotiation(sub.toByteArray()); state = DATA }
                    }
                }
            }
            if (p > 0) sink.onData(plain, 0, p)
        }
    }

    private fun negotiate(cmd: Int, opt: Int) {
        when (cmd) {
            // Reply only to a change of state, otherwise an endless exchange is possible.
            WILL -> if (opt == ECHO || opt == SGA || opt == BINARY) { if (remoteOn.add(opt)) send(IAC, DO, opt) } else send(IAC, DONT, opt)
            WONT -> if (remoteOn.remove(opt)) send(IAC, DONT, opt)
            DO -> if (opt == SGA || opt == TTYPE || opt == NAWS || opt == BINARY) {
                if (localOn.add(opt)) { send(IAC, WILL, opt); if (opt == NAWS) { naws = true; sendSize() } }
            } else send(IAC, WONT, opt)
            DONT -> if (localOn.remove(opt)) { if (opt == NAWS) naws = false; send(IAC, WONT, opt) }
        }
    }

    private fun subnegotiation(d: ByteArray) {
        if (d.size >= 2 && d[0].toInt() == TTYPE && d[1].toInt() == 1)
            raw(byteArrayOf(IAC.toByte(), SB.toByte(), TTYPE.toByte(), 0) + term.toByteArray() + byteArrayOf(IAC.toByte(), SE.toByte()))
    }

    private fun sendSize() {
        val s = size; val o = ByteArrayOutputStream()
        o.write(byteArrayOf(IAC.toByte(), SB.toByte(), NAWS.toByte()))
        for (v in intArrayOf(s.cols shr 8, s.cols, s.rows shr 8, s.rows)) { val b = v and 0xff; o.write(b); if (b == IAC) o.write(b) }
        o.write(IAC); o.write(SE); raw(o.toByteArray())
    }

    private fun send(vararg b: Int) = raw(ByteArray(b.size) { b[it].toByte() })
    @Synchronized private fun raw(b: ByteArray) { out?.run { write(b); flush() } }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val o = ByteArrayOutputStream(length + 8)
        for (i in offset until offset + length) {
            val b = data[i].toInt() and 0xff
            o.write(b)
            if (b == IAC) o.write(IAC) else if (b == 13 && BINARY !in localOn) o.write(0)
        }
        raw(o.toByteArray())
    }

    override fun resize(size: PtySize) { this.size = size; if (naws) sendSize() }
    override fun close() { closed = true; dialer.close(); runCatching { connected?.close() } }

    private companion object {
        const val DATA = 0; const val COMMAND = 1; const val OPTION = 2; const val SUB = 3; const val SUB_IAC = 4
        const val IAC = 255; const val DONT = 254; const val DO = 253; const val WONT = 252; const val WILL = 251; const val SB = 250; const val SE = 240
        const val BINARY = 0; const val ECHO = 1; const val SGA = 3; const val TTYPE = 24; const val NAWS = 31
    }
}
