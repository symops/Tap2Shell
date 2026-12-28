package com.symo.tap2shell.transport.telnet

import com.symo.tap2shell.transport.*
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.util.concurrent.*

class TelnetTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    @Test fun negotiationEscapingAndClose() = ServerSocket(0).use { srv ->
        val got = LinkedBlockingQueue<String>(); val done = CompletableFuture<String?>()
        val t = TelnetTransport("127.0.0.1", srv.localPort, "xterm-256color")
        t.start(PtySize(255, 24), object : TerminalTransport.Sink {
            override fun onData(data: ByteArray, offset: Int, length: Int) { got += String(data, offset, length, Charsets.ISO_8859_1) }
            override fun onClosed(exitCode: Int, error: String?) { done.complete(error) }
        })
        val s = srv.accept(); s.soTimeout = 5000; val o = s.getOutputStream(); val i = DataInputStream(s.getInputStream())
        fun expect(vararg v: Int) = assertArrayEquals(b(*v), ByteArray(v.size).also(i::readFully))
        o.write(b(255, 251, 1)); expect(255, 253, 1)            // WILL ECHO -> DO
        o.write(b(255, 251, 1, 255, 253, 39)); expect(255, 252, 39) // a repeat is ignored, an unknown option -> WONT
        o.write(b(255, 253, 31)); expect(255, 251, 31, 255, 250, 31, 0, 255, 255, 0, 24, 255, 240)
        o.write(b(255, 253, 24)); expect(255, 251, 24)
        o.write(b(255, 250, 24, 1, 255)); o.flush(); Thread.sleep(50); o.write(b(240)) // a break in the middle of a command
        expect(255, 250, 24, 0, *"xterm-256color".map { it.code }.toIntArray(), 255, 240)
        o.write(b(65, 255, 255, 66)); assertEquals("A\u00ffB", got.poll(5, TimeUnit.SECONDS))
        t.write(b(13, 255), 0, 2); expect(13, 0, 255, 255)
        s.close(); assertNull(done.get(5, TimeUnit.SECONDS))
    }
}
