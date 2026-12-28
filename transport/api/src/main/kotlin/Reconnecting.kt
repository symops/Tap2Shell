package com.symo.tap2shell.transport

import java.io.IOException

/** Ошибка, при которой повторять бесполезно: неверный пароль, отказ пользователя, чужой ключ узла. */
class PermanentError(message: String?, cause: Throwable? = null) : IOException(message, cause)

interface LinkMonitor {
    val online: Boolean
    /** Растёт при каждой смене сети или адреса. */
    val changes: Int
    /** [f] вызывается при смене сети и не должна блокировать; возвращает отписку. */
    fun listen(f: () -> Unit): () -> Unit
}

object Backoff {
    const val LIMIT = 20
    /** Соединение, прожившее меньше, не обнуляет счётчик попыток: иначе узел, который сразу рвёт связь, опрашивался бы без пауз. */
    const val STABLE_MS = 30_000L
    fun delayMs(attempt: Int): Long = longArrayOf(0, 1_000, 2_000, 5_000, 10_000, 20_000, 30_000).let { it[attempt.coerceIn(0, it.size - 1)] }
}

/**
 * Восстанавливает оборванное соединение, не закрывая сеанс терминала: история на экране сохраняется.
 * Первое подключение не повторяется, штатный выход (error == null) не считается обрывом.
 */
class Reconnecting(
    private val enabled: () -> Boolean, private val net: LinkMonitor, private val events: Events, private val create: () -> TerminalTransport,
) : TerminalTransport {
    /** Вызывается в фоновых потоках. */
    interface Events {
        /** Возвращает сообщение для экрана терминала. */
        fun lost(): String
        fun greeting(): String
        fun restored()
    }

    private val lock = Object()
    private var inner: TerminalTransport? = null
    private var size = PtySize(80, 24)
    private var closed = false
    private var attempt = 0
    private var since = 0L
    private var forget: (() -> Unit)? = null

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        synchronized(lock) { this.size = size }
        val off = net.listen { synchronized(lock) { lock.notifyAll(); inner }?.networkChanged() }
        synchronized(lock) { if (closed) off() else forget = off }
        try { connect(sink, null) } catch (e: Exception) { unlisten(); throw e }
    }

    private fun connect(sink: TerminalTransport.Sink, greeting: String?) {
        val t = create()
        val s = synchronized(lock) { if (closed) throw IOException("closed"); inner = t; size }
        var hello = greeting?.toByteArray()
        synchronized(lock) { since = System.nanoTime() }
        t.start(s, object : TerminalTransport.Sink {
            override fun onData(data: ByteArray, offset: Int, length: Int) {
                hello?.let { hello = null; sink.onData(it, 0, it.size) }
                sink.onData(data, offset, length)
            }
            override fun onClosed(exitCode: Int, error: String?) {
                if (error != null && enabled() && !isClosed()) restore(sink, error) else { unlisten(); sink.onClosed(exitCode, error) }
            }
        })
        synchronized(lock) { since = System.nanoTime() }
    }

    /** Работает в потоке чтения прежнего соединения. */
    private fun restore(sink: TerminalTransport.Sink, error: String) {
        var last = error
        synchronized(lock) { if (System.nanoTime() - since > Backoff.STABLE_MS * 1_000_000) attempt = 0 }
        (RESET + events.lost()).toByteArray().let { sink.onData(it, 0, it.size) }
        var seen = net.changes
        while (attempt < Backoff.LIMIT) {
            synchronized(lock) {
                val end = System.nanoTime() + Backoff.delayMs(attempt) * 1_000_000
                // Без сети не пробуем вовсе и попытки не тратим; смена сети прерывает паузу.
                while (!closed && net.changes == seen && (!net.online || System.nanoTime() < end))
                    lock.wait(if (net.online) ((end - System.nanoTime()) / 1_000_000).coerceIn(1, 30_000) else 30_000)
                if (net.changes != seen) { seen = net.changes; attempt = 0 }
            }
            if (isClosed()) break
            if (!net.online) continue
            attempt++
            try { connect(sink, events.greeting()); events.restored(); return }
            catch (e: PermanentError) { last = e.message ?: e.toString(); break }
            catch (e: Exception) { last = e.message ?: e.toString() }
        }
        unlisten(); sink.onClosed(if (isClosed()) 0 else 1, last.takeUnless { isClosed() })
    }

    private fun isClosed() = synchronized(lock) { closed }
    private fun unlisten() { synchronized(lock) { forget.also { forget = null } }?.invoke() }

    override fun write(data: ByteArray, offset: Int, length: Int) { synchronized(lock) { inner }?.write(data, offset, length) }
    override fun resize(size: PtySize) { synchronized(lock) { this.size = size; inner }?.resize(size) }
    override fun close() { synchronized(lock) { closed = true; lock.notifyAll(); inner }?.close(); unlisten() }

    private companion object {
        /** Обрыв мог застать vim или tmux: прерываем недочитанную команду, выходим из второго экрана, выключаем мышь и прочие режимы. */
        const val RESET = "\u0018\u001b[?1049l\u001b7\u001b[r\u001b8\u001b[?1l\u001b>\u001b[?1000l\u001b[?1002l\u001b[?1003l\u001b[?1006l\u001b[?2004l\u001b[?25h\u001b[0m"
    }
}

/**
 * Помнит введённые пароли до закрытия сеанса, чтобы не спрашивать их при каждом переподключении.
 * Подставляет по одному разу за попытку; коды 2FA не запоминает.
 */
class Remembering(private val real: Prompter) : Prompter by real {
    private val said = HashMap<String, String>()
    private var replay = HashMap<String, String>()
    @Synchronized fun again() { replay = HashMap(said) }
    override fun askText(title: String, message: String, secret: Boolean): String? {
        val key = "$title\n$message"
        val keep = message == "Login" || message == "Key passphrase" || (secret && message.substringAfterLast('\n').contains("password", true) && !message.contains("one-time", true) && !message.contains("otp", true))
        if (keep) synchronized(this) { replay.remove(key) }?.let { return it }
        return real.askText(title, message, secret).also { if (keep && it != null) synchronized(this) { said[key] = it } }
    }
}
