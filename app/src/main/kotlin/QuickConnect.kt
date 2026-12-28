package com.symo.tap2shell

import com.symo.tap2shell.data.Connection
import com.symo.tap2shell.transport.Protocol

/** «user@host:port», «[::1]:22», «ssh://user@host:port», «telnet://host». */
object QuickConnect {
    class Target(val connection: Connection, val user: String?)

    fun parse(text: String): Target? {
        var s = text.trim(); var type = Protocol.SSH
        Regex("^(ssh|mosh|telnet)://", RegexOption.IGNORE_CASE).find(s)?.let { type = Protocol.valueOf(it.groupValues[1].uppercase()); s = s.substring(it.range.last + 1).substringBefore('/') }
        // Passwords in links are not accepted; ;fingerprint=… of the ssh:// scheme is dropped.
        val user = if ('@' in s) s.substringBeforeLast('@').substringBefore(';').substringBefore(':') else null
        val m = Regex("""^(?:\[([0-9A-Fa-f:.%a-z]+)]|([^\s\[\]:/@]+)|([0-9A-Fa-f:]*:[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*))(?::(\d{1,5}))?$""").find(s.substringAfterLast('@')) ?: return null
        val host = m.groupValues.subList(1, 4).first { it.isNotEmpty() }
        val port = m.groupValues[4].ifEmpty { type.defaultPort.toString() }.toInt()
        if (port !in 1..65535 || host.startsWith("-") || user?.isEmpty() == true) return null
        return Target(Connection(type = type, host = host, port = port, name = (user?.let { "$it@" } ?: "") + host), user)
    }
}
