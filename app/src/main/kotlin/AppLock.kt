package com.symo.tap2shell

import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.symo.tap2shell.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow

class AppLock(private val settings: Settings) {
    val locked = MutableStateFlow(settings.prefs.value.lock)
    private var hiddenAt = 0L
    fun onHidden() {
        hiddenAt = SystemClock.elapsedRealtime()
        // Lock when leaving, not when returning: otherwise the content could flash.
        settings.prefs.value.let { if (it.lock && it.lockAfterSec == 0) locked.value = true }
    }
    fun onShown() {
        val p = settings.prefs.value
        if (p.lock && hiddenAt != 0L && SystemClock.elapsedRealtime() - hiddenAt >= p.lockAfterSec * 1000L) locked.value = true
    }

    /** With an app PIN set, the system credential is not accepted: otherwise the PIN would be pointless. */
    private fun kinds(pin: Boolean) = if (pin) BIOMETRIC_WEAK else BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    fun systemAuthAvailable(a: FragmentActivity, pin: Boolean = settings.prefs.value.hasPin) =
        BiometricManager.from(a).canAuthenticate(kinds(pin)) == BiometricManager.BIOMETRIC_SUCCESS

    fun authenticate(a: FragmentActivity, ok: () -> Unit) {
        val pin = settings.prefs.value.hasPin
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(a.getString(R.string.unlock_title)).setAllowedAuthenticators(kinds(pin))
        if (pin) info.setNegativeButtonText(a.getString(R.string.use_pin))
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = ok()
        }).authenticate(info.build())
    }
}
