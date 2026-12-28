package com.symo.tap2shell.transport.ssh

import com.symo.tap2shell.transport.*
import org.junit.*
import org.junit.Assert.*
import java.io.*
import java.net.*
import java.nio.file.Files
import java.util.concurrent.*
import kotlin.concurrent.thread

/** Tests the module against a real sshd running on a free port of 127.0.0.1. */
class SshTest {
    companion object {
        private val dir = Files.createTempDirectory("t2s").toFile()
        private val port = freePort()
        private lateinit var sshd: Process
        private val user = System.getProperty("user.name")
        private val key = Keys.generate(KeyKind.ED25519, "test")
        private fun freePort() = ServerSocket(0).use { it.localPort }
        private fun run(vararg c: String) = ProcessBuilder(*c).redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() }

        @BeforeClass @JvmStatic fun up() {
            Assume.assumeTrue(File("/usr/sbin/sshd").exists())
            run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", "$dir/host")
            val all = KeyKind.entries.filter { it != KeyKind.ED25519 }.map { Keys.generate(it, it.name).also { k -> File(dir, it.name).writeBytes(k.privateKey) } } + key
            File(dir, "auth").writeText(all.joinToString("\n") { it.publicKey!! } + "\n")
            File(dir, "cfg").writeText("""
                Port $port
                ListenAddress 127.0.0.1
                HostKey $dir/host
                PidFile none
                AuthorizedKeysFile $dir/auth
                StrictModes no
                UsePAM no
                PasswordAuthentication no
                PermitRootLogin yes
                Subsystem sftp internal-sftp
            """.trimIndent())
            File("/run/sshd").mkdirs()
            sshd = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", "$dir/cfg").redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
            repeat(50) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return; Thread.sleep(100) }
            fail("sshd: " + File(dir, "log").readText())
        }
        @AfterClass @JvmStatic fun down() { if (::sshd.isInitialized) sshd.destroy(); dir.deleteRecursively() }
    }

    private class Store(var accept: Boolean = true) : HostKeyStore, Prompter {
        val keys = HashMap<String, HostKeyInfo>(); val asked = ArrayList<List<HostKeyInfo>>()
        override fun find(host: String) = listOfNotNull(keys[host])
        override fun replace(key: HostKeyInfo) { keys[key.host] = key }
        override fun askText(title: String, message: String, secret: Boolean): String? = null
        override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>): Boolean { asked += known; return accept }
    }
    private fun ep(k: ByteArray = key.privateKey, via: Endpoint? = null, pass: String? = null) = Endpoint("127.0.0.1", port, Credentials(user, privateKey = k, passphrase = pass), via)
    private fun <T> linked(e: Endpoint = ep(), s: Store = Store(), f: (SshLink) -> T): T = SshLink(e, TransportEnv(s, s)).use { it.connect(); f(it) }

    @Test fun allKeyKinds() {
        for (k in KeyKind.entries) {
            val b = if (k == KeyKind.ED25519) key.privateKey else File(dir, k.name).readBytes()
            assertEquals("ok\n", linked(ep(b)) { it.exec("echo ok", 5000) })
        }
    }
    @Test fun logShowsStepsWithoutSecrets() {
        File(dir, "logkey.pub").delete(); run("ssh-keygen", "-q", "-t", "ed25519", "-N", "sEcReT-1", "-f", "$dir/logkey"); File(dir, "auth").appendText(File(dir, "logkey.pub").readText()); val b = File(dir, "logkey").readBytes()
        fun log(e: Endpoint, s: Store = Store()) = java.util.Collections.synchronizedList(ArrayList<String>()).also { l -> runCatching { SshLink(e, TransportEnv(s, s, { l += it })).use { it.connect() } } }.toList().also(::println)
        val ok = log(ep(b, pass = "sEcReT-1")).joinToString("\n")
        for (x in listOf("SSH: 127.0.0.1 port $port", "trying 127.0.0.1", "connected to 127.0.0.1", "Remote version string: SSH-2.0-OpenSSH", "host key: ssh-ed25519 SHA256:", "host key accepted", "kex: ", "Next authentication method: publickey", "Authentication succeeded (publickey)", "logged in to 127.0.0.1 as $user")) assertTrue("no \"$x\" in\n$ok", x in ok)
        assertFalse(ok, "sEcReT" in ok || b.toString(Charsets.US_ASCII).lines()[1] in ok)
        assertTrue("host key rejected" in log(ep(), Store(accept = false)).joinToString("\n")); assertTrue(log(Endpoint("127.0.0.1", 1, Credentials(user))).last().startsWith("127.0.0.1: failed: "))
        assertTrue(log(ep(via = ep())).any { it == "SSH: 127.0.0.1 port $port through 127.0.0.1" })
    }
    @Test fun encryptedOpenSshKey() {
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "secret", "-f", "$dir/enc")
        File(dir, "auth").appendText(File(dir, "enc.pub").readText())
        val b = File(dir, "enc").readBytes()
        assertTrue(Keys.parse(b, null).encrypted)
        assertEquals("ok\n", linked(ep(b, pass = "secret")) { it.exec("echo ok", 5000) })
        assertThrows(IOException::class.java) { linked(ep(b, pass = "wrong")) { } }
    }
    @Test fun hostKeyIsRememberedAndChangeDetected() {
        val s = Store()
        linked(s = s) { }; linked(s = s) { }
        assertEquals(1, s.asked.size); assertTrue(s.asked[0].isEmpty())
        val h = s.keys.keys.single()
        val other = Keys.generate(KeyKind.ED25519, "x").publicKey!!.split(" ")[1]
        s.keys[h] = HostKeyInfo(h, "ssh-ed25519", other, "x"); s.accept = false
        assertThrows(IOException::class.java) { linked(s = s) { } }
        assertEquals(1, s.asked[1].size); assertEquals(other, s.keys[h]!!.keyBase64)
    }
    @Test fun jumpHost() = linked(ep(via = ep())) { assertEquals("ok\n", it.exec("echo ok", 5000)); assertNull(it.remoteAddress) }

    @Test fun shellIoResizeAndExitCode() {
        val s = Store(); val text = StringBuffer(); val done = CompletableFuture<Pair<Int, String?>>()
        val t = SshTransport(SessionSpec(Protocol.SSH, ep()), TransportEnv(s, s))
        t.start(PtySize(80, 24), object : TerminalTransport.Sink {
            override fun onData(data: ByteArray, offset: Int, length: Int) { text.append(String(data, offset, length)) }
            override fun onClosed(exitCode: Int, error: String?) { done.complete(exitCode to error) }
        })
        t.resize(PtySize(101, 37))
        // The test logs in to a real shell of the current user: keep its history clean
        "unset HISTFILE; stty size; echo \$TERM; exit 7\n".toByteArray().let { t.write(it, 0, it.size) }
        assertEquals(7 to null, done.get(10, TimeUnit.SECONDS))
        assertTrue(text.toString(), "37 101" in text && "xterm-256color" in text)
    }
    private fun echoServer() = ServerSocket(0).also { s -> thread(isDaemon = true) { while (!s.isClosed) runCatching { s.accept().use { it.getInputStream().copyTo(it.getOutputStream()) } } } }
    private fun check(s: Socket) = s.use { it.soTimeout = 5000; it.getOutputStream().write("ping".toByteArray()); assertEquals("ping", String(DataInputStream(it.getInputStream()).let { d -> ByteArray(4).also(d::readFully) })) }

    @Test fun forwards() = echoServer().use { srv ->
        linked { l ->
            val a = freePort(); l.forward(ForwardSpec(ForwardMode.LOCAL, a, "127.0.0.1", srv.localPort)); check(Socket("127.0.0.1", a))
            val b = freePort(); l.forward(ForwardSpec(ForwardMode.REMOTE, srv.localPort, "127.0.0.1", b)); check(Socket("127.0.0.1", b))
            val c = freePort(); l.forward(ForwardSpec(ForwardMode.SOCKS, c))
            for (addr in listOf(InetSocketAddress("127.0.0.1", srv.localPort), InetSocketAddress.createUnresolved("localhost", srv.localPort)))
                check(Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", c))).apply { connect(addr, 5000) })
        }
    }
    @Test fun sftp() = linked { l ->
        l.sftp().use { f ->
            val d = "$dir/s [a]*?"; f.mkdir(d)
            val data = ByteArray(3_000_000) { (it * 31).toByte() }
            f.upload(data.inputStream(), f.join(d, "файл*.bin")) { true }
            f.upload("x".byteInputStream(), f.join(d, "файл2.bin")) { true }
            assertEquals(listOf("файл*.bin", "файл2.bin"), f.list(d).map { it.name })
            val o = ByteArrayOutputStream(); f.download(f.join(d, "файл*.bin"), o) { true }; assertArrayEquals(data, o.toByteArray())
            f.rename(f.join(d, "файл2.bin"), f.join(d, "b")); f.delete(f.list(d).first { it.name == "файл*.bin" })
            assertEquals(listOf("b"), f.list(d).map { it.name })
            f.delete(f.list(dir.path).first { it.path == d }); assertFalse(f.exists(d))
        }
    }
}
