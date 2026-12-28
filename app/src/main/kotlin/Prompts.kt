package com.symo.tap2shell

import com.symo.tap2shell.transport.HostKeyInfo
import com.symo.tap2shell.transport.Prompter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CompletableFuture

sealed class Prompt(val owner: Any) {
    class Text(owner: Any, val title: String, val message: String, val secret: Boolean) : Prompt(owner) { val answer = CompletableFuture<String?>() }
    class HostKey(owner: Any, val key: HostKeyInfo, val known: List<HostKeyInfo>) : Prompt(owner) { val answer = CompletableFuture<Boolean>() }
    fun cancel() { when (this) { is Text -> answer.complete(null); is HostKey -> answer.complete(false) } }
}

/** Queue of questions from background connection threads, shown by the root of the interface. */
class Prompts {
    val queue = MutableStateFlow<List<Prompt>>(emptyList())
    private fun <T> ask(p: Prompt, f: CompletableFuture<T>): T {
        queue.update { it + p }
        try { return f.get() } finally { queue.update { it - p } }
    }
    fun prompter(owner: Any) = object : Prompter {
        override fun askText(title: String, message: String, secret: Boolean): String? =
            Prompt.Text(owner, title, message, secret).let { ask(it, it.answer) }
        override fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>): Boolean =
            Prompt.HostKey(owner, key, known).let { ask(it, it.answer) }
    }
    fun cancel(owner: Any) = queue.value.filter { it.owner === owner }.forEach { it.cancel() }
}
