package com.symo.tap2shell.transport.mosh

import android.content.Context
import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.pty.PtyProcessTransport
import com.symo.tap2shell.transport.ssh.SshLink
import com.symo.tap2shell.transport.ssh.Tmux
import java.io.File
import java.io.IOException

class MoshProvider(private val context: Context) : TransportProvider {
    override val protocol = Protocol.MOSH
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport = MoshTransport(context, spec, env)

    companion object {
        const val DEFAULT_COMMAND = "mosh-server new -s -c 256 -l LANG=C.UTF-8"
        /** Versions of the bundled native libraries, such as "openssl=3.5.10". */
        fun nativeVersions(c: Context): List<String> = c.assets.open("native-versions.txt").bufferedReader().readLines().filter { it.isNotBlank() }
    }
}

/** Starts mosh-server over SSH, then switches to mosh-client (UDP). */
private class MoshTransport(private val context: Context, private val spec: SessionSpec, private val env: TransportEnv) : TerminalTransport {
    private val lock = Any()
    private var closed = false
    private var link: SshLink? = null
    private var client: PtyProcessTransport? = null
    private var size = PtySize(80, 24)
    @Volatile override var kept: Kept? = null
        private set

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        synchronized(lock) { this.size = size }
        val ssh = SshLink(requireNotNull(spec.endpoint), env)
        synchronized(lock) { if (closed) throw IOException("closed"); link = ssh }
        val reply: String; val ip: String
        try {
            ssh.connect()
            ip = ssh.remoteAddress ?: spec.endpoint!!.host
            var command = spec.moshCommand?.takeIf { it.isNotBlank() } ?: MoshProvider.DEFAULT_COMMAND
            // A command with "--" already says what to run
            val name = spec.keep?.takeIf { " -- " !in command }
            if (name != null) { kept = Tmux.prepare(ssh, name, size, spec.first).also { env.log("tmux session $name: ${it.name.lowercase()}") }; if (kept != Kept.NO_TMUX) command += " -- " + Tmux.attach(name) }
            reply = ssh.exec(command, 20_000, size)
        } finally { ssh.close(); synchronized(lock) { link = null } }
        val m = Regex("""MOSH CONNECT (\d{1,5}) ([A-Za-z0-9/+]{22})""").find(reply)
            ?: throw IOException("mosh-server: " + reply.trim().take(500).ifEmpty { "no reply" }).also { env.log(it.message!!) }
        env.log("mosh-server is waiting on UDP port ${m.groupValues[1]}, starting mosh-client for $ip") // the reply also contains the session key
        val exe = File(context.applicationInfo.nativeLibraryDir, "libmosh-client.so").path
        val vars = System.getenv().filterKeys { it != "LD_PRELOAD" } + mapOf(
            "MOSH_KEY" to m.groupValues[2], "TERM" to spec.termType, "LANG" to "C.UTF-8",
            "HOME" to context.filesDir.path, "MOSH_TITLE_NOPREFIX" to "1",
        )
        val c = PtyProcessTransport(listOf(exe, ip, m.groupValues[1]), vars, context.filesDir.path)
        val now = synchronized(lock) { if (closed) throw IOException("closed"); client = c; this.size }
        c.start(now, sink)
        val latest = synchronized(lock) { this.size }
        if (latest != now) c.resize(latest)
    }

    override fun write(data: ByteArray, offset: Int, length: Int) { synchronized(lock) { client }?.write(data, offset, length) }
    /** Mosh itself carries only the screen, so this logs in over SSH again. */
    override val attachments = Attachments { name, input, bytes, progress -> SshLink(requireNotNull(spec.endpoint), env).use { it.connect(); it.attach(name, input, bytes, progress) } }
    override fun resize(size: PtySize) { synchronized(lock) { this.size = size; client }?.resize(size) }
    override fun close() { val (l, c) = synchronized(lock) { closed = true; link to client }; l?.close(); c?.close() }
}
