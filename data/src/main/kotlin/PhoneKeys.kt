package com.symo.tap2shell.data

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.symo.tap2shell.transport.KeySigner
import com.symo.tap2shell.transport.PermanentError
import com.symo.tap2shell.transport.Prompter
import com.symo.tap2shell.transport.fido.SshWriter
import com.symo.tap2shell.transport.fido.sshEcdsa
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** SSH keys (ECDSA P-256, the only kind all phones support) that are made inside the Android Keystore and cannot leave it. */
object PhoneKeys {
    /** Where the key really is: a separate chip, a protected part of the processor, or just the system. */
    enum class Place { CHIP, PROCESSOR, SYSTEM }
    class Made(val alias: String, val publicLine: String, val place: Place)
    /** Asked through [Prompter.ask]: let the user confirm the use of [signature]. The answer is the same signature, ready to use, or null. */
    class NeedConfirmation(val signature: Signature)

    const val GONE = "The key in the phone is no longer valid"
    private const val PREFIX = "ssh-"; private const val TYPE = "ecdsa-sha2-nistp256"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Before Android 11 only a fingerprint can confirm each use, so [strongBiometric] must be set up; later the screen lock will do. */
    fun canConfirm(c: Context, strongBiometric: Boolean) = if (Build.VERSION.SDK_INT >= 30) c.getSystemService(KeyguardManager::class.java).isDeviceSecure else strongBiometric

    fun create(c: Context, confirm: Boolean): Made {
        val alias = PREFIX + java.util.UUID.randomUUID()
        fun make(chip: Boolean) = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).apply {
                if (chip && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true)
                if (confirm) { setUserAuthenticationRequired(true); if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL) }
            }.build()); generateKeyPair()
        }
        // The chip may be declared but refuse this kind of key; its exception is a ProviderException too
        val pair = if (Build.VERSION.SDK_INT >= 28 && c.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) try { make(true) } catch (e: ProviderException) { make(false) } else make(false)
        val w = (pair.public as ECPublicKey).w; fun fixed(n: BigInteger) = n.toByteArray().let { b -> ByteArray(32).also { b.copyInto(it, maxOf(0, 32 - b.size), maxOf(0, b.size - 32)) } }
        val blob = SshWriter().string(TYPE).string("nistp256").string(byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)).bytes()
        return Made(alias, "$TYPE ${Base64.getEncoder().encodeToString(blob)} tap2shell-phone", place(alias)!!)
    }

    /** Before Android 9 a missing key may cause an exception instead of null. */
    private fun key(alias: String) = try { store().getKey(alias, null) as PrivateKey? } catch (e: java.security.UnrecoverableKeyException) { null }

    /** null if there is no such key: the data came from another phone, or the keys were erased. */
    fun place(alias: String): Place? {
        val k = key(alias) ?: return null
        val i = try { KeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java) } catch (e: ProviderException) { return null } // erased at this very moment
        if (Build.VERSION.SDK_INT >= 31) return when (i.securityLevel) { KeyProperties.SECURITY_LEVEL_STRONGBOX -> Place.CHIP; KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> Place.PROCESSOR; else -> Place.SYSTEM }
        @Suppress("DEPRECATION") return if (i.isInsideSecureHardware) Place.PROCESSOR else Place.SYSTEM
    }
    private fun confirmed(k: PrivateKey) = KeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java).isUserAuthenticationRequired

    /** Erases the keys that no identity refers to, such as one that was made but not saved. */
    fun keepOnly(aliases: Set<String>) = store().run { aliases().toList().filter { it.startsWith(PREFIX) && it !in aliases }.forEach(::deleteEntry) }

    fun signer(alias: String, publicLine: String) = object : KeySigner {
        override val algorithm = TYPE; override val publicKey: ByteArray = Base64.getDecoder().decode(publicLine.split(' ')[1])
        override fun sign(data: ByteArray, prompter: Prompter): ByteArray {
            val k = key(alias) ?: throw PermanentError(GONE)
            var s = Signature.getInstance("SHA256withECDSA")
            try { s.initSign(k) } catch (e: KeyPermanentlyInvalidatedException) { throw PermanentError(GONE, e) }
            if (confirmed(k)) s = prompter.ask(NeedConfirmation(s)) as Signature? ?: throw PermanentError("cancelled")
            s.update(data); return SshWriter().string(TYPE).string(sshEcdsa(s.sign())).bytes()
        }
    }
}
