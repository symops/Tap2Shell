package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.symo.tap2shell.transport.fido.SkKey
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

enum class KeyKind(internal val type: Int, internal val bits: Int) {
    ED25519(KeyPair.ED25519, 0), ECDSA_256(KeyPair.ECDSA, 256), RSA_4096(KeyPair.RSA, 4096)
}

class KeyInfo(val privateKey: ByteArray, val publicKey: String?, val fingerprint: String?, val encrypted: Boolean)

object Keys {
    fun generate(kind: KeyKind, comment: String): KeyInfo {
        val p = if (kind.bits == 0) KeyPair.genKeyPair(JSch(), kind.type) else KeyPair.genKeyPair(JSch(), kind.type, kind.bits)
        p.publicKeyComment = comment
        val o = ByteArrayOutputStream(); p.writeOpenSSHv1PrivateKey(o, null)
        return describe(p, o.toByteArray(), comment).also { p.dispose() }
    }

    /** OpenSSH, PEM and PuTTY PPK. Throws if this is not a private key. */
    fun parse(privateKey: ByteArray, passphrase: String?): KeyInfo {
        SkKey.parse(privateKey)?.let { return KeyInfo(it.write(), it.publicLine, fingerprint(it.publicBlob), false) }
        val p = KeyPair.load(JSch(), privateKey, null)
        val locked = p.isEncrypted
        require(!locked || passphrase.isNullOrEmpty() || p.decrypt(passphrase)) { "wrong passphrase" }
        return describe(p, privateKey, p.publicKeyComment.orEmpty(), locked).also { p.dispose() }
    }

    private fun describe(p: KeyPair, priv: ByteArray, comment: String, encrypted: Boolean = false): KeyInfo {
        val blob = p.publicKeyBlob ?: return KeyInfo(priv, null, null, encrypted)
        val o = ByteArrayOutputStream(); p.writePublicKey(o, comment)
        return KeyInfo(priv, o.toString("UTF-8").trim(), fingerprint(blob), encrypted)
    }

    /** Checks a line of a *-cert.pub file; [publicKey] is the line of the key it must belong to. */
    fun certificate(text: String, publicKey: String?): String {
        val line = text.trim().lineSequence().first().trim(); val (type, blob) = certificateBlob(line)
        val b = ByteBuffer.wrap(blob); fun string() = ByteArray(b.int.also { require(it in 0..b.remaining()) { "certificate" } }).also(b::get)
        string(); string() // the type and a random number; then comes the key itself, without its type
        val key = publicKey?.trim()?.split(Regex("\\s+"))?.getOrNull(1)?.let { ByteBuffer.wrap(Base64.getDecoder().decode(it)) }
        if (key != null) {
            val plain = String(ByteArray(key.int).also(key::get)); require(type == plain.replace("@openssh.com", "") + "-cert-v01@openssh.com") { "certificate of another key" }
            val rest = ByteArray(key.remaining()).also(key::get); require(b.remaining() > rest.size && ByteArray(rest.size).also(b::get).contentEquals(rest)) { "certificate of another key" }
        }
        return line
    }
    internal fun certificateBlob(line: String): Pair<String, ByteArray> {
        val p = line.trim().split(Regex("\\s+")); require(p.size >= 2 && p[0].endsWith("-cert-v01@openssh.com")) { "not a certificate" }
        return p[0] to Base64.getDecoder().decode(p[1])
    }

    fun fingerprint(blob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
}
