package com.symo.tap2shell.transport.shizuku

import android.os.ParcelFileDescriptor
import android.os.Process
import com.symo.tap2shell.transport.PtySize
import com.symo.tap2shell.transport.TerminalTransport
import com.symo.tap2shell.transport.pty.PtyProcessTransport
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/**
 * Lives in a process started by Shizuku, not in the app. The terminal device stays here, and the app gets pipes:
 * SELinux may forbid an app to use a terminal that belongs to adb.
 */
class ShellService : IShell.Stub() {
    private class Shell(val pty: PtyProcessTransport) { val end = CompletableFuture<Int>() }
    private val shells = ConcurrentHashMap<Int, Shell>()

    override fun destroy() { shells.values.forEach { it.pty.close() }; exitProcess(0) }

    override fun start(id: Int, term: String, cols: Int, rows: Int, width: Int, height: Int): Array<ParcelFileDescriptor> {
        val root = Process.myUid() == 0; val home = if (File(HOME).canWrite()) HOME else "/"
        val env = System.getenv().filterKeys { it != "LD_PRELOAD" && it != "CLASSPATH" } + mapOf("HOME" to home, "TMPDIR" to HOME, "TERM" to term, "LANG" to "C.UTF-8", "SHELL" to SHELL, "USER" to if (root) "root" else "shell")
        val s = Shell(PtyProcessTransport(listOf(SHELL, "-l"), env, "/")); val output = ParcelFileDescriptor.createPipe(); val input = ParcelFileDescriptor.createPipe()
        val out = ParcelFileDescriptor.AutoCloseOutputStream(output[1])
        try {
            s.pty.start(PtySize(cols, rows, width, height), object : TerminalTransport.Sink {
                // The app is gone if writing fails
                override fun onData(data: ByteArray, offset: Int, length: Int) = try { out.write(data, offset, length) } catch (_: IOException) { s.pty.close() }
                override fun onClosed(exitCode: Int, error: String?) { s.end.complete(exitCode); runCatching { out.close() } }
            })
        } catch (e: Exception) { (output + input).forEach { runCatching { it.close() } }; throw IllegalStateException(e.message ?: e.toString()) } // other types do not pass through a binder
        shells[id] = s
        Thread({
            val b = ByteArray(16384)
            try { ParcelFileDescriptor.AutoCloseInputStream(input[0]).use { i -> while (true) { val n = i.read(b); if (n < 0) break; s.pty.write(b, 0, n) } } } catch (_: IOException) {}
            s.pty.close() // the app closed the session or died
        }, "input-$id").apply { isDaemon = true }.start()
        return arrayOf(output[0], input[1])
    }
    override fun resize(id: Int, cols: Int, rows: Int, width: Int, height: Int) { shells[id]?.pty?.resize(PtySize(cols, rows, width, height)) }
    override fun waitFor(id: Int): Int = shells[id]?.end?.get()?.also { shells.remove(id) } ?: -1
    override fun kill(id: Int) { shells[id]?.pty?.close() }

    private companion object { const val SHELL = "/system/bin/sh"; const val HOME = "/data/local/tmp" }
}
