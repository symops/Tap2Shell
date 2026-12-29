package com.symo.tap2shell.data

import com.symo.tap2shell.transport.SshConfig

/** Turns hosts of an OpenSSH configuration into connections, identities and forwards. */
object ConfigImport {
    /** Hosts whose name is already taken are skipped; jump hosts come along even if they were not chosen. Returns the number of new connections. */
    suspend fun save(dao: Dao, all: List<SshConfig.Host>, chosen: Set<String>): Int {
        var added = 0
        dao.atomically {
            val taken = dao.allConnections().filter { it.name.isNotEmpty() }.associate { it.name to it.id }; val done = HashMap<String, Long>(); val hops = HashMap<List<Any?>, Long>(); val open = HashSet<String>()
            // One with a password is never reused: it would be sent to another server
            val identities = dao.allIdentities().filter { it.password == null }.associate { (it.name to it.username) to it.id }.toMutableMap()
            suspend fun identity(user: String?, key: String?): Long? {
                if (user == null && key == null) return null; val name = listOfNotNull(user, key).joinToString(" · ")
                return identities[name to user.orEmpty()] ?: dao.save(Identity(name = name, username = user.orEmpty())).also { identities[name to user.orEmpty()] = it }
            }
            suspend fun put(h: SshConfig.Host): Long = taken[h.alias] ?: done[h.alias] ?: run {
                require(open.add(h.alias)) { "ProxyJump: ${h.alias}" }
                var via: Long? = null
                for (j in h.jumps) {
                    val known = all.find { it.alias == j.host && (j.user == null || j.user == it.user) && (j.port == null || j.port == it.port) }; val before = via
                    via = if (known != null && before == null) put(known) else {
                        val address = known?.address ?: j.host; val port = j.port ?: known?.port ?: 22; val user = j.user ?: known?.user
                        hops[listOf(address, port, user, before)] ?: dao.save(Connection(name = j.host, host = address, port = port, identityId = identity(user, known?.key), viaId = before)).also { hops[listOf(address, port, user, before)] = it; added++ }
                    }
                }
                val id = dao.save(Connection(name = h.alias, host = h.address, port = h.port, identityId = identity(h.user, h.key), viaId = via, agentForwarding = h.agent, family = h.family)); added++; done[h.alias] = id
                h.forwards.forEach { f -> dao.save(PortForward(name = h.alias, connectionId = id, mode = f.mode, localPort = f.localPort, host = f.host, remotePort = f.remotePort)) }
                open.remove(h.alias); id
            }
            all.filter { it.alias in chosen }.forEach { put(it) }
        }
        return added
    }
}
