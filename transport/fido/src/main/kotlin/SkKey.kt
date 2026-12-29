package com.symo.tap2shell.transport.fido

import com.symo.tap2shell.transport.KeySigner
import com.symo.tap2shell.transport.PermanentError
import com.symo.tap2shell.transport.Prompter
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64

/** Strings and numbers of the SSH protocol. */
class SshWriter {
    private val o = ByteArrayOutputStream(); private val d = DataOutputStream(o)
    fun string(b: ByteArray) = apply { d.writeInt(b.size); d.write(b) }
    fun string(s: String) = string(s.toByteArray())
    fun mpint(n: BigInteger) = string(if (n.signum() == 0) ByteArray(0) else n.toByteArray())
    fun byte(n: Int) = apply { d.writeByte(n) }
    fun int(n: Int) = apply { d.writeInt(n) }
    fun raw(b: ByteArray) = apply { d.write(b) }
    val size get() = o.size()
    fun bytes(): ByteArray = o.toByteArray()
}
/** An ECDSA signature: ASN.1 as the hardware gives it to the form used by SSH. */
fun sshEcdsa(der: ByteArray): ByteArray {
    val b = ByteBuffer.wrap(der); if (b.get().toInt() != 0x30 || b.get().toInt() and 0xFF != b.remaining()) throw IOException("signature")
    fun int(): BigInteger { if (b.get().toInt() != 2) throw IOException("signature"); return BigInteger(ByteArray(b.get().toInt()).also(b::get)) }
    return SshWriter().mpint(int()).mpint(int()).bytes()
}

/** Asked through [Prompter.ask]: connect a security key. The answer is a [FidoDevice], or null if the user refused. */
class NeedSecurityKey(val error: String?)

/**
 * A key of `ssh-keygen -t ed25519-sk` or `ecdsa-sk`: the file has only a handle, which is useless without the device.
 * [flags]: 1 needs a touch, 4 needs a PIN or a fingerprint.
 */
class SkKey(private val type: String, private val point: ByteArray, val application: String, private val flags: Int, private val handle: ByteArray, val comment: String) {
    val publicBlob: ByteArray get() = SshWriter().string(type).apply { if (type == ECDSA) string("nistp256") }.string(point).string(application).bytes()
    val publicLine get() = "$type ${Base64.getEncoder().encodeToString(publicBlob)} $comment".trim()

    /** The file format of OpenSSH, without a passphrase. */
    fun write(): ByteArray {
        val check = SecureRandom().nextInt(); val p = SshWriter().int(check).int(check).string(type).apply { if (type == ECDSA) string("nistp256") }.string(point).string(application).byte(flags).string(handle).string("").string(comment)
        var i = 1; while (p.size % 8 != 0) p.byte(i++)
        val all = SshWriter().raw(MAGIC).string("none").string("none").string("").int(1).string(publicBlob).string(p.bytes()).bytes()
        return (BEGIN + "\n" + Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(all) + "\n-----END OPENSSH PRIVATE KEY-----\n").toByteArray()
    }

    fun signer() = object : KeySigner {
        override val publicKey = publicBlob; override val algorithm = type
        override fun sign(data: ByteArray, prompter: Prompter): ByteArray {
            val hash = Ctap.sha256(data); val a = withKey(prompter) { c, pin -> c.sign(application, handle, hash, flags and 4 != 0, pin) }
            return SshWriter().string(type).string(if (type == ECDSA) sshEcdsa(a.signature) else a.signature).byte(a.flags).int(a.counter).bytes()
        }
    }

    companion object {
        const val ED25519 = "sk-ssh-ed25519@openssh.com"; const val ECDSA = "sk-ecdsa-sha2-nistp256@openssh.com"
        const val LOCKED = "Keys of security keys must be saved without a passphrase"
        private val MAGIC = "openssh-key-v1\u0000".toByteArray(); private const val BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----"

        /** null if this is some other kind of key. */
        fun parse(file: ByteArray): SkKey? {
            val text = String(file, Charsets.ISO_8859_1).trim(); if (!text.startsWith(BEGIN)) return null
            return try {
                val b = ByteBuffer.wrap(Base64.getMimeDecoder().decode(text.substringAfter(BEGIN).substringBefore("-----END")))
                fun string(): ByteArray { val n = b.int; if (n !in 0..b.remaining()) throw IOException("key file"); return ByteArray(n).also(b::get) }
                if (!ByteArray(MAGIC.size).also(b::get).contentEquals(MAGIC)) return null
                val cipher = String(string()); string(); string(); if (b.int != 1) return null
                val kind = String(ByteBuffer.wrap(string()).let { p -> ByteArray(p.int.coerceIn(0, p.remaining())).also(p::get) }); if (kind != ED25519 && kind != ECDSA) return null
                if (cipher != "none") throw IllegalArgumentException(LOCKED)
                b.int; if (b.int != b.int) throw IOException("key file"); if (String(string()) != kind) throw IOException("key file"); if (kind == ECDSA) string()
                val point = string(); val app = String(string()); val flags = b.get().toInt() and 0xFF; val handle = string(); string(); SkKey(kind, point, app, flags, handle, String(string()))
            } catch (e: java.nio.BufferUnderflowException) { throw IOException("key file", e) }
        }

        /** Makes a new key pair on the device. Blocks; asks for the device and its PIN if needed. */
        fun create(prompter: Prompter, comment: String): SkKey {
            val c = withKey(prompter) { k, pin -> k.create("ssh:", "Tap2Shell", pin) }
            return if (c.y == null) SkKey(ED25519, c.x, "ssh:", 1, c.handle, comment) else SkKey(ECDSA, byteArrayOf(4) + c.x + c.y, "ssh:", 1, c.handle, comment)
        }

        /** An NFC key is taken away while its PIN is typed, so each attempt asks for the key again. */
        private fun <T> withKey(prompter: Prompter, f: (Ctap, String?) -> T): T {
            var pin: String? = null; var error: String? = null
            repeat(8) {
                val d = prompter.ask(NeedSecurityKey(error)) as FidoDevice? ?: throw PermanentError("cancelled")
                try { return d.use { f(Ctap(it), pin) } }
                catch (e: Ctap.NeedPin) { error = null; pin = prompter.askText("Security key", if (e.wrong) "Wrong PIN of the security key" else "PIN of the security key", true) ?: throw PermanentError("cancelled") }
                catch (e: IOException) { if (e.message == Ctap.PIN_BLOCKED || e.message == Ctap.NO_PIN) throw PermanentError(e.message, e); error = e.message ?: e.toString() }
            }
            throw PermanentError(error ?: Ctap.TIMEOUT)
        }
    }
}
