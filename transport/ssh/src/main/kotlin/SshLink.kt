package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.*
import com.symo.tap2shell.transport.*
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.net.Socket
import java.util.Base64

/** An authenticated SSH connection, through a chain of jump hosts if needed. */
class SshLink(private val endpoint: Endpoint, private val env: TransportEnv) : Closeable {
    private val jsch = JSch()
    private val parent = endpoint.via?.let { SshLink(it, env) }
    private val closers = ArrayList<Closeable>()
    @Volatile private var closed = false
    @Volatile private var session: Session? = null

    /** IP of the host; null if the connection goes through a jump host. */
    @Volatile var remoteAddress: String? = null
        private set
    val isConnected get() = session?.isConnected == true
    @Volatile private var socket: Socket? = null
    private val dialer = Dialer(endpoint.host, endpoint.port, endpoint.family, env.log, env.resolve)
    /** The phone no longer has the address this connection was made from: no replies will come, so there is no point in waiting for a timeout. */
    val orphaned: Boolean get() = parent?.orphaned ?: socket?.localAddress?.let { a -> !a.isLoopbackAddress && runCatching { NetworkInterface.getByInetAddress(a) == null }.getOrDefault(false) } ?: false

    fun connect() = try { login() } catch (e: Exception) { env.log("${endpoint.host}: failed: ${e.message ?: e}"); throw e }

