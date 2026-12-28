package com.symo.tap2shell.transport.ssh

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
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

    /** OpenSSH, PEM и PuTTY PPK. Бросает исключение, если это не закрытый ключ. */
    fun parse(privateKey: ByteArray, passphrase: String?): KeyInfo {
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

    fun fingerprint(blob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
}
