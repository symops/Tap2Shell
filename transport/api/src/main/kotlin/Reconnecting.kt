package com.symo.tap2shell.transport

import java.io.IOException

/** An error that makes retrying pointless: wrong password, refusal by the user, unexpected host key. */
class PermanentError(message: String?, cause: Throwable? = null) : IOException(message, cause)

interface LinkMonitor {
    val online: Boolean
    /** Grows with every change of network or address. */
    val changes: Int
    /** [f] is called when the network changes and must not block; returns an unsubscribe function. */
    fun listen(f: () -> Unit): () -> Unit
}

object Backoff {
    const val LIMIT = 20
    /** A connection that lived less than this does not reset the attempt counter: otherwise a host that drops connections at once would be polled without pauses. */
    const val STABLE_MS = 30_000L
    fun delayMs(attempt: Int): Long = longArrayOf(0, 1_000, 2_000, 5_000, 10_000, 20_000, 30_000).let { it[attempt.coerceIn(0, it.size - 1)] }
}

/**
 * Restores a broken connection without closing the terminal session, so the history on the screen is kept.
 * The first connection is not retried; a normal exit (error == null) is not treated as a drop.
 */
class Reconnecting(
    private val enabled: () -> Boolean, private val net: LinkMonitor, private val events: Events, private val create: () -> TerminalTransport,
) : TerminalTransport {
    /** Called in background threads. */
    interface Events {
        /** Returns a message for the terminal screen. */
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

    /** Runs in the reader thread of the previous connection. */
    private fun restore(sink: TerminalTransport.Sink, error: String) {
        var last = error
        synchronized(lock) { if (System.nanoTime() - since > Backoff.STABLE_MS * 1_000_000) attempt = 0 }
        (RESET + events.lost()).toByteArray().let { sink.onData(it, 0, it.size) }
        var seen = net.changes
        while (attempt < Backoff.LIMIT) {
            synchronized(lock) {
                val end = System.nanoTime() + Backoff.delayMs(attempt) * 1_000_000
                // Without a network, do not try at all and do not use up attempts; a network change ends the pause.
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
    override val attachments get() = synchronized(lock) { inner }?.attachments
    override val kept get() = synchronized(lock) { inner }?.kept
    override fun close() { synchronized(lock) { closed = true; lock.notifyAll(); inner }?.close(); unlisten() }

    private companion object {
        /** The drop may have hit vim or tmux: abort an unfinished sequence, leave the alternate screen, turn off the mouse and other modes. */
        const val RESET = "\u0018\u001b[?1049l\u001b7\u001b[r\u001b8\u001b[?1l\u001b>\u001b[?1000l\u001b[?1002l\u001b[?1003l\u001b[?1006l\u001b[?2004l\u001b[?25h\u001b[0m"
    }
}

/**
 * Remembers entered passwords until the session is closed, so as not to ask for them on every reconnection.
 * Supplies each one once per attempt; does not remember 2FA codes.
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
