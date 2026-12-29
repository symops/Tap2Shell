package com.symo.tap2shell

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.TransportProvider
import com.symo.tap2shell.transport.local.LocalProvider
import com.symo.tap2shell.transport.mosh.MoshProvider
import com.symo.tap2shell.transport.shizuku.ShizukuShell
import com.symo.tap2shell.transport.ssh.SshProvider
import com.symo.tap2shell.transport.telnet.TelnetProvider
import kotlinx.coroutines.*

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val dao by lazy { Db.open(this).dao() }
    val settings by lazy { Settings(this) }
    val prompts = Prompts()
    val logs = ConnectionLogs()
    val network by lazy { NetworkMonitor(this) }
    val lock by lazy { AppLock(settings) }

    /** Protocol registry. */
    val providers by lazy {
        listOf<TransportProvider>(SshProvider, TelnetProvider, MoshProvider(this), LocalProvider(this) { spec, env -> ShizukuShell(this, spec.termType, env.log) }).associateBy { it.protocol }
    }
    val sessions by lazy { Sessions(this) }

    override fun onCreate() { super.onCreate(); instance = this; locales = resources.configuration.locales }

    // --- Language: before Android 13 the system does not change it for Application, so we supply the resources ---
    private var locales: LocaleList? = null
    private val translated = Translated { baseContext }
    override fun getResources(): Resources = if (android.os.Build.VERSION.SDK_INT >= 33) super.getResources() else translated.get(settings.prefs.value.language, super.getResources())
    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c); translated.forget()
        if (c.locales != locales) { locales = c.locales; languageChanged() }
    }
    /** The notification and widget live outside the window and do not redraw themselves. */
    fun languageChanged() { sessions.changed(); ConnectionsWidget.refresh(this) }
    companion object { lateinit var instance: App private set }
}
val app get() = App.instance
