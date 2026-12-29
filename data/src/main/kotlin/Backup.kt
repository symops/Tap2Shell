package com.symo.tap2shell.data

import com.symo.tap2shell.transport.DnsClient
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.IpFamily
import com.symo.tap2shell.transport.Protocol
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Moves data between phones. File: "T2SB", version (1 byte), PBKDF2-SHA256 iterations (4), salt (16), IV (12),
 * then JSON under AES-256-GCM. The header is authenticated together with the content.
 * The PIN, lock and security settings are not included: loading a file must not weaken the protection.
 */
object Backup {
    class NotBackup : Exception()
    class BadPassword : Exception()
    const val MIN_PASSWORD = 8; const val MAX_SIZE = 16 * 1024 * 1024
    private const val ITERATIONS = 600_000; private const val HEADER = 37
    private val MAGIC = "T2SB".toByteArray()

    private fun cipher(mode: Int, password: String, header: ByteArray): Cipher {
        val b = ByteBuffer.wrap(header, 5, 32); val n = b.int; val salt = ByteArray(16).also(b::get); val iv = ByteArray(12).also(b::get)
        if (n !in 100_000..5_000_000) throw NotBackup()
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, n, 256)).encoded
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(header) }
    }
    fun seal(json: JSONObject, password: String): ByteArray {
        val r = SecureRandom(); val h = ByteBuffer.allocate(HEADER).put(MAGIC).put(1).putInt(ITERATIONS).put(ByteArray(16).also(r::nextBytes)).put(ByteArray(12).also(r::nextBytes)).array()
        return h + cipher(Cipher.ENCRYPT_MODE, password, h).doFinal(json.toString().toByteArray())
    }
    fun isBackup(b: ByteArray) = b.size > HEADER + 16 && b.copyOf(4).contentEquals(MAGIC) && b[4] == 1.toByte()
    fun open(b: ByteArray, password: String): Content {
        if (!isBackup(b)) throw NotBackup()
        val plain = try { cipher(Cipher.DECRYPT_MODE, password, b.copyOf(HEADER)).doFinal(b, HEADER, b.size - HEADER) } catch (e: GeneralSecurityException) { throw BadPassword() }
        return try { Content(JSONObject(String(plain))) } catch (e: Exception) { throw NotBackup() }
    }

    private fun b64(b: ByteArray?) = b?.let { Base64.getEncoder().encodeToString(it) }
    private fun JSONObject.text(k: String) = if (isNull(k)) null else getString(k)
    private fun JSONObject.bytes(k: String) = text(k)?.let { Base64.getDecoder().decode(it) }
    private fun JSONObject.ref(k: String) = if (isNull(k)) null else getLong(k)
    private fun <T> JSONObject.rows(k: String, f: (JSONObject) -> T): List<T> = getJSONArray(k).let { a -> List(a.length()) { f(a.getJSONObject(it)) } }
    private fun <T> Iterable<T>.json(f: (T) -> Map<String, Any?>) = JSONArray(map { JSONObject(f(it)) })
    private fun port(n: Int, min: Int = 1) = n.also { require(it in min..65535) }

    /** An identity with decrypted secrets: exists only in memory. A key that lives in the phone cannot be read, so there is none here. */
    class Plain(val id: Long, val name: String, val username: String, val password: String?, val key: ByteArray?, val passphrase: String?, val publicKey: String?, val fingerprint: String?, val certificate: String? = null)

    /** A parsed and verified backup: known to be intact before anything is written to the database. */
    class Content(j: JSONObject) {
        val groups = j.rows("groups") { Group(it.getLong("id"), it.getString("name")) }
        val identities = j.rows("identities") { Plain(it.getLong("id"), it.getString("name"), it.getString("username"), it.text("password"), it.bytes("key"), it.text("passphrase"), it.text("publicKey"), it.text("fingerprint"), it.text("certificate")) }
        val snippets = j.rows("snippets") { Snippet(it.getLong("id"), it.getString("name"), it.getString("content")) }
        val connections = j.rows("connections") { val t = Protocol.valueOf(it.getString("type")); Connection(it.getLong("id"), it.getString("name"), t, it.getString("host"), port(it.getInt("port"), if (t == Protocol.LOCAL) 0 else 1),
            it.ref("identity"), it.ref("group"), it.ref("via"), it.ref("snippet"), it.getString("mosh"), it.getBoolean("ctrlH"), it.getBoolean("agent"), it.getBoolean("legacy"), it.getInt("used"), it.getLong("last"),
            IpFamily.valueOf(it.optString("family", "AUTO")), it.optBoolean("keep")) }
        val forwards = j.rows("forwards") { PortForward(it.getLong("id"), it.getString("name"), it.getLong("connection"), ForwardMode.valueOf(it.getString("mode")), port(it.getInt("local")), it.getString("host"), port(it.getInt("remote"), 0), it.getBoolean("browser")) }
        val hosts = j.rows("hosts") { KnownHost(it.getString("host"), it.getString("type"), it.getString("key"), it.getString("fingerprint")) }
        private val s = j.getJSONObject("settings")
        fun apply(p: Prefs) = p.copy(darkTheme = s.optInt("dark", p.darkTheme).coerceIn(0, 2), terminalTheme = s.optString("term", p.terminalTheme), fontSize = s.optInt("font", p.fontSize).coerceIn(6, 40),
            scrollback = s.optInt("rows", p.scrollback).coerceIn(1000, 50000), keepScreenOn = s.optBoolean("screenOn", p.keepScreenOn), volumeKeys = VolumeKeys.entries.find { it.name == s.optString("volume") } ?: p.volumeKeys,
            bell = s.optBoolean("bell", p.bell), extraKeys = s.optBoolean("extra", p.extraKeys), keys = s.optString("keys", p.keys), reconnect = s.optBoolean("reconnect", p.reconnect), topBar = s.optBoolean("topBar", p.topBar), notices = s.optBoolean("notices", p.notices), updates = s.optBoolean("updates", p.updates), dns = s.optString("dns", p.dns).takeIf { DnsClient.parseServers(it) != null } ?: p.dns)
        init {
            apply(Prefs())
            // A missing or cyclic jump host means damage: otherwise the connection would silently become direct.
            val by = connections.associateBy { it.id }
            connections.forEach { c -> val seen = hashSetOf(c.id); var v = c.viaId; while (v != null) { require(seen.add(v)); v = by.getValue(v).viaId } }
        }
    }

    /** Throws GeneralSecurityException if a stored secret cannot be decrypted. */
    suspend fun collect(dao: Dao, p: Prefs) = JSONObject(mapOf(
        "groups" to dao.allGroups().json { mapOf("id" to it.id, "name" to it.name) },
        "identities" to dao.allIdentities().json { mapOf("id" to it.id, "name" to it.name, "username" to it.username, "password" to Vault.openText(it.password), "key" to b64(it.privateKey?.let(Vault::open)), "passphrase" to Vault.openText(it.passphrase), "publicKey" to it.publicKey, "fingerprint" to it.fingerprint, "certificate" to it.certificate) },
        "snippets" to dao.allSnippets().json { mapOf("id" to it.id, "name" to it.name, "content" to it.content) },
        "connections" to dao.allConnections().json { mapOf("id" to it.id, "name" to it.name, "type" to it.type.name, "host" to it.host, "port" to it.port, "identity" to it.identityId, "group" to it.groupId, "via" to it.viaId, "snippet" to it.snippetId,
            "mosh" to it.moshCommand, "ctrlH" to it.backspaceCtrlH, "agent" to it.agentForwarding, "legacy" to it.legacyAlgorithms, "used" to it.useCount, "last" to it.lastUsed, "family" to it.family.name, "keep" to it.keepSession) },
        "forwards" to dao.allForwards().json { mapOf("id" to it.id, "name" to it.name, "connection" to it.connectionId, "mode" to it.mode.name, "local" to it.localPort, "host" to it.host, "remote" to it.remotePort, "browser" to it.openInBrowser) },
        "hosts" to dao.allHosts().json { mapOf("host" to it.host, "type" to it.type, "key" to it.keyBase64, "fingerprint" to it.fingerprint) },
        "settings" to JSONObject(mapOf("dark" to p.darkTheme, "term" to p.terminalTheme, "font" to p.fontSize, "rows" to p.scrollback, "screenOn" to p.keepScreenOn, "volume" to p.volumeKeys.name, "bell" to p.bell, "extra" to p.extraKeys, "keys" to p.keys, "reconnect" to p.reconnect, "topBar" to p.topBar, "notices" to p.notices, "updates" to p.updates, "dns" to p.dns)),
    ))

    /** All or nothing. Without [replace], equal records are not duplicated and known host keys do not change. */
    suspend fun restore(dao: Dao, c: Content, replace: Boolean) = dao.atomically {
        // A key that lives in this phone is not in the file, but it still works here
        val inPhone = dao.allIdentities().filter { it.phoneKey != null }.associate { it.publicKey to it.phoneKey }
        if (replace) { dao.clearForwards(); dao.unlinkConnections(); dao.clearConnections(); dao.clearIdentities(); dao.clearGroups(); dao.clearSnippets(); dao.clearHosts() }
        val oldGroups = dao.allGroups(); val groups = c.groups.associate { g -> g.id to (oldGroups.find { it.name == g.name }?.id ?: dao.save(g.copy(id = 0))) }
        val oldSnippets = dao.allSnippets(); val snippets = c.snippets.associate { s -> s.id to (oldSnippets.find { it.name == s.name && it.content == s.content }?.id ?: dao.save(s.copy(id = 0))) }
        val oldIds = dao.allIdentities()
        val ids = c.identities.associate { i -> i.id to (oldIds.find { o -> o.name == i.name && o.username == i.username && o.publicKey == i.publicKey && same(o, i) }?.id
            ?: dao.save(Identity(0, i.name, i.username, Vault.seal(i.password), i.key?.let(Vault::seal), Vault.seal(i.passphrase), i.publicKey, i.fingerprint, if (i.key == null) inPhone[i.publicKey] else null, i.certificate))) }
        val old = dao.allConnections(); val source = c.connections.associateBy { it.id }; val done = HashMap<Long, Long>()
        /** A jump host is saved before the connections that go through it. */
        suspend fun put(x: Connection): Long = done[x.id] ?: run {
            val via = x.viaId?.let { put(source.getValue(it)) }
            val n = x.copy(id = 0, identityId = x.identityId?.let(ids::get), groupId = x.groupId?.let(groups::get), snippetId = x.snippetId?.let(snippets::get), viaId = via)
            (old.find { it.copy(id = 0, useCount = 0, lastUsed = 0) == n.copy(useCount = 0, lastUsed = 0) }?.id ?: dao.save(n)).also { done[x.id] = it }
        }
        c.connections.forEach { put(it) }
        val oldForwards = dao.allForwards()
        c.forwards.forEach { f -> val n = f.copy(id = 0, connectionId = done[f.connectionId] ?: return@forEach); if (oldForwards.none { it.copy(id = 0) == n }) dao.save(n) }
        val known = dao.allHosts().map { it.host }.toSet(); c.hosts.filter { it.host !in known }.forEach { dao.save(it) }
    }
    private fun same(o: Identity, i: Plain) = runCatching { Vault.openText(o.password).orEmpty() == i.password.orEmpty() && Vault.openText(o.passphrase).orEmpty() == i.passphrase.orEmpty() && (o.privateKey?.let(Vault::open) ?: ByteArray(0)).contentEquals(i.key ?: ByteArray(0)) }.getOrDefault(false)
}
