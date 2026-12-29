package com.symo.tap2shell.transport

/** Reads hosts from an OpenSSH client configuration. The first value of an option wins, as in ssh itself; Match and Include are skipped. */
object SshConfig {
    class Jump(val user: String?, val host: String, val port: Int?)
    class Host(val alias: String, val address: String, val port: Int, val user: String?, val jumps: List<Jump>, val key: String?, val agent: Boolean, val family: IpFamily, val forwards: List<ForwardSpec>)

    private class Block(val patterns: List<String>) { val options = ArrayList<Pair<String, String>>() }

    fun parse(text: String): List<Host> {
        val blocks = arrayListOf(Block(listOf("*"))); var skip = false
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim(); if (line.isEmpty() || line[0] == '#') continue
            val m = Regex("""^(\w+)(?:\s*=\s*|\s+)(.*)$""").find(line) ?: continue; val name = m.groupValues[1].lowercase(); val value = m.groupValues[2].trim()
            when (name) {
                "host" -> { skip = false; blocks += Block(words(value)) }
                "match" -> skip = true
                else -> if (!skip) blocks.last().options += name to value
            }
        }
        return blocks.flatMap { it.patterns }.filter { '*' !in it && '?' !in it && !it.startsWith("!") }.distinct().mapNotNull { host(it, blocks) }
    }

    private fun words(s: String) = Regex(""""([^"]*)"|(\S+)""").findAll(s.substringBefore(" #")).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
    private fun fits(p: String, name: String) = Regex(p.map { when (it) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(it.toString()) } }.joinToString(""), RegexOption.IGNORE_CASE).matches(name)

    private fun host(alias: String, blocks: List<Block>): Host? {
        val all = blocks.filter { b -> b.patterns.none { it.startsWith("!") && fits(it.drop(1), alias) } && b.patterns.any { !it.startsWith("!") && fits(it, alias) } }.flatMap { it.options }
        fun one(n: String) = all.firstOrNull { it.first == n }?.let { words(it.second).firstOrNull() }
        val address = (one("hostname") ?: alias).replace("%%", "\u0000").replace("%h", alias).replace('\u0000', '%'); val port = (one("port") ?: "22").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (address.startsWith("-") || address.any { it.isWhitespace() }) return null
        val jumps = one("proxyjump")?.takeIf { !it.equals("none", true) }?.split(',')?.map { jump(it.trim()) ?: return null }.orEmpty()
        return Host(alias, address, port, one("user"), jumps, one("identityfile")?.takeIf { !it.equals("none", true) }?.substringAfterLast('/'), one("forwardagent").equals("yes", true),
            when (one("addressfamily")?.lowercase()) { "inet" -> IpFamily.V4; "inet6" -> IpFamily.V6; else -> IpFamily.AUTO }, all.mapNotNull { (n, v) -> forward(n, words(v)) }.distinct())
    }
    private fun jump(s: String): Jump? {
        val m = Regex("""^(?:ssh://)?(?:([^@]+)@)?(?:\[([^\]]+)]|([^:/\s]+))(?::(\d{1,5}))?/?$""").find(s) ?: return null; val g = m.groupValues
        return Jump(g[1].ifEmpty { null }, g[2].ifEmpty { g[3] }, g[4].toIntOrNull())
    }
    /** `[address:]port` and `host:port`; sockets are not supported. */
    private fun forward(name: String, v: List<String>): ForwardSpec? {
        fun port(s: String) = s.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }
        val from = port(v.firstOrNull() ?: return null) ?: return null; if (name == "dynamicforward") return ForwardSpec(ForwardMode.SOCKS, from)
        if (name != "localforward" && name != "remoteforward") return null
        val to = v.getOrNull(1) ?: return null; val host = to.substringBeforeLast(':', "").removeSurrounding("[", "]").ifEmpty { return null }; val p = port(to) ?: return null
        return if (name == "localforward") ForwardSpec(ForwardMode.LOCAL, from, host, p) else ForwardSpec(ForwardMode.REMOTE, p, host, from)
    }
}
