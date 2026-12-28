package com.symo.tap2shell.transport.local

import android.content.Context
import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.pty.PtyProcessTransport
import java.io.File

/** The Android system shell with the permissions of the app. */
class LocalProvider(private val context: Context) : TransportProvider {
    override val protocol = Protocol.LOCAL
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport {
        val home = File(context.filesDir, "home").apply { mkdirs() }
        val vars = System.getenv().filterKeys { it != "LD_PRELOAD" } + mapOf(
            "HOME" to home.path, "TMPDIR" to context.cacheDir.path, "TERM" to spec.termType,
            "LANG" to "C.UTF-8", "SHELL" to SHELL, "USER" to "android",
        )
        return PtyProcessTransport(listOf(SHELL, "-l"), vars, home.path)
    }
    private companion object { const val SHELL = "/system/bin/sh" }
}
