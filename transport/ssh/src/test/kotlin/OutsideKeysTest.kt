package com.symo.tap2shell.transport.ssh

import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.fido.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.interfaces.EdECPublicKey
import java.security.spec.*
import javax.crypto.*
import javax.crypto.spec.*

/** Security keys, keys in the phone and certificates against a real sshd. The security key itself is simulated from the CTAP2 specification. */
class OutsideKeysTest {
    /** What a FIDO2 key does with CTAP2 messages. */
    private class SoftKey(val ed: Boolean = true, var pin: String? = null) {
        val keys = HashMap<String, KeyPair>(); var counter = 41; var wrongPins = 0; private var token = ByteArray(32).also(SecureRandom()::nextBytes); val ecdh = ec()
        fun ec(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        fun fixed(n: BigInteger) = n.toByteArray().let { b -> ByteArray(32).also { b.copyInto(it, maxOf(0, 32 - b.size), maxOf(0, b.size - 32)) } }
        fun mac(hash: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(token, "x")); doFinal(hash) }.copyOf(16)
        fun handle(m: ByteArray): ByteArray = try { byteArrayOf(0) + run(m[0].toInt(), Cbor.map(m.copyOfRange(1, m.size))) } catch (e: IllegalStateException) { byteArrayOf(e.message!!.toInt(16).toByte()) }
        private fun auth(rp: String, flags: Int) = sha(rp.toByteArray()) + flags.toByte() + ByteBuffer.allocate(4).putInt(++counter).array()
        private fun check(a: Map<*, *>, at: Long, hash: ByteArray): Int { val given = a[at] as ByteArray?; if (given == null) return 0; if (!given.contentEquals(mac(hash))) error("33"); return 4 }
        private fun run(cmd: Int, a: Map<*, *>): ByteArray = when (cmd) {
            4 -> Cbor.encode(mapOf(1 to listOf("FIDO_2_0"), 4 to mapOf("up" to true, "clientPin" to (pin != null))))
            1 -> { val hash = a[1L] as ByteArray; val rp = (a[2L] as Map<*, *>)["id"] as String; val uv = check(a, 8, hash); if (pin != null && uv == 0) error("36")
                val pair = if (ed) KeyPairGenerator.getInstance("Ed25519").generateKeyPair() else ec(); val id = ByteArray(300).also(SecureRandom()::nextBytes); keys[id.contentToString()] = pair
                val cose = if (ed) linkedMapOf<Int, Any>(1 to 1, 3 to -8, -1 to 6, -2 to raw(pair.public as EdECPublicKey)) else (pair.public as ECPublicKey).w.let { linkedMapOf<Int, Any>(1 to 2, 3 to -7, -1 to 1, -2 to fixed(it.affineX), -3 to fixed(it.affineY)) }
                Cbor.encode(linkedMapOf(1 to "none", 2 to auth(rp, 0x41 or uv) + ByteArray(16) + byteArrayOf((id.size shr 8).toByte(), id.size.toByte()) + id + Cbor.encode(cose), 3 to emptyMap<Int, Int>())) }
            2 -> { val hash = a[2L] as ByteArray; val id = ((a[3L] as List<*>)[0] as Map<*, *>)["id"] as ByteArray; val pair = keys[id.contentToString()] ?: error("2e"); val uv = check(a, 6, hash)
                val data = auth(a[1L] as String, 1 or uv); val sig = Signature.getInstance(if (ed) "Ed25519" else "SHA256withECDSA").run { initSign(pair.private); update(data + hash); sign() }; Cbor.encode(linkedMapOf(2 to data, 3 to sig)) }
            6 -> if (a[2L] == 2L) (ecdh.public as ECPublicKey).w.let { Cbor.encode(mapOf(1 to linkedMapOf(1 to 2, 3 to -25, -1 to 1, -2 to fixed(it.affineX), -3 to fixed(it.affineY)))) } else {
                val k = a[3L] as Map<*, *>; val pub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, k[-2L] as ByteArray), BigInteger(1, k[-3L] as ByteArray)), (ecdh.public as ECPublicKey).params))
                val shared = sha(KeyAgreement.getInstance("ECDH").run { init(ecdh.private); doPhase(pub, true); generateSecret() }); fun aes(mode: Int, d: ByteArray) = Cipher.getInstance("AES/CBC/NoPadding").run { init(mode, SecretKeySpec(shared, "AES"), IvParameterSpec(ByteArray(16))); doFinal(d) }
                if (!aes(Cipher.DECRYPT_MODE, a[6L] as ByteArray).contentEquals(sha(pin!!.toByteArray()).copyOf(16))) { wrongPins++; error("31") }; Cbor.encode(mapOf(2 to aes(Cipher.ENCRYPT_MODE, token))) }
            else -> error("01")
        }
        private fun raw(k: EdECPublicKey) = k.encoded.let { it.copyOfRange(it.size - 32, it.size) }
    }
    /** USB side of the simulated key: packets, someone else's packets and "wait for a touch" messages. */
    private class Usb(val key: SoftKey) : HidDevice.Port {
        val out = java.util.ArrayDeque<ByteArray>(); var need = 0; var cmd = 0; val got = java.io.ByteArrayOutputStream(); val cid = byteArrayOf(1, 2, 3, 4)
        override fun write(packet: ByteArray) {
            assertEquals(64, packet.size); val c = packet[4].toInt() and 0xFF
            if (c >= 0x80) { cmd = c; need = (packet[5].toInt() and 0xFF shl 8) or (packet[6].toInt() and 0xFF); got.reset(); got.write(packet, 7, minOf(need, 57)) } else got.write(packet, 5, minOf(need - got.size(), 59))
            if (got.size() < need) return
            if (cmd == 0x86) reply(packet.copyOf(4), 0x86, got.toByteArray() + cid + byteArrayOf(2, 5, 0, 0, 4)) else { assertArrayEquals(cid, packet.copyOf(4)); out += byteArrayOf(9, 9, 9, 9, 0x90.toByte(), 0, 1, 5).copyOf(64); out += (cid + byteArrayOf(0xBB.toByte(), 0, 1, 2)).copyOf(64); reply(cid, 0x90, key.handle(got.toByteArray())) }
        }
        private fun reply(to: ByteArray, c: Int, d: ByteArray) {
            out += (to + c.toByte() + (d.size shr 8).toByte() + d.size.toByte() + d.copyOf(minOf(57, d.size))).copyOf(64); var at = 57; var n = 0
            while (at < d.size) { out += (to + (n++).toByte() + d.copyOfRange(at, minOf(d.size, at + 59))).copyOf(64); at += 59 }
        }
        override fun read(timeoutMs: Int): ByteArray? = out.poll()
        override fun close() {}
    }
    private class Nfc(val key: SoftKey) : NfcDevice.Card {
        val got = java.io.ByteArrayOutputStream(); var rest = ByteArray(0)
        override fun transceive(command: ByteArray): ByteArray {
            val ok = byteArrayOf(0x90.toByte(), 0); val ins = command[1].toInt() and 0xFF
            if (ins == 0xA4) return "FIDO_2_0".toByteArray() + ok
            if (ins == 0x10) { val n = command[4].toInt() and 0xFF; assertTrue(n <= 255); got.write(command, 5, n); if (command[0] == 0x90.toByte()) return ok; rest = key.handle(got.toByteArray()); got.reset() }
            val d = rest.copyOf(minOf(256, rest.size)); rest = rest.copyOfRange(d.size, rest.size); return d + if (rest.isEmpty()) ok else byteArrayOf(0x61, minOf(255, rest.size).toByte())
        }
        override fun close() {}
    }
    private class User(val key: SoftKey, val nfc: Boolean = false, vararg pins: String) : HostKeyStore, Prompter {
        val pins = ArrayDeque(pins.toList()); val asked = ArrayList<String>(); var touches = 0
        override fun find(host: String) = emptyList<HostKeyInfo>(); override fun replace(key: HostKeyInfo) {}; override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>) = true
        override fun askText(title: String, message: String, secret: Boolean): String? { asked += message; return pins.removeFirstOrNull() }
        override fun ask(question: Any): Any? { assertTrue(question is NeedSecurityKey); touches++; return if (nfc) NfcDevice(Nfc(key)) else HidDevice(Usb(key)) }
    }

    companion object {
        private val dir = Files.createTempDirectory("t2s").toFile(); private val port = ServerSocket(0).use { it.localPort }; private lateinit var sshd: Process; private val user = System.getProperty("user.name")
        private fun run(vararg c: String) { val p = ProcessBuilder(*c).redirectErrorStream(true).start(); val o = p.inputStream.readBytes(); assertEquals(String(o), 0, p.waitFor()) }
        @BeforeClass @JvmStatic fun up() {
            Assume.assumeTrue(File("/usr/sbin/sshd").exists()); run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", "$dir/host"); run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", "$dir/ca"); File("$dir/auth").writeText("")
            File(dir, "cfg").writeText("Port $port\nListenAddress 127.0.0.1\nHostKey $dir/host\nPidFile none\nAuthorizedKeysFile $dir/auth\nTrustedUserCAKeys $dir/ca.pub\nStrictModes no\nUsePAM no\nPasswordAuthentication no\nPermitRootLogin yes\nLogLevel VERBOSE\n")
            File("/run/sshd").mkdirs(); sshd = ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", "$dir/cfg").redirectErrorStream(true).redirectOutput(File(dir, "log")).start()
            repeat(50) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return; Thread.sleep(100) }; fail(File(dir, "log").readText())
        }
        @AfterClass @JvmStatic fun down() { if (::sshd.isInitialized) sshd.destroy(); dir.deleteRecursively() }
    }
    private fun allow(line: String) = File(dir, "auth").writeText(line + "\n")
    private fun login(c: Credentials, u: Prompter) { try { SshLink(Endpoint("127.0.0.1", port, c), TransportEnv(u, u as HostKeyStore)).use { it.connect(); assertEquals("ok\n", it.exec("echo ok", 5000)) } } catch (e: Exception) { throw AssertionError("${e.message}\n" + File(dir, "log").readText().takeLast(900), e) } }

    @Test fun securityKeyOfEveryKind() {
        for (ed in listOf(true, false)) for (nfc in listOf(false, true)) {
            val key = SoftKey(ed); val u = User(key, nfc); val sk = SkKey.create(u, "my key"); allow(sk.publicLine); val file = sk.write()
            File(dir, "sk").writeBytes(file); File(dir, "sk").setReadable(false, false); File(dir, "sk").setReadable(true, true); run("ssh-keygen", "-l", "-f", "$dir/sk")
            val info = Keys.parse(file, null); assertEquals(sk.publicLine, info.publicKey); assertFalse(info.encrypted); login(Credentials(user, privateKey = info.privateKey), u); assertEquals(2, u.touches); assertTrue(u.asked.isEmpty())
        }
    }
    @Test fun pinIsAskedAgainWhenWrong() {
        val key = SoftKey(pin = "1234"); val u = User(key, true, "0000", "1234", "1234"); val sk = SkKey.create(u, ""); assertEquals(listOf("PIN of the security key", "Wrong PIN of the security key"), u.asked); assertEquals(1, key.wrongPins)
        allow("verify-required " + sk.publicLine); val file = sk.write(); val strict = SkKey.parse(file)!!.let { k -> SkKey(SkKey.ED25519, k.publicBlob.let { b -> b.copyOfRange(4 + SkKey.ED25519.length + 4, 4 + SkKey.ED25519.length + 4 + 32) }, "ssh:", 5, k.javaClass.getDeclaredField("handle").apply { isAccessible = true }.get(k) as ByteArray, "") }
        login(Credentials(user, privateKey = strict.write()), u); assertEquals(3, u.asked.size)
    }
    @Test fun otherSecurityKeyIsRefused() {
        val u = User(SoftKey()); val sk = SkKey.create(u, ""); allow(sk.publicLine); val other = User(SoftKey()); val e = assertThrows(PermanentError::class.java) { SkKey.parse(sk.write())!!.signer().sign(ByteArray(5), other) }; assertEquals(Ctap.OTHER_KEY, e.message)
    }
    @Test fun damagedRepliesDoNotHang() {
        assertThrows(java.io.IOException::class.java) { Cbor.map(byteArrayOf(0xBA.toByte(), 0x7F, -1, -1, -1)) }; assertThrows(java.io.IOException::class.java) { Cbor.map(ByteArray(40) { 0x81.toByte() }) }
        assertNull(SkKey.parse("not a key".toByteArray())); assertNull(SkKey.parse(Keys.generate(KeyKind.ED25519, "x").privateKey)); assertThrows(Exception::class.java) { SkKey.parse(String(SkKey(SkKey.ED25519, ByteArray(32), "ssh:", 1, ByteArray(64), "").write()).lines().let { it.take(3) + it.last() }.joinToString("\n").toByteArray()) }
    }

    private fun phone(): KeySigner { val p = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }; val w = (p.public as ECPublicKey).w; val s = SoftKey()
        return object : KeySigner { override val algorithm = "ecdsa-sha2-nistp256"; override val publicKey = SshWriter().string(algorithm).string("nistp256").string(byteArrayOf(4) + s.fixed(w.affineX) + s.fixed(w.affineY)).bytes()
            override fun sign(data: ByteArray, prompter: Prompter) = SshWriter().string(algorithm).string(sshEcdsa(Signature.getInstance("SHA256withECDSA").run { initSign(p.private); update(data); sign() })).bytes() } }
    private fun line(k: KeySigner) = "${k.algorithm} " + java.util.Base64.getEncoder().encodeToString(k.publicKey)
    @Test fun keyOutsideTheApp() { val u = User(SoftKey()); repeat(20) { val k = phone(); allow(line(k)); login(Credentials(user, signer = k), u) } }

    private fun certify(publicLine: String): String { File(dir, "u.pub").writeText(publicLine + "\n"); run("ssh-keygen", "-q", "-s", "$dir/ca", "-I", "test", "-n", user, "-V", "+1h", "$dir/u.pub"); return File(dir, "u-cert.pub").readText() }
    /** The server knows only the authority, not the keys. */
    @Test fun certificates() {
        val u = User(SoftKey()); allow("")
        for (kind in KeyKind.entries) { val k = Keys.generate(kind, "c"); val c = Keys.certificate(certify(k.publicKey!!), k.publicKey); login(Credentials(user, privateKey = k.privateKey, certificate = c), u)
            assertThrows(IllegalArgumentException::class.java) { Keys.certificate(c, Keys.generate(kind, "other").publicKey) } }
        val p = phone(); login(Credentials(user, signer = p, certificate = Keys.certificate(certify(line(p)), line(p))), u)
        val sk = SkKey.create(u, ""); login(Credentials(user, privateKey = sk.write(), certificate = Keys.certificate(certify(sk.publicLine), sk.publicLine)), u)
        assertThrows(IllegalArgumentException::class.java) { Keys.certificate("ssh-ed25519 AAAA", null) }
    }
}
