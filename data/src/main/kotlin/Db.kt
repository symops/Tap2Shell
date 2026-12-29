package com.symo.tap2shell.data

import android.content.Context
import androidx.room.*
import com.symo.tap2shell.transport.ForwardMode
import com.symo.tap2shell.transport.HostKeyInfo
import com.symo.tap2shell.transport.HostKeyStore
import com.symo.tap2shell.transport.IpFamily
import com.symo.tap2shell.transport.Protocol
import kotlinx.coroutines.flow.Flow

interface Row { val id: Long }

@Entity(tableName = "groups")
data class Group(@PrimaryKey(autoGenerate = true) override val id: Long = 0, val name: String) : Row

/** Secrets are stored only encrypted, see [Vault]. */
@Entity(tableName = "identities")
class Identity(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0, val name: String, val username: String = "",
    val password: ByteArray? = null, val privateKey: ByteArray? = null, val passphrase: ByteArray? = null,
    val publicKey: String? = null, val fingerprint: String? = null,
    /** Name of a key that lives in the Android Keystore of this phone, in place of [privateKey]. */
    val phoneKey: String? = null,
    /** An OpenSSH certificate for the key: a line of a *-cert.pub file. */
    val certificate: String? = null,
) : Row

@Entity(tableName = "snippets")
data class Snippet(@PrimaryKey(autoGenerate = true) override val id: Long = 0, val name: String, val content: String) : Row