    private fun login() {
        parent?.connect()
        env.log("SSH: ${endpoint.host} port ${endpoint.port}" + (parent?.let { " through ${it.endpoint.host}" } ?: "") + if (endpoint.legacyAlgorithms) ", legacy algorithms are allowed" else "")
        val c = endpoint.credentials
        val user = c.username?.takeIf { it.isNotBlank() }
            ?: env.prompter.askText(endpoint.host, "Login", false)?.takeIf { it.isNotBlank() }
            ?: throw PermanentError("no username")
        if (c.privateKey != null) addKey(c)
        jsch.instanceLogger = Steps()
        jsch.hostKeyRepository = Repository()
        val s = jsch.getSession(user, endpoint.host, endpoint.port)
        s.setConfig("StrictHostKeyChecking", "yes") // the decision is made in Repository.check()
        s.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        s.setConfig("MaxAuthTries", "6")
        if (endpoint.legacyAlgorithms) {
            append(s, "server_host_key", "ssh-rsa,ssh-dss")
            append(s, "PubkeyAcceptedAlgorithms", "ssh-rsa,ssh-dss")
            append(s, "kex", "diffie-hellman-group14-sha1,diffie-hellman-group-exchange-sha1,diffie-hellman-group1-sha1")
            for (d in listOf("s2c", "c2s")) {
                append(s, "cipher.$d", "aes256-cbc,aes192-cbc,aes128-cbc,3des-cbc"); append(s, "mac.$d", "hmac-sha1")
            }
        }
        s.userInfo = Dialog(user, c.password)
        if (parent != null) s.setProxy(Jump(parent)) else s.setSocketFactory(Direct())
        s.setServerAliveInterval(30_000)
        s.setServerAliveCountMax(4)
        s.setDaemonThread(true)
        session = s
        if (closed) throw IOException("closed")
        try { s.connect(30_000) } catch (e: JSchException) {
            close()
            generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is DialException }?.let { throw it }
            val m = e.message.orEmpty()
            if (m.contains("invalid server's version string")) throw PermanentError("The server does not support SSH-2 (SSH-1 is insecure and not supported)", e)
            throw if (m.startsWith("Auth") || m.contains("HostKey")) PermanentError(m, e) else IOException(m, e)
        }
        s.timeout = 0; env.log("logged in to ${endpoint.host} as $user")
        if (closed) { s.disconnect(); throw IOException("closed") }
    }

    private fun append(s: Session, key: String, extra: String) {
        val now = s.getConfig(key).orEmpty().split(',').filter { it.isNotBlank() }
        s.setConfig(key, (now + extra.split(',')).distinct().joinToString(","))
    }

    private fun addKey(c: Credentials) {
        var pass = c.passphrase
        repeat(4) {
            val pair = KeyPair.load(jsch, c.privateKey, null)
            try {
                if (!pair.isEncrypted || (pass != null && pair.decrypt(pass))) {
                    jsch.addIdentity("key", c.privateKey, null, pass?.toByteArray())
                    return
                }
            } finally { pair.dispose() }
            pass = env.prompter.askText(endpoint.host, "Key passphrase", true) ?: throw PermanentError("cancelled")
        }
        throw PermanentError("wrong key passphrase")
    }

    internal fun open(): Session = session?.takeIf { it.isConnected } ?: throw IOException("not connected")

    /** [pty] is for programs that check for a terminal (such as mosh-server 1.2). */
    fun exec(command: String, timeoutMs: Int, pty: PtySize? = null): String {
        val ch = open().openChannel("exec") as ChannelExec
        val out = ByteArrayOutputStream()
        try {
            ch.setCommand(command); if (pty != null) { ch.setPty(true); ch.setPtySize(pty.cols, pty.rows, pty.widthPx, pty.heightPx) }; ch.inputStream = null
            val both = object : OutputStream() {
                override fun write(b: Int) = synchronized(out) { out.write(b) }
                override fun write(b: ByteArray, o: Int, l: Int) = synchronized(out) { out.write(b, o, l) }
            }
            ch.setErrStream(both, true); ch.setOutputStream(both, true)
            ch.connect(timeoutMs)
            val end = System.nanoTime() + timeoutMs * 1_000_000L
            while (!ch.isClosed && System.nanoTime() < end && !closed) Thread.sleep(25)
        } finally { ch.disconnect() }
        return synchronized(out) { out.toString("UTF-8") }
    }

    fun forward(f: ForwardSpec) {
        val s = open()
        when (f.mode) {
            ForwardMode.LOCAL -> s.setPortForwardingL("127.0.0.1", f.localPort, f.host, f.remotePort)
            ForwardMode.REMOTE -> s.setPortForwardingR(f.remotePort, f.host, f.localPort)
            ForwardMode.SOCKS -> SocksServer(f.localPort) { host, port -> tunnel(host, port) }.also { synchronized(closers) { closers += it } }
        }
    }

    internal class Tunnel(val channel: Channel, val input: InputStream, val output: OutputStream) : Closeable {
        override fun close() = channel.disconnect()
    }

    internal fun tunnel(host: String, port: Int): Tunnel {
        val ch = open().openChannel("direct-tcpip") as ChannelDirectTCPIP
        ch.setHost(host); ch.setPort(port); ch.setOrgIPAddress("127.0.0.1"); ch.setOrgPort(0)
        val i = ch.inputStream; val o = ch.outputStream
        ch.connect(20_000)
        return Tunnel(ch, i, o)
    }

    fun sftp(): SftpClient {
        val ch = open().openChannel("sftp") as ChannelSftp
        ch.connect(20_000)
        return SftpClient(ch)
    }

    override fun close() {
        closed = true
        synchronized(closers) { closers.forEach { runCatching { it.close() } }; closers.clear() }
        dialer.close()
        session?.disconnect()
        parent?.close()
    }

    private inner class Direct : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket = dialer.connect().apply {
            tcpNoDelay = true
            remoteAddress = inetAddress.hostAddress; socket = this
        }
        override fun getInputStream(s: Socket): InputStream = s.getInputStream()
        override fun getOutputStream(s: Socket): OutputStream = s.getOutputStream()
    }

    private class Jump(private val via: SshLink) : Proxy {
        private var t: Tunnel? = null
        override fun connect(f: SocketFactory?, host: String, port: Int, timeout: Int) { t = via.tunnel(host, port) }
        override fun getInputStream() = t!!.input
        override fun getOutputStream() = t!!.output
        override fun getSocket(): Socket? = null
        override fun close() { t?.close() }
    }

    /** The steps of JSch worth reading; it does not log passwords, and unknown messages are dropped. */
    private inner class Steps : Logger {
        override fun isEnabled(level: Int) = level >= Logger.INFO
        override fun log(level: Int, message: String) { if (level >= Logger.WARN || KEEP.any { message.startsWith(it) }) env.log(message.take(1000)) }
    }

    private inner class Repository : HostKeyRepository {
        override fun check(host: String, key: ByteArray): Int {
            val b64 = Base64.getEncoder().encodeToString(key)
            val known = env.hostKeys.find(host)
            val info = HostKeyInfo(host, HostKey(host, key).type, b64, Keys.fingerprint(key)); val same = known.any { it.keyBase64 == b64 }
            env.log("host key: ${info.type} ${info.fingerprint}, " + if (same) "known" else if (known.isEmpty()) "new" else "CHANGED, was ${known.joinToString { it.fingerprint }}")
            if (same) return HostKeyRepository.OK
            val trusted = env.prompter.confirmHostKey(info, known); env.log(if (trusted) "host key accepted" else "host key rejected")
            if (trusted) { env.hostKeys.replace(info); return HostKeyRepository.OK }
            return if (known.isEmpty()) HostKeyRepository.NOT_INCLUDED else HostKeyRepository.CHANGED
        }
        override fun add(k: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID() = "tap2shell"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        // JSch uses this list to put the already known key type first.
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = env.hostKeys.find(host ?: return emptyArray())
            .filter { type == null || it.type == type }
            // An unreadable record must not break the login with an obscure error: check() compares the keys and warns.
            .mapNotNull { runCatching { HostKey(host, Base64.getDecoder().decode(it.keyBase64)) }.getOrNull() }.toTypedArray()
    }

    private inner class Dialog(private val user: String, stored: String?) : UserInfo, UIKeyboardInteractive {
        private var forPassword = stored
        private var forKeyboard = stored
        private var answer: String? = null
        override fun getPassphrase(): String? = null
        override fun promptPassphrase(message: String?) = false
        override fun getPassword() = answer
        override fun promptPassword(message: String?): Boolean {
            env.log(if (forPassword != null) "using the saved password" else "asking for the password")
            answer = forPassword ?: env.prompter.askText("$user@${endpoint.host}", "Password", true)
            forPassword = null
            return answer != null
        }
        override fun promptYesNo(message: String?) = false
        override fun showMessage(message: String) = env.prompter.showMessage(message)
        override fun promptKeyboardInteractive(dest: String?, name: String?, instr: String?, prompt: Array<String>, echo: BooleanArray): Array<String>? {
            // Supply the saved password once and only for an explicit password prompt, never for a 2FA code prompt.
            if (prompt.size == 1 && !echo[0] && forKeyboard != null && prompt[0].contains("password", true))
                return arrayOf(forKeyboard!!).also { forKeyboard = null; forPassword = null; env.log("using the saved password") }
            if (prompt.isNotEmpty()) env.log("the server asks to enter: ${prompt.joinToString { it.trim() }}")
            val title = "$user@${endpoint.host}"
            return Array(prompt.size) { i ->
                env.prompter.askText(title, listOf(name, instr, prompt[i]).filterNot { it.isNullOrBlank() }.joinToString("\n"), !echo[i]) ?: return null
            }
        }
    }

    private companion object {
        val KEEP = listOf("Remote version string", "Local version string", "kex: ", "server proposal: ", "Authentications that can continue", "Next authentication method", "Authentication succeeded", "Disconnecting from", "Caught an exception")
    }
}
