package com.symo.tap2shell

import com.symo.tap2shell.transport.HostKeyInfo
import com.symo.tap2shell.data.PhoneKeys
import com.symo.tap2shell.transport.Prompter
import com.symo.tap2shell.transport.fido.FidoDevice
import com.symo.tap2shell.transport.fido.NeedSecurityKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.security.Signature
import java.util.concurrent.CompletableFuture

sealed class Prompt(val owner: Any) {
    class Text(owner: Any, val title: String, val message: String, val secret: Boolean) : Prompt(owner) { val answer = CompletableFuture<String?>() }
    class HostKey(owner: Any, val key: HostKeyInfo, val known: List<HostKeyInfo>) : Prompt(owner) { val answer = CompletableFuture<Boolean>() }
    /** Use of a key in the phone: a fingerprint or the screen lock. */
    class Confirm(owner: Any, val signature: Signature) : Prompt(owner) { val answer = CompletableFuture<Signature?>() }
    class SecurityKey(owner: Any, val error: String?) : Prompt(owner) { val answer = CompletableFuture<FidoDevice?>() }
    fun cancel() { when (this) { is Text -> answer.complete(null); is HostKey -> answer.complete(false); is Confirm -> answer.complete(null); is SecurityKey -> answer.complete(null) } }
}

/** Queue of questions from background connection threads, shown by the root of the interface. */
class Prompts {
    val queue = MutableStateFlow<List<Prompt>>(emptyList())
    /** The security key at work: it waits for a touch and must stay near. */
    val touching = MutableStateFlow<FidoDevice?>(null)
    /** Created before the question is answered: a gap between the two would turn NFC off and lose the key. */
    inner class Touched(private val d: FidoDevice) : FidoDevice by d {
        init { touching.value = this }
        override fun close() { touching.compareAndSet(this, null); d.close() }
    }
    private fun <T> ask(p: Prompt, f: CompletableFuture<T>): T {
        queue.update { it + p }
        try { return f.get() } finally { queue.update { it - p } }
    }
    fun prompter(owner: Any) = object : Prompter {
        override fun askText(title: String, message: String, secret: Boolean): String? =
            Prompt.Text(owner, title, message, secret).let { ask(it, it.answer) }
        override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>): Boolean =
            Prompt.HostKey(owner, key, known).let { ask(it, it.answer) }
        override fun ask(question: Any): Any? = when (question) {
            is PhoneKeys.NeedConfirmation -> Prompt.Confirm(owner, question.signature).let { ask(it, it.answer) }
            is NeedSecurityKey -> Prompt.SecurityKey(owner, question.error).let { ask(it, it.answer) }
            else -> null
        }
    }
    fun cancel(owner: Any) = queue.value.filter { it.owner === owner }.forEach { it.cancel() }
}
