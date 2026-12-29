package com.symo.tap2shell.transport

import java.io.InputStream
import java.net.InetAddress

/** Pseudo-terminal size, in characters and in pixels. */
data class PtySize(val cols: Int, val rows: Int, val widthPx: Int = 0, val heightPx: Int = 0)

/**
 * A byte stream between the terminal and a remote (or local) shell.
 * Protocols implement only this interface; the terminal screen knows nothing about them.
 */
interface TerminalTransport {
    /** Called once in a background thread; may block and throw. */
    fun start(size: PtySize, sink: Sink)
    fun write(data: ByteArray, offset: Int, length: Int)
    fun resize(size: PtySize)
    /** Idempotent, allowed from any thread, including during [start]. */
    fun close()
    /** The phone's network has changed. Must not block; must close a connection whose address is gone. */
    fun networkChanged() {}
    /** null if files cannot be handed to programs in this shell. */
    val attachments: Attachments? get() = null

    interface Sink {
        fun onData(data: ByteArray, offset: Int, length: Int)
        /** [error] == null means a normal end. */
        fun onClosed(exitCode: Int, error: String?)
    }
}

/** Puts a file where programs in the shell can read it, to refer to it by its path. */
fun interface Attachments {
    /** Blocks. [size] is negative if unknown; [progress] returns false to cancel. Returns the path, or null if cancelled. */
    fun put(name: String, input: InputStream, size: Long, progress: (Long) -> Boolean): String?

    companion object {
        /** A name that needs no quoting in a shell and hides nothing: letters of any language, digits and a few safe signs. */
        fun safeName(name: String): String = name.substringAfterLast('/').map { if (it.isLetterOrDigit() || it in "._-+") it else '_' }.joinToString("").trimStart('.', '-').takeLast(100).ifEmpty { "file" }
        /** "a.png", "a-2.png", "a-3.png"... until [taken] says no. */
        fun freeName(name: String, taken: (String) -> Boolean): String {
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            return generateSequence(1) { it + 1 }.map { if (it == 1) name else name.take(dot) + "-$it" + name.drop(dot) }.first { !taken(it) }
        }
        /** For shells on this device. */
        fun into(dir: java.io.File) = Attachments { name, input, _, progress ->
            dir.mkdirs(); val f = java.io.File(dir, freeName(safeName(name)) { java.io.File(dir, it).exists() }); var done = 0L; val b = ByteArray(65536)
            val whole = try { f.outputStream().use { o -> while (true) { val n = input.read(b); if (n < 0) break; o.write(b, 0, n); done += n; if (!progress(done)) return@use false }; true } } catch (e: Exception) { f.delete(); throw e }
            if (whole) f.path else { f.delete(); null }
        }
    }
}

enum class Protocol(val defaultPort: Int) { SSH(22), MOSH(22), TELNET(23), LOCAL(0) }

class Credentials(
    val username: String? = null,
    val password: String? = null,
    val privateKey: ByteArray? = null,
    val passphrase: String? = null,
)

class Endpoint(
    val host: String,
    val port: Int,
    val credentials: Credentials = Credentials(),
    /** Jump host (like ssh -J). */
    val via: Endpoint? = null,
    /** Allow ssh-rsa/SHA-1 and CBC for old equipment. */
    val legacyAlgorithms: Boolean = false,
    /** Ignored with [via]: the jump host resolves the name. */
    val family: IpFamily = IpFamily.AUTO,
)

enum class ForwardMode { LOCAL, REMOTE, SOCKS }

data class ForwardSpec(val mode: ForwardMode, val localPort: Int, val host: String = "127.0.0.1", val remotePort: Int = 0)

class SessionSpec(
    val protocol: Protocol,
    val endpoint: Endpoint? = null,
    val moshCommand: String? = null,
    val agentForwarding: Boolean = false,
    val termType: String = "xterm-256color",
    /** A local shell with the permissions of adb instead of those of the app. */
    val adb: Boolean = false,
)

data class HostKeyInfo(val host: String, val type: String, val keyBase64: String, val fingerprint: String)

interface HostKeyStore {
    fun find(host: String): List<HostKeyInfo>
    /** Replaces all previously known keys of the host. */
    fun replace(key: HostKeyInfo)
}

/** Questions to the user. Called from background threads, which block until there is an answer. */
interface Prompter {
    /** null means the user refused. */
    fun askText(title: String, message: String, secret: Boolean): String?
    /** [known] is empty for a new host and non-empty if the key has changed. */
    fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>): Boolean
    fun showMessage(message: String) {}
}

/** [log] receives the steps of connecting in plain English, like `ssh -v`. Never pass secrets to it: the user may share the log. */
class TransportEnv(val prompter: Prompter, val hostKeys: HostKeyStore, val log: (String) -> Unit = {}, val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() })

/** Where a protocol plugs into the app: a new module is a new implementation plus a line in the registry. */
interface TransportProvider {
    val protocol: Protocol
    fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport
}
