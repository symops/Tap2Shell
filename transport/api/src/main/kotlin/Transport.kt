package com.symo.tap2shell.transport

/** Размер псевдотерминала: в символах и в пикселях. */
data class PtySize(val cols: Int, val rows: Int, val widthPx: Int = 0, val heightPx: Int = 0)

/**
 * Поток байтов между терминалом и удалённой (или локальной) оболочкой.
 * Протоколы реализуют только этот интерфейс, экран терминала о них ничего не знает.
 */
interface TerminalTransport {
    /** Вызывается один раз в фоновом потоке; может блокироваться и бросать исключения. */
    fun start(size: PtySize, sink: Sink)
    fun write(data: ByteArray, offset: Int, length: Int)
    fun resize(size: PtySize)
    /** Идемпотентно, допустимо из любого потока, в том числе во время [start]. */
    fun close()
    /** Сеть телефона сменилась. Не должен блокировать; обязан закрыть соединение, адрес которого пропал. */
    fun networkChanged() {}

    interface Sink {
        fun onData(data: ByteArray, offset: Int, length: Int)
        /** [error] == null — штатное завершение. */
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
    /** Промежуточный узел (аналог ssh -J). */
    val via: Endpoint? = null,
    /** Разрешить ssh-rsa/SHA-1 и CBC для старого оборудования. */
    val legacyAlgorithms: Boolean = false,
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
    /** Заменяет все ранее известные ключи узла. */
    fun replace(key: HostKeyInfo)
}

/** Вопросы пользователю. Вызывается из фоновых потоков и блокирует их до ответа. */
interface Prompter {
    /** null — пользователь отказался. */
    fun askText(title: String, message: String, secret: Boolean): String?
    /** [known] пуст для нового узла, непуст — если ключ изменился. */
    fun confirmHostKey(key: HostKeyInfo, known: List<HostKeyInfo>): Boolean
    fun showMessage(message: String) {}
}

class TransportEnv(val prompter: Prompter, val hostKeys: HostKeyStore)

/** Точка подключения протокола к приложению: новый модуль = новая реализация + строка в реестре. */
interface TransportProvider {
    val protocol: Protocol
    fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport
}
