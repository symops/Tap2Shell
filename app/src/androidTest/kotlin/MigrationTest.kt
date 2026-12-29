package com.symo.tap2shell

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.symo.tap2shell.data.Db
import com.symo.tap2shell.transport.IpFamily
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** An update must keep the data of every released version of the database. */
class MigrationTest {
    @Test fun fromVersion1() = from(1)
    @Test fun fromVersion2() = from(2)
    private fun from(version: Int) {
        val name = "migration.db"; app.deleteDatabase(name)
        val j = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("com.symo.tap2shell.data.Db/$version.json").bufferedReader().readText()).getJSONObject("database")
        fun JSONArray.each() = (0 until length()).map { get(it) }
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath(name).also { it.parentFile!!.mkdirs() }, null).use { d ->
            j.getJSONArray("entities").each().forEach { e -> e as JSONObject; val t = e.getString("tableName")
                (listOf(e) + (e.optJSONArray("indices")?.each().orEmpty().map { it as JSONObject })).forEach { d.execSQL(it.getString("createSql").replace("\${TABLE_NAME}", t)) } }
            j.getJSONArray("setupQueries").each().forEach { d.execSQL(it as String) }
            fun row(id: Int, n: String, via: Int?) = d.execSQL("INSERT INTO connections (id,name,type,host,port,viaId,moshCommand,backspaceCtrlH,agentForwarding,legacyAlgorithms,useCount,lastUsed${if (version > 1) ",family" else ""}) VALUES ($id,'$n','SSH','h$id',2222,$via,'',0,0,1,3,4${if (version > 1) ",'AUTO'" else ""})")
            row(1, "jump", null); row(2, "inner", 1); d.execSQL("INSERT INTO forwards (name,connectionId,mode,localPort,host,remotePort,openInBrowser) VALUES ('f',2,'SOCKS',1080,'127.0.0.1',0,0)"); d.execSQL("INSERT INTO identities (name,username,publicKey) VALUES ('me','root','ssh-ed25519 AAA')"); d.version = version
        }
        val db = Db.open(app, name)
        try { runBlocking {
            val c = db.dao().allConnections().sortedBy { it.id }; assertEquals(listOf("jump", "inner"), c.map { it.name }); assertEquals(1L, c[1].viaId); assertEquals(2222, c[0].port); assertTrue(c[0].legacyAlgorithms); assertTrue(c.all { it.family == IpFamily.AUTO && !it.keepSession }); db.dao().allIdentities().single().let { assertEquals("root", it.username); assertNull(it.phoneKey); assertNull(it.certificate) }
            assertEquals(2L, db.dao().allForwards().single().connectionId)
            val id = db.dao().save(c[0].copy(family = IpFamily.V6)); assertEquals(IpFamily.V6, db.dao().connection(1)!!.family); assertNotNull(id)
        } } finally { db.close(); app.deleteDatabase(name) }
    }
}
