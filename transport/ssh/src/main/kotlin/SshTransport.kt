package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.ChannelShell
import com.symo.tap2shell.transport.*
import java.io.IOException
import java.io.OutputStream

object SshProvider : TransportProvider {
    override val protocol = Protocol.SSH
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport = SshTransport(spec, env)
}

class SshTransport(private val spec: SessionSpec, env: TransportEnv) : TerminalTransport {
    private val link = SshLink(requireNotNull(spec.endpoint), env)
    private val lock = Any()
    private var channel: ChannelShell? = null
    private var out: OutputStream? = null
    private var size = PtySize(80, 24)
    @Volatile private var closed = false

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        synchronized(lock) { this.size = size }
        try {
            link.connect()
            val ch = link.open().openChannel("shell") as ChannelShell
            val now = synchronized(lock) { this.size }
            ch.setPtyType(spec.termType, now.cols, now.rows, now.widthPx, now.heightPx)
            ch.setEnv("LANG", "C.UTF-8")
            ch.setAgentForwarding(spec.agentForwarding)
            val input = ch.inputStream; val output = ch.outputStream
            ch.connect(20_000)
            synchronized(lock) { channel = ch; out = output; if (this.size != now) resize(this.size) }
            Thread({
                val buf = ByteArray(16384); var error: String? = null
                try { while (true) { val n = input.read(buf); if (n < 0) break; sink.onData(buf, 0, n) } }
                catch (e: IOException) { if (!closed) error = e.message }
                // The exit status arrives in a separate packet after EOF.
                var i = 0; while (!ch.isClosed && i++ < 40) Thread.sleep(25)
                val code = ch.exitStatus
                if (!closed && error == null && code < 0) error = "connection lost"
                close()
                sink.onClosed(if (code < 0) 0 else code, error)
            }, "ssh-reader").start()
        } catch (e: Exception) { link.close(); throw e }
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val o = synchronized(lock) { out } ?: return
        o.write(data, offset, length); o.flush()
    }
    override fun resize(size: PtySize) { synchronized(lock) { this.size = size; channel }?.setPtySize(size.cols, size.rows, size.widthPx, size.heightPx) }
    override fun networkChanged() { Thread { if (link.orphaned) link.close() }.start() }
    override val attachments get() = Attachments(link::attach).takeIf { link.isConnected }
    override fun close() { closed = true; link.close() }
}
