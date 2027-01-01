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
    private var last = 0
    /** A connection to a server with other settings. */
    private fun <T> other(setting: String?, f: (SshLink, List<String>) -> T): T {
        val p = freePort(); last = p; val c = File(dir, "cfg$p"); val lines = File(dir, "cfg").readLines().filterNot { it.startsWith("Port ") || it.startsWith("Subsystem") }
        c.writeText((lines + "Port $p" + listOfNotNull(setting)).joinToString("\n") + "\n")
        val d = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", c.path).redirectErrorStream(true).redirectOutput(File(dir, "log$p")).start()
        try {
            for (i in 1..50) { if (runCatching { Socket("127.0.0.1", p).close() }.isSuccess) break; Thread.sleep(100) }
            val s = Store(); val log = java.util.Collections.synchronizedList(ArrayList<String>())
            return SshLink(Endpoint("127.0.0.1", p, Credentials(user, privateKey = key.privateKey)), TransportEnv(s, s, { log += it })).use { it.connect(); f(it, log) }
        } finally { d.destroy() }
    }
    /** Without scp on the server the contents go through cat. */
    @Test fun scpWithoutScp() {
        val bin = File(dir, "bin").apply { mkdir() }; for (x in listOf("ls", "cat", "env", "mkdir", "rm", "mv")) Files.createSymbolicLink(File(bin, x).toPath(), File("/usr/bin/$x").toPath())
        other("SetEnv PATH=$bin") { l, log -> assertEquals("", l.exec("command -v scp", 5000)); l.scp().use(::fileCheck); assertEquals(1, log.count { "using cat" in it }) }
    }
    /** Each way SFTP can fail must be told apart, both in the error and in the log. */
    @Test fun sftpFailuresAreExplained() {
        fun failure(subsystem: String?): Pair<String, String> = other(subsystem?.let { "Subsystem sftp $it" }) { l, log ->
            val e = try { l.sftp(); throw AssertionError("SFTP opened") } catch (e: SftpUnavailable) { e } catch (e: IOException) { throw AssertionError((File(dir, "log$last").readLines().takeLast(8) + log.takeLast(8)).joinToString("\n") + e.stackTraceToString()) }; assertTrue("the connection is left for SCP", l.scp().list(dir.path).isNotEmpty())
            l.close(); Thread.sleep(300); println("$subsystem -> $e / ${e.cause}\n  " + log.takeLast(4).joinToString("\n  ")); e.message!! to log.joinToString("\n")
        }
        val off = failure(null); assertTrue(off.first, off.first.startsWith(SshLink.SFTP_REFUSED))
        var again = 0; repeat(12) { val gone = failure("/no/such/sftp-server"); assertTrue(gone.first, gone.first.startsWith(SshLink.SFTP_MISSING)); if ("logging in again" in gone.second) again++ }; println("logged in again: $again of 12")
        val quiet = failure("/bin/false"); assertTrue(quiet.first, quiet.first.startsWith(SshLink.SFTP_NOT_STARTED) && "exit code 1" in quiet.first)
        val noise = failure("/bin/echo Welcome to the server"); assertTrue(noise.first, noise.first.startsWith(SshLink.SFTP_NOISE) && "Welcome to the server" in noise.first)
        for ((m, log) in listOf(off, quiet, noise)) { assertTrue(log, "SFTP: failed: ${m.lines()[0]}" in log); assertFalse(log, "Caught an exception" in log) }
    }
    @Test fun sftp() = linked { l -> l.sftp().use(::fileCheck) }
    @Test fun scp() = linked { l -> l.scp().use(::fileCheck) }
    private fun fileCheck(f: RemoteFiles) {
        val d = "$dir/s [a]*?"; f.mkdir(d); assertTrue(f.home(), f.home().startsWith("/"))
        val data = ByteArray(3_000_000) { (it * 31).toByte() }
        f.upload(data.inputStream(), f.join(d, "файл*.bin"), data.size.toLong()) { true }
        for ((n, size) in listOf("файл2.bin" to 1L, "size unknown" to -1L)) f.upload("x".byteInputStream(), f.join(d, n), size) { true }
        f.upload("".byteInputStream(), f.join(d, "empty"), 0) { true }
        val odd = listOf("it's; \$(touch x) `id` \"q\"", " lead", "trail ", "back\\slash", "a -> b", "-rf", "tab\there", "new\nline")
        for (n in odd) f.upload("y".byteInputStream(), f.join(d, n), 1) { true }
        val l = f.list(d); assertEquals((odd + listOf("файл*.bin", "файл2.bin", "size unknown", "empty")).sorted(), l.map { it.name }.sorted())
        assertEquals(3_000_000L, l.first { it.name == "файл*.bin" }.size); assertTrue(l.all { !it.isDir && Math.abs(it.mtime - System.currentTimeMillis()) < 120_000 })
        for (n in listOf("файл*.bin" to data, odd[0] to "y".toByteArray(), "empty" to ByteArray(0))) { val o = ByteArrayOutputStream(); f.download(f.join(d, n.first), o) { true }; assertArrayEquals(n.second, o.toByteArray()) }
        for (n in odd) { val x = l.first { it.name == n }; f.rename(x.path, f.join(d, "moved")); assertTrue(f.exists(f.join(d, "moved"))); f.delete(f.list(d).first { it.name == "moved" }); assertFalse(f.exists(x.path)) }
        // A link to a directory opens like a directory, and deleting it keeps what it points to
        f.mkdir(f.join(d, "real")); f.upload("z".byteInputStream(), f.join(d, "real/z"), 1) { true }
        Files.createSymbolicLink(File(d, "link").toPath(), File(d, "real").toPath()); Files.createSymbolicLink(File(d, "dead").toPath(), File("/no/such").toPath())
        val links = f.list(d); assertEquals(setOf("real", "link"), links.filter { it.isDir }.map { it.name }.toSet()); assertTrue(links.first { it.name == "dead" }.isLink); assertTrue(f.exists(f.join(d, "dead")))
        assertEquals(listOf("z"), f.list(f.join(d, "link")).map { it.name }); f.delete(links.first { it.name == "link" }); assertTrue(File(d, "real/z").exists())
        var seen = 0L; f.download(f.join(d, "файл*.bin"), ByteArrayOutputStream()) { seen = it; it < 500_000 }; assertTrue("$seen", seen in 500_000..2_000_000)
        for (bad in listOf<() -> Unit>({ f.list("/no/such") }, { f.download("/no/such", ByteArrayOutputStream()) { true } }, { f.upload("x".byteInputStream(), "/no/such/x", 1) { true } }, { f.mkdir(d) }, { f.resolve("/no/such") }))
            println("error: " + assertThrows(Exception::class.java) { bad() }.message)
        assertEquals("still usable after errors", d, f.resolve(d)); f.delete(f.list(dir.path).first { it.path == d }); assertFalse(f.exists(d))
    }
    @Test fun attachments() {
        val home = File(dir, "ahome").apply { mkdir() }; val rc = File(home, ".bashrc")
        other("SetEnv HOME=$home BASH_ENV=$rc") { l, _ -> rc.writeText("cd '$home'\n")
            val base = l.exec("cd; pwd", 5000).trim(); val own = File(base, ".tap2shell"); val existed = own.exists(); val data = ByteArray(200_000) { it.toByte() }; val made = ArrayList<String>()
            try {
                for (size in listOf(data.size.toLong(), -1L)) made += l.attach("Снимок (1).png", data.inputStream(), size) { true }!!
                assertEquals(2, made.toSet().size); for (p in made) { assertTrue(p, p.startsWith("$own/Снимок__1_") && p.endsWith(".png")); assertArrayEquals(data, File(p).readBytes()) }
                if (!existed) assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(own.toPath())))
                val before = own.list()!!.toSet(); assertNull(l.attach("big", ByteArray(5_000_000).inputStream(), 5_000_000) { it < 1_000_000 }); assertEquals("pieces of a cancelled file", before, own.list()!!.toSet())
            } finally { made.forEach { File(it).delete() }; if (!existed) own.delete() }
        }
    }
    /** Cancelling, a drop in the middle and a big file, over both protocols. */
    @Test fun transfersSurviveTrouble() {
        for (scp in listOf(true, false)) {
            fun open(l: SshLink) = if (scp) l.scp() else l.sftp()
            val name = if (scp) "SCP" else "SFTP"; val d = File(dir, "trouble$scp").apply { mkdir() }; val chunk = ByteArray(1 shl 20) { (it * 13).toByte() }; val big = 60L shl 20
            fun source() = object : InputStream() { var left = big; var at = 0
                override fun read() = throw UnsupportedOperationException()
                override fun read(b: ByteArray, o: Int, n: Int): Int { if (left == 0L) return -1; val k = minOf(n.toLong(), left, (chunk.size - at).toLong()).toInt(); System.arraycopy(chunk, at, b, o, k); at = (at + k) % chunk.size; left -= k; return k } }
            linked { l -> val f = open(l)
                val t = System.nanoTime(); f.upload(source(), "$d/big", big) { true }; assertEquals(name, big, File(d, "big").length())
                var n = 0L; var good = true; val sink = object : OutputStream() { override fun write(b: Int) = throw UnsupportedOperationException(); override fun write(b: ByteArray, o: Int, c: Int) { for (i in 0 until c step 997) if (b[o + i] != chunk[((n + i) % chunk.size).toInt()]) good = false; n += c } }
                f.download("$d/big", sink) { true }; assertEquals(name, big, n); assertTrue("$name: damaged", good); println("$name: 120 MB in ${(System.nanoTime() - t) / 1_000_000} ms")
                // Cancelled both ways: at once, and the link stays usable
                for (up in listOf(true, false)) { val s = System.nanoTime(); var seen = 0L; val p = { b: Long -> seen = b; b < 3_000_000 }
                    if (up) f.upload(source(), "$d/part", big, p) else f.download("$d/big", OutputStream.nullOutputStream(), p)
                    assertTrue("$name: $seen", seen in 3_000_000..6_000_000); assertTrue("$name: cancelling took too long", System.nanoTime() - s < 10_000_000_000); assertEquals(listOf("big", "part").take(if (File(d, "part").exists()) 2 else 1), f.list(d.path).map { it.name }) }
            }
            // The connection breaks during a transfer: an error, not a hang and not a silently short file
            for (up in listOf(true, false)) { val l = SshLink(ep(), Store().let { TransportEnv(it, it) }); l.connect(); val f = open(l); val s = System.nanoTime()
                val cut = { b: Long -> if (b > 3_000_000) l.close(); true }
                val e = assertThrows("$name, upload $up", Exception::class.java) { if (up) f.upload(source(), "$d/part", big, cut) else f.download("$d/big", OutputStream.nullOutputStream(), cut) }
                println("$name, dropped, upload $up: $e"); assertTrue(System.nanoTime() - s < 25_000_000_000) }
        }
    }
    /** A broken transfer goes on over a new connection, and the result is the same file. */
    @Test fun transfersAreResumed() {
        val data = ByteArray(40 shl 20).also { java.util.Random(5).nextBytes(it) }; val src = File(dir, "resume src").apply { writeBytes(data) }
        for (scp in listOf(true, false)) for (at in listOf(0L, 1L, 5_000_003L, 39_000_000L)) {
            val name = "${if (scp) "SCP" else "SFTP"} at $at"; val up = "$dir/it's up $scp $at"; val out = ByteArrayOutputStream(); fun open(l: SshLink) = if (scp) l.scp() else l.sftp()
            fun broken(f: (RemoteFiles, (Long) -> Boolean) -> Unit) { if (at == 0L) return; val l = SshLink(ep(), Store().let { TransportEnv(it, it) }); l.connect(); val c = open(l); assertThrows(name, Exception::class.java) { f(c) { n -> if (n >= at) l.close(); true } } }
            broken { c, p -> c.download(src.path, out, p) }; broken { c, p -> c.upload(src.inputStream(), up, data.size.toLong(), p) }
            linked { l -> val c = open(l); var last = 0L; val p = { n: Long -> assertTrue("$name: back to $n", n >= last); last = n; true }
                assertEquals(data.size.toLong(), c.stat(src.path)!!.size); assertNull(c.stat("/no/such"))
                c.resumeDownload(src.path, out, out.size().toLong(), p); assertEquals(name, data.size.toLong(), last); assertArrayEquals(name, data, out.toByteArray())
                last = 0; val there = File(up).length(); println("$name: ${out.size()}, on the server $there"); c.resumeUpload(src.inputStream(), up, data.size.toLong(), p); assertEquals(name, data.size.toLong(), last); assertArrayEquals(name, data, File(up).readBytes())
                File(up).appendBytes(ByteArray(1)); assertThrows(name, IOException::class.java) { c.resumeUpload(src.inputStream(), up, data.size.toLong(), p) }; File(up).delete()
            }
        }
    }
    /** Text printed by the shell startup files must not be taken for a path, a listing or a file. */
    @Test fun scpWithTalkativeShell() {
        val home = File(dir, "home").apply { mkdir() }; val rc = File(home, ".bashrc"); val d = File(dir, "talk").apply { mkdir() }; File(d, "a b").writeText("data")
        other("SetEnv HOME=$home BASH_ENV=$rc") { l, _ -> rc.writeText("echo Welcome; echo 'drwxr-xr-x is not a file'\n")
            assertTrue("the shell is not talkative", "Welcome" in l.exec("true", 5000)); val f = l.scp()
            assertTrue(f.home().startsWith("/")); assertEquals(d.path, f.resolve(d.path)); assertEquals(listOf("a b"), f.list(d.path).map { it.name }); assertTrue(f.exists("$d/a b")); assertFalse(f.exists("$d/none"))
            for (e in listOf(assertThrows(IOException::class.java) { f.download("$d/a b", ByteArrayOutputStream()) { true } }, assertThrows(IOException::class.java) { f.upload("x".byteInputStream(), "$d/new", 1) { true } })) { println("noise: $e"); assertTrue(e.message, e.message!!.startsWith(SshLink.SFTP_NOISE) && "elcome" in e.message!!) }
            assertEquals("data", File(d, "a b").readText())
        }
    }
    @Test fun otherListings() {
        fun p(s: String, g: Boolean = false) = ListParser.parse(String(s.toByteArray(), Charsets.ISO_8859_1), g)
        val busybox = p("total 8\ndrwxr-xr-x    2 0        0             4096 Jan  5  2020 Мои файлы\n-rw-r--r--    1 1000     1000            7 Dec 24 13:05 a -> b\nlrwxrwxrwx    1 0        0                7 Dec 24 13:05 sh -> busybox\ncrw-rw-rw-    1 0        0           1,   3 Dec 24 13:05 null\n")
        assertEquals(listOf("Мои файлы", "a -> b", "sh", "null"), busybox.map { it.name }); assertEquals(listOf(true, false, false, false), busybox.map { it.isDir }); assertEquals(7L, busybox[1].size); assertTrue(busybox[2].isLink); assertTrue(busybox.all { it.mtime in 1..System.currentTimeMillis() + 3 * 86_400_000L })
        assertEquals("x y" to 12L, p("-rw-rw---- 1 0 1015 12 2024-02-03 04:05 x y\n").single().let { it.name to it.size })
        assertEquals("файл 1", p("-rw-r--r--+ 1 0 0 5 1700000000 \\321\\204\\320\\260\\320\\271\\320\\273\\ 1\n", true).single().name)
    }
}
