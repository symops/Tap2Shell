package com.symo.tap2shell.transport.pty

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.symo.tap2shell.transport.Attachments
import com.symo.tap2shell.transport.PtySize
import com.symo.tap2shell.transport.TerminalTransport
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

internal object PtyNative {
    init { System.loadLibrary("pty") }
    @JvmStatic external fun spawn(argv: Array<String>, env: Array<String>, cwd: String, cols: Int, rows: Int, w: Int, h: Int): IntArray
    @JvmStatic external fun resize(fd: Int, cols: Int, rows: Int, w: Int, h: Int)
    @JvmStatic external fun waitFor(pid: Int): Int
}

/** Runs a program in a pseudo-terminal. The basis of the local shell and mosh-client. */
class PtyProcessTransport(
    private val argv: List<String>,
    private val env: Map<String, String>,
    private val cwd: String,
    override val attachments: Attachments? = null,
) : TerminalTransport {
    private val lock = Any()
    private var pfd: ParcelFileDescriptor? = null
    private var output: FileOutputStream? = null
    private var pid = 0
    private var closed = false

    override fun start(size: PtySize, sink: TerminalTransport.Sink) {
        val fd: ParcelFileDescriptor; val child: Int
        synchronized(lock) {
            if (closed) throw IOException("closed")
            val r = PtyNative.spawn(argv.toTypedArray(), env.map { "${it.key}=${it.value}" }.toTypedArray(), cwd,
                size.cols, size.rows, size.widthPx, size.heightPx)
            if (r[1] <= 0) throw IOException("${argv[0]}: ${Os.strerror(-r[0])}")
            fd = ParcelFileDescriptor.adoptFd(r[0]); child = r[1]
            pfd = fd; pid = child; output = FileOutputStream(fd.fileDescriptor)
        }
        Thread({
            val buf = ByteArray(16384); val input = FileInputStream(fd.fileDescriptor)
            try {
                while (true) { val n = input.read(buf); if (n < 0) break; sink.onData(buf, 0, n) }
            } catch (_: IOException) { /* EIO: all processes have closed the terminal */ }
            val code = PtyNative.waitFor(child)
            synchronized(lock) { pid = 0; closed = true; output = null; runCatching { fd.close() }; pfd = null }
            sink.onClosed(code, null)
        }, "pty-$child").start()
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val o = synchronized(lock) { output } ?: return
        o.write(data, offset, length)
    }

    override fun resize(size: PtySize) = synchronized(lock) {
        pfd?.let { PtyNative.resize(it.fd, size.cols, size.rows, size.widthPx, size.heightPx) }; Unit
    }

    /** Ends the process; the reader thread closes the descriptor after collecting the exit code. */
    override fun close() = synchronized(lock) {
        closed = true
        if (pid > 0) { runCatching { Os.kill(-pid, OsConstants.SIGHUP) }; runCatching { Os.kill(pid, OsConstants.SIGKILL) } }
        Unit
    }
}
