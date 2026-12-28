package com.symo.tap2shell.transport.ssh

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/** SOCKS5 (CONNECT, без аутентификации), слушает только 127.0.0.1. Имена разрешает удалённая сторона. */
internal class SocksServer(port: Int, private val dial: (String, Int) -> SshLink.Tunnel) : Closeable {
    private val server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)) }
    private val clients = Collections.synchronizedSet(HashSet<Socket>())

    init {
        thread(name = "socks-$port", isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: IOException) { break }
                clients += s
                thread(name = "socks-client", isDaemon = true) {
                    try { serve(s) } catch (_: Exception) { } finally { runCatching { s.close() }; clients -= s }
                }
            }
        }
    }

    private fun serve(s: Socket) {
        s.tcpNoDelay = true
        s.soTimeout = 20_000
        val input = DataInputStream(s.getInputStream()); val out = s.getOutputStream()
        if (input.readUnsignedByte() != 5) return
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
        if (0.toByte() !in methods) { out.write(byteArrayOf(5, -1)); return }
        out.write(byteArrayOf(5, 0))
        input.readUnsignedByte(); val cmd = input.readUnsignedByte(); input.readUnsignedByte()
        val host = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
            3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.US_ASCII)
            4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
            else -> return out.write(reply(8))
        }
        val port = input.readUnsignedShort()
        if (cmd != 1) return out.write(reply(7))
        val t = try { dial(host!!, port) } catch (_: Exception) { return out.write(reply(5)) }
        t.use {
            out.write(reply(0)); s.soTimeout = 0
            val up = thread(name = "socks-up", isDaemon = true) {
                runCatching { input.copyTo(FlushingOutput(t.output)) }; runCatching { t.output.close() }
            }
            runCatching { t.input.copyTo(out) }
            runCatching { s.shutdownOutput() }
            up.join(5_000)
        }
    }

    private class FlushingOutput(private val o: java.io.OutputStream) : java.io.OutputStream() {
        override fun write(b: Int) { o.write(b); o.flush() }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); o.flush() }
    }

    private fun reply(code: Int) = byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)
    override fun close() { server.close(); synchronized(clients) { clients.toList() }.forEach { runCatching { it.close() } } }
}
