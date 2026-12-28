package com.symo.tap2shell

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import com.symo.tap2shell.transport.LinkMonitor
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList

/** Watches the default network: when it appears, is lost, or changes its address. */
class NetworkMonitor(c: Context) : LinkMonitor {
    private data class Now(val online: Boolean, val changes: Int)
    private val cm = c.getSystemService(ConnectivityManager::class.java)
    private val now = MutableStateFlow(Now(cm.activeNetwork != null, 0))
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    override val online get() = now.value.online
    override val changes get() = now.value.changes
    override fun listen(f: () -> Unit): () -> Unit { listeners += f; return { listeners -= f } }

    /** Waits [ms], or until a network appears if there is none; a network change ends the wait. */
    suspend fun pause(ms: Long) {
        val seen = changes
        if (online) withTimeoutOrNull(ms) { now.first { it.changes != seen } }
        now.first { it.online }
    }
    private fun set(online: Boolean) { now.update { Now(online, it.changes + 1) }; listeners.forEach { it() } }

    init {
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var addresses: Set<String>? = null
            override fun onAvailable(n: Network) { addresses = null; set(true) }
            override fun onLost(n: Network) { addresses = null; set(false) }
            override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) {
                val a = l.linkAddresses.map { it.toString() }.toSet(); val old = addresses; addresses = a
                if (old != null && old != a) set(true)
            }
        })
    }
}
