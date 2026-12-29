package com.symo.tap2shell.transport.fido

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom

/** A security key within reach. */
interface FidoDevice : Closeable {
    /** Sends a CTAP2 command with its parameters and returns the reply: a status byte and CBOR. Blocks while the key waits for a touch. */
    fun transact(message: ByteArray): ByteArray
}

/** CTAPHID: messages in 64-byte packets over USB. */
class HidDevice(private val port: Port) : FidoDevice {
    interface Port : Closeable {
        fun write(packet: ByteArray)
        /** null if nothing has arrived in [timeoutMs]. */
        fun read(timeoutMs: Int): ByteArray?
    }
    private var channel = BROADCAST

    init {
        val nonce = ByteArray(8).also(SecureRandom()::nextBytes); send(INIT, nonce)
        while (true) { val r = receive(INIT, 3000); if (r.size >= 12 && r.copyOf(8).contentEquals(nonce)) { channel = r.copyOfRange(8, 12); break } }
    }
    override fun transact(message: ByteArray): ByteArray { send(CBOR, message); return receive(CBOR, 60_000) }
    override fun close() = port.close()

    private fun send(cmd: Int, data: ByteArray) {
        val first = ByteArray(SIZE); channel.copyInto(first); first[4] = (cmd or 0x80).toByte(); first[5] = (data.size shr 8).toByte(); first[6] = data.size.toByte()
        var at = minOf(data.size, SIZE - 7); data.copyInto(first, 7, 0, at); port.write(first)
        var seq = 0
        while (at < data.size) { val p = ByteArray(SIZE); channel.copyInto(p); p[4] = seq++.toByte(); val n = minOf(data.size - at, SIZE - 5); data.copyInto(p, 5, at, at + n); at += n; port.write(p) }
    }
    private fun receive(cmd: Int, timeoutMs: Int): ByteArray {
        val end = System.nanoTime() + timeoutMs * 1_000_000L; val out = ByteArrayOutputStream(); var size = -1; var seq = 0
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000; if (left <= 0) throw IOException(Ctap.TIMEOUT)
            val p = port.read(left.toInt().coerceAtMost(1000)) ?: continue
            if (p.size < 7 || !p.copyOf(4).contentEquals(channel)) continue // a reply to another program
            val c = p[4].toInt() and 0xFF
            if (size < 0) {
                if (c == KEEPALIVE or 0x80) continue
                if (c == ERROR or 0x80) throw IOException("security key: error ${p[7]}")
                if (c != cmd or 0x80) continue
                size = (p[5].toInt() and 0xFF shl 8) or (p[6].toInt() and 0xFF); out.write(p, 7, minOf(size, p.size - 7))
            } else { if (c != seq++) throw IOException("security key: lost packet"); out.write(p, 5, minOf(size - out.size(), p.size - 5)) }
            if (out.size() >= size) return out.toByteArray()
        }
    }
    companion object { const val SIZE = 64; private val BROADCAST = ByteArray(4) { -1 }; private const val INIT = 6; private const val CBOR = 0x10; private const val KEEPALIVE = 0x3B; private const val ERROR = 0x3F }
}

/** CTAP2 in ISO 7816 commands over NFC. Short commands in a chain: every key and phone can do that. */
class NfcDevice(private val card: Card) : FidoDevice {
    interface Card : Closeable { fun transceive(command: ByteArray): ByteArray }
    init { val r = command(0, 0xA4, 4, byteArrayOf(0xA0.toByte(), 0, 0, 6, 0x47, 0x2F, 0, 1)); if (r.second != 0x9000) throw IOException(Ctap.NOT_FIDO) }
    override fun transact(message: ByteArray): ByteArray {
        var at = 0
        while (message.size - at > 255) { val sw = command(0x90, 0x10, 0, message.copyOfRange(at, at + 255)).second; if (sw != 0x9000) throw IOException("security key: ${sw.toString(16)}"); at += 255 }
        val out = ByteArrayOutputStream(); var (d, sw) = command(0x80, 0x10, 0, message.copyOfRange(at, message.size)); out.write(d)
        while (sw shr 8 == 0x61) { val r = split(card.transceive(byteArrayOf(0x80.toByte(), 0xC0.toByte(), 0, 0, sw.toByte()))); out.write(r.first); sw = r.second; if (out.size() > 65536) throw IOException("security key: too long") }
        if (sw != 0x9000) throw IOException("security key: ${sw.toString(16)}")
        return out.toByteArray()
    }
    override fun close() = card.close()
    private fun command(cla: Int, ins: Int, p1: Int, d: ByteArray) = split(card.transceive(byteArrayOf(cla.toByte(), ins.toByte(), p1.toByte(), 0, d.size.toByte()) + d + 0))
    private fun split(r: ByteArray): Pair<ByteArray, Int> { if (r.size < 2) throw IOException("security key: no reply"); return r.copyOf(r.size - 2) to ((r[r.size - 2].toInt() and 0xFF shl 8) or (r[r.size - 1].toInt() and 0xFF)) }
}
