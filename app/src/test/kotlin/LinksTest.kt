package com.symo.tap2shell

import com.termux.view.Links
import org.junit.Assert.assertEquals
import org.junit.Test

class LinksTest {
    /** Taps every character of [part] in [row]; the rows are padded to the width, as on the screen. */
    private fun tap(row: Int, part: String, columns: Int, vararg rows: String, wrapped: Set<Int> = emptySet()): List<String> {
        val all = rows.map { it.padEnd(columns) }.toTypedArray(); val at = rows[row].indexOf(part); check(at >= 0)
        return (at until at + part.length).map { Links.at(all, BooleanArray(all.size) { it in wrapped }, row, it, columns) }.distinct().single()
    }
    private val release = "https://github.com/symops/Tap2Shell/releases/tag/v1.4.2"

    /** As Claude Code breaks it: a real line end and an indent. */
    @Test fun brokenByProgram() {
        val rows = arrayOf("* Tap2Shell 1.4.2 is published: https://github.com/symops/", "  Tap2Shell/releases/tag/v1.4.2", "", "  Next paragraph")
        for (w in listOf(60, 64, 70, 80)) { assertEquals(listOf(release, "https://github.com/symops/"), tap(0, "github.com", w, *rows)); assertEquals(listOf(release, "https://github.com/symops/"), tap(1, "releases/tag", w, *rows)) }
        assertEquals(emptyList<String>(), tap(3, "Next", 60, *rows)); assertEquals(emptyList<String>(), tap(0, "published", 60, *rows))
        assertEquals(release, tap(1, "releases", 60, rows[0], "  Tap2Shell/releases/tag/v1.4.2. More words", "")[0]); assertEquals(release, tap(1, "releases", 60, rows[0], "  Tap2Shell/releases/tag/v1.4.2).", "")[0])
    }
    @Test fun brokenTwiceAndInsideWord() {
        val a = "https://example.com/" + "a".repeat(18); val b = "b".repeat(38); val c = "c?x=1"
        for (row in 0..2) assertEquals(listOf(a + b + c, a), tap(row, listOf("example", "bbb", "c?x")[row], 40, "  $a", "  $b", "  $c and more"))
        assertEquals("https://example.com/" + "a".repeat(18) + "end", tap(1, "end", 40, "  $a", "  end")[0])
    }
    @Test fun nextLineIsSomethingElse() {
        val u = "https://example.com/page"; val one = listOf(u)
        assertEquals(one, tap(0, "example", 40, "see $u", "Documentation is there")); assertEquals(one, tap(0, "example", 30, "see $u", "and then more words"))
        assertEquals(one, tap(0, "example", 30, u, "https://example.org/other")); assertEquals(one, tap(0, "example", 30, "see $u.", "v1.4.2 is out")); assertEquals(one, tap(0, "example", 30, "see $u", "2. Second point")); assertEquals(one, tap(0, "example", 30, "see $u", "- second point"))
        assertEquals(listOf("https://example.com/"), tap(0, "example", 80, "https://example.com/", "total 12")); assertEquals(listOf("https://example.com/"), tap(0, "example", 80, "https://example.com/", "drwxr-xr-x 2 root")); assertEquals(one, tap(0, "example", 30, "see $u", "", "a/b/c"))
    }
    @Test fun wrappedByTerminal() {
        val u = "https://example.com/" + "a".repeat(30) + "/end?x=1"; val rows = arrayOf("($u".take(40), "($u).".drop(40))
        for (row in 0..1) assertEquals(listOf(u), tap(row, listOf("https", "end?x")[row], 40, *rows, wrapped = setOf(0)))
    }
}
