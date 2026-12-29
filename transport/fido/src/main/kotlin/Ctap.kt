package com.symo.tap2shell.transport.fido

import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The commands of CTAP2 needed for SSH keys. */
class Ctap(private val device: FidoDevice) {
    /** The key wants its PIN. [wrong] is true if the one given does not fit. */
    class NeedPin(val wrong: Boolean) : IOException("PIN")
    class Assertion(val flags: Int, val counter: Int, val signature: ByteArray)
    /** [x], [y] of a P-256 key, or [x] alone of an Ed25519 key. */
    class Credential(val flags: Int, val handle: ByteArray, val x: ByteArray, val y: ByteArray?)

    private fun call(cmd: Int, args: Map<Int, Any>? = null): Map<*, *> {
        val r = device.transact(byteArrayOf(cmd.toByte()) + (args?.let(Cbor::encode) ?: ByteArray(0))); if (r.isEmpty()) throw IOException("security key: empty reply")
        when (val e = r[0].toInt() and 0xFF) {
            0 -> return Cbor.map(r.copyOfRange(1, r.size))
            0x31, 0x33 -> throw NeedPin(true)
            0x36 -> throw NeedPin(false)
            0x32, 0x34 -> throw IOException(PIN_BLOCKED)
            0x35 -> throw IOException(NO_PIN)
            0x2E -> throw IOException(OTHER_KEY)
            0x27, 0x2F, 0x3A -> throw IOException(TIMEOUT)
            else -> throw IOException("security key: error 0x${e.toString(16)}")
        }
    }

    /** Options such as clientPin and uv. */
    private val options by lazy { (call(4)[4L] as? Map<*, *>).orEmpty() }

    /** [verify]: the server or the key itself wants more than a touch: a PIN, or a fingerprint if the key has a reader. */
    fun sign(application: String, handle: ByteArray, hash: ByteArray, verify: Boolean, pin: String?): Assertion {
        val own = verify && pin == null && options["uv"] == true
        if (verify && !own && pin == null) throw if (options["clientPin"] == true) NeedPin(false) else IOException(NO_PIN)
        val args = linkedMapOf<Int, Any>(1 to application, 2 to hash, 3 to listOf(linkedMapOf("id" to handle, "type" to "public-key")), 5 to if (own) linkedMapOf("up" to true, "uv" to true) else mapOf("up" to true))
        if (pin != null) { args[6] = pinAuth(pin, hash); args[7] = 1 }
        val r = call(2, args); val auth = r[2L] as ByteArray
        if (auth.size < 37 || !auth.copyOf(32).contentEquals(sha256(application.toByteArray()))) throw IOException("security key: wrong reply")
        return Assertion(auth[32].toInt() and 0xFF, ByteBuffer.wrap(auth, 33, 4).int, r[3L] as ByteArray)
    }

    fun create(application: String, user: String, pin: String?): Credential {
        val hash = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        val args = linkedMapOf<Int, Any>(1 to hash, 2 to linkedMapOf("id" to application, "name" to application), 3 to linkedMapOf("id" to ByteArray(32).also(java.security.SecureRandom()::nextBytes), "name" to user, "displayName" to user),
            // Older keys know only the second kind
            4 to listOf(-8, -7).map { linkedMapOf("alg" to it, "type" to "public-key") })
        if (pin != null) { args[8] = pinAuth(pin, hash); args[9] = 1 } else if (options["clientPin"] == true && options["makeCredUvNotRqd"] != true) throw NeedPin(false)
        val b = ByteBuffer.wrap(call(1, args)[2L] as ByteArray)
        try {
            b.position(32); val flags = b.get().toInt() and 0xFF; b.position(b.position() + 4 + 16); if (flags and 0x40 == 0) throw IOException("security key: no key in the reply")
            val handle = ByteArray(b.short.toInt() and 0xFFFF).also(b::get); val key = Cbor.decode(b) as Map<*, *>
            return if (key[3L] == -7L) Credential(flags, handle, key[-2L] as ByteArray, key[-3L] as ByteArray) else Credential(flags, handle, key[-2L] as ByteArray, null)
        } catch (e: RuntimeException) { throw IOException("security key: wrong reply", e) }
    }

    /** PIN protocol 1: the PIN goes to the key encrypted and never leaves the phone otherwise. */
    private fun pinAuth(pin: String, hash: ByteArray): ByteArray {
        val theirs = call(6, linkedMapOf(1 to 1, 2 to 2))[1L] as Map<*, *>
        val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }; val w = (pair.public as ECPublicKey).w
        val spec = AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) }
        val point = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, theirs[-2L] as ByteArray), BigInteger(1, theirs[-3L] as ByteArray)), spec))
        val shared = sha256(KeyAgreement.getInstance("ECDH").run { init(pair.private); doPhase(point, true); generateSecret() })
        fun aes(mode: Int, d: ByteArray) = Cipher.getInstance("AES/CBC/NoPadding").run { init(mode, SecretKeySpec(shared, "AES"), IvParameterSpec(ByteArray(16))); doFinal(d) }
        val mine = linkedMapOf<Int, Any>(1 to 2, 3 to -25, -1 to 1, -2 to fixed(w.affineX), -3 to fixed(w.affineY))
        val token = aes(Cipher.DECRYPT_MODE, call(6, linkedMapOf(1 to 1, 2 to 5, 3 to mine, 6 to aes(Cipher.ENCRYPT_MODE, sha256(pin.toByteArray()).copyOf(16))))[2L] as ByteArray)
        return Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(token, "HmacSHA256")); doFinal(hash) }.copyOf(16)
    }

    companion object {
        const val TIMEOUT = "The security key was not touched in time"
        const val NOT_FIDO = "This is not a FIDO2 security key"
        const val OTHER_KEY = "This is another security key"
        const val PIN_BLOCKED = "The PIN of the security key is blocked"
        const val NO_PIN = "The security key has no PIN set"
        internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
        /** 32 bytes, big-endian. */
        internal fun fixed(n: BigInteger) = n.toByteArray().let { b -> ByteArray(32).also { b.copyInto(it, maxOf(0, 32 - b.size), maxOf(0, b.size - 32)) } }
    }
}
