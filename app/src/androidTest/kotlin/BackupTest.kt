package com.symo.tap2shell

import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.IpFamily
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

/** Backup: everything is transferred, without duplicates or silent losses. */
class BackupTest {
    private val dao get() = app.dao
    private val pass = "пароль-копии-1"
    @Before fun clean() { onMain { app.sessions.closeAll() }; app.deleteAll(); runBlocking { fill() } }
    @After fun after() = app.deleteAll()

    private suspend fun fill() {
        val g = dao.save(Group(name = "home")); val s = dao.save(Snippet(name = "tmux", content = "tmux attach || tmux\nls"))
        val i = dao.save(Identity(name = "root", username = "root", password = Vault.seal("секрет \"1\""), privateKey = Vault.seal(byteArrayOf(0, 1, -1)), passphrase = Vault.seal("фраза"), publicKey = "ssh-ed25519 AAA", fingerprint = "SHA256:x", certificate = "ssh-ed25519-cert-v01@openssh.com AAAC"))
        // The host is saved before its jump host: the order of rows in the database must not matter.
        val inner = dao.save(Connection(name = "inner", host = "10.0.0.2", identityId = i, groupId = g, snippetId = s, useCount = 7, lastUsed = 5)); val jump = dao.save(Connection(name = "gateway", host = "gw", port = 2222, legacyAlgorithms = true, family = IpFamily.V6))
        dao.save(dao.connection(inner)!!.copy(viaId = jump)); dao.save(Connection(type = Protocol.LOCAL, port = 0, name = "here"))
        dao.save(PortForward(name = "web", connectionId = inner, mode = ForwardMode.SOCKS, localPort = 1080)); dao.save(KnownHost("gw", "ssh-ed25519", "AAAA", "SHA256:y"))
    }
    /** Content without row ids: links are expressed by name. */
    private suspend fun picture(): String {
        val c = dao.allConnections(); val g = dao.allGroups(); val s = dao.allSnippets(); val i = dao.allIdentities()
        return (c.map { x -> listOf(x.copy(id = 0, identityId = null, groupId = null, viaId = null, snippetId = null), i.find { it.id == x.identityId }?.name, g.find { it.id == x.groupId }?.name, s.find { it.id == x.snippetId }?.content, c.find { it.id == x.viaId }?.name) }.map { "$it" }.sorted() +
            i.map { "${it.name} ${it.username} ${Vault.openText(it.password)} ${it.privateKey?.let(Vault::open)?.toList()} ${Vault.openText(it.passphrase)} ${it.publicKey} ${it.fingerprint} ${it.certificate}" }.sorted() +
            dao.allForwards().map { f -> "${f.copy(id = 0, connectionId = 0)} ${c.find { it.id == f.connectionId }?.name}" }.sorted() + dao.allHosts().map { "$it" }.sorted() + g.map { it.name } + s.map { it.name }).joinToString("\n")
    }

    @Test fun movesEverythingAndHidesSecrets() = runBlocking {
        val before = picture(); val p = Prefs(fontSize = 21, keys = "ESC CTRL", reconnect = false, blockScreenshots = false, hideRecents = false)
        val file = Backup.seal(Backup.collect(dao, p), pass)
        for (x in listOf("секрет", "gateway", "tmux", "SHA256")) assertFalse("text visible in the file: $x", String(file).contains(x))
        app.deleteAll(); assertNotEquals(before, picture())
        val c = Backup.open(file, pass); Backup.restore(dao, c, false); assertEquals(before, picture())
        val n = c.apply(Prefs()); assertEquals(21, n.fontSize); assertEquals("ESC CTRL", n.keys); assertFalse(n.reconnect); assertTrue("a backup must not weaken the protection", n.blockScreenshots && n.hideRecents)
        // Loading again creates no duplicates, and neither does replacing
        Backup.restore(dao, c, false); assertEquals(before, picture()); dao.save(Connection(name = "extra", host = "x")); Backup.restore(dao, c, true); assertEquals(before, picture())
    }
    /** A key of the phone cannot leave it, but it must survive a restore on the same phone. */
    @Test fun keyOfThePhoneIsNotLost() = runBlocking {
        dao.save(Identity(name = "phone", publicKey = "ecdsa-sha2-nistp256 PHONE", phoneKey = "ssh-alias")); val file = Backup.seal(Backup.collect(dao, Prefs()), pass); val c = Backup.open(file, pass)
        for (replace in listOf(false, true)) { Backup.restore(dao, c, replace); assertEquals("ssh-alias", dao.allIdentities().single { it.name == "phone" }.phoneKey) }
        app.deleteAll(); Backup.restore(dao, c, false); assertNull(dao.allIdentities().single { it.name == "phone" }.phoneKey)
    }
    @Test fun existingHostKeyIsNotReplaced() = runBlocking {
        val c = Backup.open(Backup.seal(Backup.collect(dao, Prefs()), pass), pass); dao.save(KnownHost("gw", "ssh-ed25519", "BBBB", "SHA256:z")); Backup.restore(dao, c, false); assertEquals("BBBB", dao.host("gw")!!.keyBase64)
    }
    @Test fun wrongPasswordDamageAndForeignFiles() = runBlocking {
        val file = Backup.seal(Backup.collect(dao, Prefs()), pass)
        assertThrows(Backup.BadPassword::class.java) { Backup.open(file, pass + "x") }
        for (at in listOf(12, 30, 60, file.size - 1)) assertThrows("byte $at", Backup.BadPassword::class.java) { Backup.open(file.clone().also { it[at] = (it[at] + 1).toByte() }, pass) }
        assertThrows(Backup.BadPassword::class.java) { Backup.open(file.copyOf(file.size - 5), pass) }
        for (b in listOf(ByteArray(0), "ssh".toByteArray(), ByteArray(500), file.clone().also { it[4] = 2 }, file.clone().also { it[5] = 127 })) assertThrows(Backup.NotBackup::class.java) { Backup.open(b, pass) }
    }
    @Test fun brokenLinksAreRefusedBeforeWriting() = runBlocking {
        fun broken(f: (JSONObject) -> Unit) { val j = JSONObject(runBlocking { Backup.collect(dao, Prefs()) }.toString()).also(f); assertThrows(Backup.NotBackup::class.java) { Backup.open(Backup.seal(j, pass), pass) } }
        broken { val a = it.getJSONArray("connections"); a.getJSONObject(1).put("via", a.getJSONObject(0).getLong("id")) } // a cycle
        broken { it.getJSONArray("connections").getJSONObject(0).put("via", 999) }; broken { it.getJSONArray("connections").getJSONObject(0).put("port", 70000) }; broken { it.remove("snippets") }
    }
    /** Files of 1.2.0 have no address family. */
    @Test fun olderFileIsAccepted() = runBlocking {
        val j = JSONObject(Backup.collect(dao, Prefs()).toString()); j.getJSONArray("connections").let { a -> for (i in 0 until a.length()) a.getJSONObject(i).remove("family") }
        assertTrue(Backup.open(Backup.seal(j, pass), pass).connections.all { it.family == IpFamily.AUTO })
    }
    /** A failure in the middle of a replacement must not leave the user without data. */
    @Test fun failedReplaceKeepsOldData() = runBlocking {
        val before = picture()
        assertTrue(runCatching { dao.atomically { dao.clearForwards(); dao.unlinkConnections(); dao.clearConnections(); dao.clearHosts(); error("failure") } }.isFailure); assertEquals(before, picture())
    }
}
