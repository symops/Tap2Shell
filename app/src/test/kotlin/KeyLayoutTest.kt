package com.symo.tap2shell

import com.symo.tap2shell.data.KeyLayout
import org.junit.Assert.*
import org.junit.Test

class KeyLayoutTest {
    @Test fun keysMove() {
        val r = listOf(listOf("ESC", "TAB", "UP"), listOf("HOME"), emptyList(), List(KeyLayout.MAX) { "F1" }); fun m(k: String, a: Pair<Int, Int>?, b: Pair<Int, Int>?) = KeyLayout.move(r, k, a, b)
        assertEquals(listOf("TAB", "UP", "ESC"), m("ESC", 0 to 0, 0 to 2)[0]); assertEquals(listOf("UP", "ESC", "TAB"), m("UP", 0 to 2, 0 to 0)[0]); assertEquals(r, m("TAB", 0 to 1, 0 to 1))
        m("TAB", 0 to 1, 2 to 9).let { assertEquals(listOf("ESC", "UP"), it[0]); assertEquals(listOf("TAB"), it[2]) }
        assertEquals(listOf("HOME", "HOME"), m("HOME", null, 1 to 0)[1]); assertEquals(emptyList<String>(), m("HOME", 1 to 0, null)[1])
        assertEquals("a full row takes nothing", r, m("ESC", 0 to 0, 3 to 0)); assertEquals("but its own keys move", r, m("F1", 3 to 0, 3 to 11)); assertEquals("changed meanwhile", r, m("ESC", 0 to 1, 1 to 0)); assertEquals(r, m("ESC", 2 to 0, null))
    }
    @Test fun parse() {
        val d = KeyLayout.parse(KeyLayout.DEFAULT); assertEquals(listOf(9, 8, 7, 7), d.map { it.size }); assertEquals(KeyLayout.DEFAULT, KeyLayout.format(d)); assertEquals(listOf("/", "|", "-"), d[0].mapNotNull(KeyLayout::textOf))
        for (t in listOf("~", " ", "a b\tc", "%+&", "sudo пароль", "t:")) assertEquals(t, KeyLayout.textOf(KeyLayout.parse(KeyLayout.text(t))[0].single()))
        for (bad in listOf("", "\n\n\n\n\n\n", "XXX", "t:", "t:%zz", "t:" + "a".repeat(99))) assertTrue(bad, KeyLayout.parse(bad).let { it.size == 4 && it.all { r -> r.isEmpty() } })
        assertEquals(KeyLayout.MAX, KeyLayout.parse("ESC ".repeat(50))[0].size); assertTrue((KeyLayout.NAMED + KeyLayout.SYMBOLS).all { KeyLayout.parse(it)[0] == listOf(it) })
    }
}
