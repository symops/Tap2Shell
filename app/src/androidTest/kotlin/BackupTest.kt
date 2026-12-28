package com.symo.tap2shell

import com.symo.tap2shell.data.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

/** Резервная копия: перенос целиком, без повторов, без молчаливых потерь. */
class BackupTest {
    private val dao get() = app.dao
    private val pass = "пароль-копии-1"
    @Before fun clean() { onMain { app.sessions.closeAll() }; app.deleteAll(); runBlocking { fill() } }
    @After fun after() = app.deleteAll()

    private suspend fun fill() {
        val g = dao.save(Group(name = "дом")); val s = dao.save(Snippet(name = "tmux", content = "tmux attach || tmux\nls"))
        val i = dao.save(Identity(name = "root", username = "root", password = Vault.seal("секрет \"1\""), privateKey = Vault.seal(byteArrayOf(0, 1, -1)), passphrase = Vault.seal("фраза"), publicKey = "ssh-ed25519 AAA", fingerprint = "SHA256:x"))
        // Узел сохранён раньше своего промежуточного: порядок строк в базе ничего не должен значить.
        val inner = dao.save(Connection(name = "внутри", host = "10.0.0.2", identityId = i, groupId = g, snippetId = s, useCount = 7, lastUsed = 5)); val jump = dao.save(Connection(name = "шлюз", host = "gw", port = 2222, legacyAlgorithms = true))
        dao.save(dao.connection(inner)!!.copy(viaId = jump)); dao.save(Connection(type = Protocol.LOCAL, port = 0, name = "тут"))
        dao.save(PortForward(name = "веб", connectionId = inner, mode = ForwardMode.SOCKS, localPort = 1080)); dao.save(KnownHost("gw", "ssh-ed25519", "AAAA", "SHA256:y"))
    }
    /** Содержимое без номеров строк: связи — по именам. */
    private suspend fun picture(): String {
        val c = dao.allConnections(); val g = dao.allGroups(); val s = dao.allSnippets(); val i = dao.allIdentities()
        return (c.map { x -> listOf(x.copy(id = 0, identityId = null, groupId = null, viaId = null, snippetId = null), i.find { it.id == x.identityId }?.name, g.find { it.id == x.groupId }?.name, s.find { it.id == x.snippetId }?.content, c.find { it.id == x.viaId }?.name) }.map { "$it" }.sorted() +
            i.map { "${it.name} ${it.username} ${Vault.openText(it.password)} ${it.privateKey?.let(Vault::open)?.toList()} ${Vault.openText(it.passphrase)} ${it.publicKey} ${it.fingerprint}" }.sorted() +
            dao.allForwards().map { f -> "${f.copy(id = 0, connectionId = 0)} ${c.find { it.id == f.connectionId }?.name}" }.sorted() + dao.allHosts().map { "$it" }.sorted() + g.map { it.name } + s.map { it.name }).joinToString("\n")
    }

    @Test fun movesEverythingAndHidesSecrets() = runBlocking {
        val before = picture(); val p = Prefs(fontSize = 21, keys = "ESC CTRL", reconnect = false, blockScreenshots = false)
        val file = Backup.seal(Backup.collect(dao, p), pass)
        for (x in listOf("секрет", "шлюз", "tmux", "SHA256")) assertFalse("в файле виден текст $x", String(file).contains(x))
        app.deleteAll(); assertNotEquals(before, picture())
        val c = Backup.open(file, pass); Backup.restore(dao, c, false); assertEquals(before, picture())
        val n = c.apply(Prefs()); assertEquals(21, n.fontSize); assertEquals("ESC CTRL", n.keys); assertFalse(n.reconnect); assertTrue("копия не ослабляет защиту", n.blockScreenshots)
        // Повторная загрузка ничего не множит, замена — тоже
        Backup.restore(dao, c, false); assertEquals(before, picture()); dao.save(Connection(name = "лишнее", host = "x")); Backup.restore(dao, c, true); assertEquals(before, picture())
    }
    @Test fun existingHostKeyIsNotReplaced() = runBlocking {
        val c = Backup.open(Backup.seal(Backup.collect(dao, Prefs()), pass), pass); dao.save(KnownHost("gw", "ssh-ed25519", "BBBB", "SHA256:z")); Backup.restore(dao, c, false); assertEquals("BBBB", dao.host("gw")!!.keyBase64)
    }
    @Test fun wrongPasswordDamageAndForeignFiles() = runBlocking {
        val file = Backup.seal(Backup.collect(dao, Prefs()), pass)
        assertThrows(Backup.BadPassword::class.java) { Backup.open(file, pass + "x") }
        for (at in listOf(12, 30, 60, file.size - 1)) assertThrows("байт $at", Backup.BadPassword::class.java) { Backup.open(file.clone().also { it[at] = (it[at] + 1).toByte() }, pass) }
        assertThrows(Backup.BadPassword::class.java) { Backup.open(file.copyOf(file.size - 5), pass) }
        for (b in listOf(ByteArray(0), "ssh".toByteArray(), ByteArray(500), file.clone().also { it[4] = 2 }, file.clone().also { it[5] = 127 })) assertThrows(Backup.NotBackup::class.java) { Backup.open(b, pass) }
    }
    @Test fun brokenLinksAreRefusedBeforeWriting() = runBlocking {
        fun broken(f: (JSONObject) -> Unit) { val j = JSONObject(runBlocking { Backup.collect(dao, Prefs()) }.toString()).also(f); assertThrows(Backup.NotBackup::class.java) { Backup.open(Backup.seal(j, pass), pass) } }
        broken { val a = it.getJSONArray("connections"); a.getJSONObject(1).put("via", a.getJSONObject(0).getLong("id")) } // цикл
        broken { it.getJSONArray("connections").getJSONObject(0).put("via", 999) }; broken { it.getJSONArray("connections").getJSONObject(0).put("port", 70000) }; broken { it.remove("snippets") }
    }
    /** Сбой посреди замены не должен оставить пользователя без данных. */
    @Test fun failedReplaceKeepsOldData() = runBlocking {
        val before = picture()
        assertTrue(runCatching { dao.atomically { dao.clearForwards(); dao.unlinkConnections(); dao.clearConnections(); dao.clearHosts(); error("сбой") } }.isFailure); assertEquals(before, picture())
    }
}
