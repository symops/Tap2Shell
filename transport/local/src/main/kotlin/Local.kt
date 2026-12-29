package com.symo.tap2shell.transport.local

import android.content.Context
import com.symo.tap2shell.transport.*
import com.symo.tap2shell.transport.pty.PtyProcessTransport
import java.io.File

/** The Android system shell with the permissions of the app; [adb] makes one with the permissions of adb. */
class LocalProvider(private val context: Context, private val adb: ((SessionSpec, TransportEnv) -> TerminalTransport)? = null) : TransportProvider {
    override val protocol = Protocol.LOCAL
    override fun create(spec: SessionSpec, env: TransportEnv): TerminalTransport {
        if (spec.adb) return (adb ?: throw PermanentError("not supported"))(spec, env)
        val home = File(context.filesDir, "home").apply { mkdirs() }
        val vars = System.getenv().filterKeys { it != "LD_PRELOAD" } + mapOf(
            "HOME" to home.path, "TMPDIR" to context.cacheDir.path, "TERM" to spec.termType,
            "LANG" to "C.UTF-8", "SHELL" to SHELL, "USER" to "android",
        )
        return PtyProcessTransport(listOf(SHELL, "-l"), vars, home.path, Attachments.into(File(home, ".tap2shell")))
    }
    private companion object { const val SHELL = "/system/bin/sh" }
}
