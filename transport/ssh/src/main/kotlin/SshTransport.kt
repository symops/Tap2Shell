package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.symo.tap2shell.transport.*
import java.io.IOException
import java.io.OutputStream

object SshProvider : TransportProvider {
    override val protocol = Protocol.SSH
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport = SshTransport(spec, env)
}

class SshTransport(private val spec: SessionSpec, private val env: TransportEnv) : TerminalTransport {
    private val link = SshLink(requireNotNull(spec.endpoint), env)
    private val lock = Any()
    private var channel: Channel? = null
    private var out: OutputStream? = null
    private var size = PtySize(80, 24)
    @Volatile private var closed = false
    @Volatile override var kept: Kept? = null
        private set

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        synchronized(lock) { this.size = size }
        try {
            link.connect()
            val name = spec.keep; if (name != null) kept = Tmux.prepare(link, name, synchronized(lock) { this.size }, spec.first).also { env.log("tmux session $name: ${it.name.lowercase()}") }
            val now = synchronized(lock) { this.size }
            // The common ancestor of these two is closed to us in JSch
            val ch: Channel = if (name != null && kept != Kept.NO_TMUX) (link.open().openChannel("exec") as ChannelExec).apply {
                setCommand(Tmux.attach(name)); setPty(true); setPtyType(spec.termType, now.cols, now.rows, now.widthPx, now.heightPx); setEnv("LANG", "C.UTF-8"); setAgentForwarding(spec.agentForwarding)
            } else (link.open().openChannel("shell") as ChannelShell).apply {
                setPtyType(spec.termType, now.cols, now.rows, now.widthPx, now.heightPx); setEnv("LANG", "C.UTF-8"); setAgentForwarding(spec.agentForwarding)
            }
            val input = ch.inputStream; val output = ch.outputStream
            ch.connect(20_000)
            val ready = java.util.concurrent.CountDownLatch(if (ch is ChannelExec) 1 else 0)
            synchronized(lock) { channel = ch; out = output; if (this.size != now) resize(this.size) }
            Thread({
                val buf = ByteArray(16384); var error: String? = null; val head = java.io.ByteArrayOutputStream()
                try { while (true) { val n = input.read(buf); if (n < 0) break; sink.onData(buf, 0, n)
                    if (ready.count > 0) { head.write(buf, 0, n); if (head.size() > 8192 || String(Tmux.READY, Charsets.ISO_8859_1) in head.toString("ISO-8859-1")) ready.countDown() } } }
                catch (e: IOException) { if (!closed) error = e.message }
                ready.countDown()
                // The exit status arrives in a separate packet after EOF.
                var i = 0; while (!ch.isClosed && i++ < 40) Thread.sleep(25)
                val code = ch.exitStatus
                if (!closed && error == null && code < 0) error = "connection lost"
                close()
                sink.onClosed(if (code < 0) 0 else code, error)
            }, "ssh-reader").start()
            ready.await(3, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) { link.close(); throw e }
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val o = synchronized(lock) { out } ?: return
        o.write(data, offset, length); o.flush()
    }
    override fun resize(size: PtySize) { val c = synchronized(lock) { this.size = size; channel }; if (c is ChannelShell) c.setPtySize(size.cols, size.rows, size.widthPx, size.heightPx) else (c as? ChannelExec)?.setPtySize(size.cols, size.rows, size.widthPx, size.heightPx) }
    override fun networkChanged() { Thread { if (link.orphaned) link.close() }.start() }
    override val attachments get() = Attachments(link::attach).takeIf { link.isConnected }
    override fun close() { closed = true; link.close() }
}
