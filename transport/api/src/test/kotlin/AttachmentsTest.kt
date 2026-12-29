package com.symo.tap2shell.transport

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

class AttachmentsTest {
    @Test fun namesNeedNoQuoting() {
        for ((a, b) in listOf("a.png" to "a.png", "Снимок экрана (1).png" to "Снимок_экрана__1_.png", "../../etc/passwd" to "passwd", ".bashrc" to "bashrc", "-rf" to "rf", "a'b;\$(x)`y`\n.txt" to "a_b___x__y__.txt", "" to "file", "..." to "file", "a/" to "file")) assertEquals(b, Attachments.safeName(a))
        assertEquals(100, Attachments.safeName("x".repeat(300) + ".png").length); assertTrue(Attachments.safeName("x".repeat(300) + ".png").endsWith(".png"))
    }
    @Test fun namesAreNotReused() {
        val t = setOf("a.png", "a-2.png", "b", "c.tar.gz"); for ((a, b) in listOf("a.png" to "a-3.png", "b" to "b-2", "c.tar.gz" to "c.tar-2.gz", "d" to "d")) assertEquals(b, Attachments.freeName(a) { it in t })
    }
    @Test fun localCopyLeavesNoPieces() {
        val dir = Files.createTempDirectory("t2s").toFile()
        try {
            val a = Attachments.into(dir); val data = ByteArray(300_000) { it.toByte() }
            val p = a.put("x y", data.inputStream(), -1) { true }!!; assertEquals("x_y", java.io.File(p).name); assertArrayEquals(data, java.io.File(p).readBytes()); assertEquals("x_y-2", java.io.File(a.put("x y", data.inputStream(), 1) { true }!!).name)
            assertNull(a.put("cancelled", data.inputStream(), -1) { it < 100_000 })
            assertThrows(IOException::class.java) { a.put("broken", object : InputStream() { var n = 0; override fun read(): Int { if (n++ > 100_000) throw IOException("x"); return 1 } }, -1) { true } }
            assertEquals(setOf("x_y", "x_y-2"), dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }
}
