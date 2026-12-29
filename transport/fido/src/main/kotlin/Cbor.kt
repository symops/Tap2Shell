package com.symo.tap2shell.transport.fido

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/** The part of CBOR used by CTAP2: integers, byte and text strings, arrays, maps, booleans. Maps are written in the order given. */
object Cbor {
    fun encode(v: Any): ByteArray = ByteArrayOutputStream().also { put(it, v) }.toByteArray()

    private fun head(o: ByteArrayOutputStream, major: Int, n: Long) {
        val m = major shl 5
        when {
            n < 24 -> o.write(m or n.toInt())
            n < 0x100 -> { o.write(m or 24); o.write(n.toInt()) }
            n < 0x10000 -> { o.write(m or 25); o.write((n shr 8).toInt()); o.write(n.toInt()) }
            else -> { o.write(m or 26); for (s in listOf(24, 16, 8, 0)) o.write((n shr s).toInt()) }
        }
    }
    private fun put(o: ByteArrayOutputStream, v: Any): Unit = when (v) {
        is Int -> if (v >= 0) head(o, 0, v.toLong()) else head(o, 1, -1L - v)
        is ByteArray -> { head(o, 2, v.size.toLong()); o.write(v) }
        is String -> v.toByteArray().let { head(o, 3, it.size.toLong()); o.write(it) }
        is List<*> -> { head(o, 4, v.size.toLong()); v.forEach { put(o, it!!) } }
        is Map<*, *> -> { head(o, 5, v.size.toLong()); v.forEach { (k, x) -> put(o, k!!); put(o, x!!) } }
        is Boolean -> o.write(if (v) 0xF5 else 0xF4)
        else -> throw IllegalArgumentException(v.javaClass.name)
    }

    /** Integers are returned as Long. The input comes from a device, so its lengths are not trusted. */
    fun decode(b: ByteBuffer, depth: Int = 0): Any? {
        if (depth > 8) throw IOException("CBOR: too deep")
        try {
            val h = b.get().toInt() and 0xFF; val low = h and 31
            val n: Long = when { low < 24 -> low.toLong(); low == 24 -> (b.get().toInt() and 0xFF).toLong(); low == 25 -> (b.short.toInt() and 0xFFFF).toLong(); low == 26 -> b.int.toLong() and 0xFFFFFFFFL; low == 27 -> b.long; else -> throw IOException("CBOR: length") }
            fun size() = if (n in 0..b.remaining()) n.toInt() else throw IOException("CBOR: length")
            return when (h shr 5) {
                0 -> n; 1 -> -1L - n
                2 -> ByteArray(size()).also(b::get); 3 -> String(ByteArray(size()).also(b::get))
                4 -> List(size()) { decode(b, depth + 1) }
                5 -> LinkedHashMap<Any?, Any?>().also { m -> repeat(size()) { val k = decode(b, depth + 1); m[k] = decode(b, depth + 1) } }
                7 -> when (low) { 20 -> false; 21 -> true; else -> null }
                else -> throw IOException("CBOR: type")
            }
        } catch (e: java.nio.BufferUnderflowException) { throw IOException("CBOR: the end is missing", e) }
    }
    fun map(b: ByteArray): Map<*, *> = if (b.isEmpty()) emptyMap<Any, Any>() else decode(ByteBuffer.wrap(b)) as? Map<*, *> ?: throw IOException("CBOR: not a map")
}