@Entity(tableName = "connections",
    foreignKeys = [
        ForeignKey(Identity::class, ["id"], ["identityId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(Group::class, ["id"], ["groupId"], onDelete = ForeignKey.SET_NULL),
        ForeignKey(Snippet::class, ["id"], ["snippetId"], onDelete = ForeignKey.SET_NULL),
        // Without RESTRICT, deleting a jump host would silently make the connection direct.
        ForeignKey(Connection::class, ["id"], ["viaId"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("identityId"), Index("groupId"), Index("snippetId"), Index("viaId")])
data class Connection(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0,
    val name: String = "", val type: Protocol = Protocol.SSH, val host: String = "", val port: Int = 22,
    val identityId: Long? = null, val groupId: Long? = null, val viaId: Long? = null, val snippetId: Long? = null,
    val moshCommand: String = "", val backspaceCtrlH: Boolean = false, val agentForwarding: Boolean = false,
    val legacyAlgorithms: Boolean = false, val useCount: Int = 0, val lastUsed: Long = 0,
    @ColumnInfo(defaultValue = "AUTO") val family: IpFamily = IpFamily.AUTO,
    /** Continue the same shell on the server, in tmux. */
    @ColumnInfo(defaultValue = "0") val keepSession: Boolean = false,
) : Row {
    val title get() = name.ifBlank { host.ifBlank { type.name } }
    /** A local shell has no address, so this field tells whose permissions it uses. */
    val adb get() = type == Protocol.LOCAL && host == ADB
    companion object { const val ADB = "adb" }
}

@Entity(tableName = "forwards", foreignKeys = [ForeignKey(Connection::class, ["id"], ["connectionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("connectionId")])
data class PortForward(
    @PrimaryKey(autoGenerate = true) override val id: Long = 0, val name: String = "", val connectionId: Long = 0,
    val mode: ForwardMode = ForwardMode.LOCAL, val localPort: Int = 8080, val host: String = "127.0.0.1",
    val remotePort: Int = 80, val openInBrowser: Boolean = false,
) : Row

@Entity(tableName = "host_keys")
data class KnownHost(@PrimaryKey val host: String, val type: String, val keyBase64: String, val fingerprint: String)

@androidx.room.Dao
interface Dao {
    @Query("SELECT * FROM connections ORDER BY name COLLATE NOCASE, host") fun connections(): Flow<List<Connection>>
    @Query("SELECT * FROM connections ORDER BY useCount DESC, lastUsed DESC LIMIT :n") suspend fun frequent(n: Int): List<Connection>
    @Query("SELECT * FROM connections WHERE id=:id") suspend fun connection(id: Long): Connection?
    @Query("SELECT * FROM connections WHERE viaId=:id") suspend fun routedThrough(id: Long): List<Connection>
    @Query("UPDATE connections SET useCount=useCount+1, lastUsed=:now WHERE id=:id") suspend fun touch(id: Long, now: Long)
    @Query("SELECT * FROM groups ORDER BY name COLLATE NOCASE") fun groups(): Flow<List<Group>>
    @Query("SELECT * FROM identities ORDER BY name COLLATE NOCASE") fun identities(): Flow<List<Identity>>
    @Query("SELECT * FROM identities WHERE id=:id") suspend fun identity(id: Long): Identity?
    @Query("SELECT * FROM snippets ORDER BY name COLLATE NOCASE") fun snippets(): Flow<List<Snippet>>
    @Query("SELECT * FROM snippets WHERE id=:id") suspend fun snippet(id: Long): Snippet?
    @Query("SELECT * FROM forwards ORDER BY name COLLATE NOCASE") fun forwards(): Flow<List<PortForward>>
    @Query("SELECT * FROM forwards WHERE id=:id") suspend fun forward(id: Long): PortForward?
    @Query("SELECT * FROM host_keys ORDER BY host") fun hosts(): Flow<List<KnownHost>>
    @Query("SELECT * FROM host_keys WHERE host=:host") fun host(host: String): KnownHost?
    @Query("SELECT * FROM groups") suspend fun allGroups(): List<Group>
    @Query("SELECT * FROM identities") suspend fun allIdentities(): List<Identity>
    @Query("SELECT * FROM snippets") suspend fun allSnippets(): List<Snippet>
    @Query("SELECT * FROM connections") suspend fun allConnections(): List<Connection>
    @Query("SELECT * FROM forwards") suspend fun allForwards(): List<PortForward>
    @Query("SELECT * FROM host_keys") suspend fun allHosts(): List<KnownHost>
    @Query("DELETE FROM forwards") suspend fun clearForwards()
    /** Call before [clearConnections]: a reference to a jump host prevents its deletion. */
    @Query("UPDATE connections SET viaId=NULL") suspend fun unlinkConnections()
    @Query("DELETE FROM connections") suspend fun clearConnections()
    @Query("DELETE FROM identities") suspend fun clearIdentities()
    @Query("DELETE FROM groups") suspend fun clearGroups()
    @Query("DELETE FROM snippets") suspend fun clearSnippets()
    @Query("DELETE FROM host_keys") suspend fun clearHosts()
    @Transaction suspend fun atomically(f: suspend () -> Unit) = f()
    @Upsert fun save(v: KnownHost)
    @Delete suspend fun delete(v: KnownHost)
    @Upsert suspend fun save(v: Connection): Long
    @Upsert suspend fun save(v: Identity): Long
    @Upsert suspend fun save(v: Group): Long
    @Upsert suspend fun save(v: Snippet): Long
    @Upsert suspend fun save(v: PortForward): Long
    @Delete suspend fun delete(v: Connection)
    @Delete suspend fun delete(v: Identity)
    @Delete suspend fun delete(v: Group)
    @Delete suspend fun delete(v: Snippet)
    @Delete suspend fun delete(v: PortForward)
}

@Database(entities = [Group::class, Identity::class, Snippet::class, Connection::class, PortForward::class, KnownHost::class], version = 3, autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)])
abstract class Db : RoomDatabase() {
    abstract fun dao(): Dao
    companion object { fun open(c: Context, name: String = "tap2shell.db"): Db = Room.databaseBuilder(c, Db::class.java, name).build() }
}

class RoomHostKeys(private val dao: Dao) : HostKeyStore {
    override fun find(host: String) = listOfNotNull(dao.host(host)?.let { HostKeyInfo(it.host, it.type, it.keyBase64, it.fingerprint) })
    override fun replace(key: HostKeyInfo) = dao.save(KnownHost(key.host, key.type, key.keyBase64, key.fingerprint))
}
