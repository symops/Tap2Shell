package com.symo.tap2shell.transport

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

    interface Sink {
        fun onData(data: ByteArray, offset: Int, length: Int)
        /** [error] == null means a normal end. */
        fun onClosed(exitCode: Int, error: String?)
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
