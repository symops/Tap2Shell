package com.symo.tap2shell.transport

import java.io.Closeable
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

enum class IpFamily { AUTO, V4, V6 }

class DialException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Opens a TCP connection to a host with several addresses (a simplified RFC 8305, "Happy Eyeballs"):
 * IPv6 goes first, the next address is tried in parallel after a short delay or at once after a failure, the first to answer wins.
 */
class Dialer(private val host: String, private val port: Int, private val family: IpFamily = IpFamily.AUTO, private val log: (String) -> Unit = {},
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }) : Closeable {
    private class Result(val address: InetAddress, val socket: Socket, val error: Throwable?)
    private val open = HashSet<Socket>()
    private var done = false
    private var closed = false

    fun connect(timeoutMs: Int = 20_000): Socket {
        val all = try { resolve(host) } catch (e: Exception) { log("cannot resolve $host: ${e.message ?: e}"); throw e }
        val list = order(all, family)
        log("$host: ${all.joinToString { it.hostAddress.orEmpty() }}" + if (list.toSet() == all.toSet()) "" else "; will use: ${list.joinToString { it.hostAddress.orEmpty() }.ifEmpty { "none" }} (IP version: $family)")
        if (list.isEmpty()) throw DialException(if (family == IpFamily.V6) NO_V6 else NO_V4)
        val end = System.nanoTime() + timeoutMs * 1_000_000L; val results = LinkedBlockingQueue<Result>(); val errors = LinkedHashMap<InetAddress, Throwable>()
        var started = 0; var winner: Socket? = null
        try {
            while (true) {
                if (synchronized(open) { closed }) throw IOException("closed")
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) { list.take(started).forEach { errors.getOrPut(it) { log("${it.hostAddress} port $port: no answer"); SocketTimeoutException("timed out") } }; throw failure(errors) }
                if (started < list.size) start(list[started++], left.toInt(), results) else if (errors.size == list.size) throw failure(errors)
                val r = results.poll(if (started < list.size) minOf(STAGGER_MS, left) else left, TimeUnit.MILLISECONDS) ?: continue
                if (r.error != null) { log("${r.address.hostAddress} port $port: ${r.error.message ?: r.error}"); errors[r.address] = r.error; continue }
                log("connected to ${r.address.hostAddress} port $port"); winner = r.socket; return r.socket
            }
        } finally {
            // Attempts that lost the race must not leave connections behind, even if they succeed later.
            val rest = synchronized(open) { done = true; if (closed) winner = null; open.filter { it !== winner } }
            rest.forEach { runCatching { it.close() } }
        }
    }

    private fun start(a: InetAddress, timeoutMs: Int, results: LinkedBlockingQueue<Result>) {
        log("trying ${a.hostAddress} port $port"); val s = Socket(); synchronized(open) { open.add(s) }
        Thread({
            val e = runCatching { s.connect(InetSocketAddress(a, port), timeoutMs) }.exceptionOrNull()
            if (e != null || synchronized(open) { done }) runCatching { s.close() }
            results.add(Result(a, s, e))
        }, "dial").apply { isDaemon = true }.start()
    }

    private fun failure(errors: Map<InetAddress, Throwable>): IOException {
        val e = errors.entries.first()
        return if (errors.size == 1) e.value as? IOException ?: DialException(e.value.toString(), e.value)
        else DialException(errors.entries.joinToString("\n") { "${it.key.hostAddress}: ${it.value.message ?: it.value}" }, e.value)
    }

    /** Aborts [connect]; the socket it has already returned belongs to the caller. */
    override fun close() { val all = synchronized(open) { closed = true; if (done) return; open.toList() }; all.forEach { runCatching { it.close() } } }

    companion object {
        const val NO_V4 = "The host has no IPv4 address"
        const val NO_V6 = "The host has no IPv6 address"
        private const val STAGGER_MS = 300L

        fun order(all: List<InetAddress>, family: IpFamily): List<InetAddress> {
            val fit = all.distinct().filter { family == IpFamily.AUTO || (it is Inet6Address) == (family == IpFamily.V6) }
            // Dynamic DNS services use 127.0.0.1 as "no address": it would lead to the phone itself.
            val real = fit.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }.ifEmpty { fit }
            val (v6, v4) = real.partition { it is Inet6Address }
            return (0 until maxOf(v6.size, v4.size)).flatMap { listOfNotNull(v6.getOrNull(it), v4.getOrNull(it)) }
        }
    }
}
