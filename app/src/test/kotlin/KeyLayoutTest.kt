package com.symo.tap2shell

import com.symo.tap2shell.data.KeyLayout
import org.junit.Assert.*
import org.junit.Test

class KeyLayoutTest {
    @Test fun parse() {
        val d = KeyLayout.parse(KeyLayout.DEFAULT); assertEquals(listOf(9, 8, 7, 7), d.map { it.size }); assertEquals(KeyLayout.DEFAULT, KeyLayout.format(d)); assertEquals(listOf("/", "|", "-"), d[0].mapNotNull(KeyLayout::textOf))
        for (t in listOf("~", " ", "a b\tc", "%+&", "sudo пароль", "t:")) assertEquals(t, KeyLayout.textOf(KeyLayout.parse(KeyLayout.text(t))[0].single()))
        for (bad in listOf("", "\n\n\n\n\n\n", "XXX", "t:", "t:%zz", "t:" + "a".repeat(99))) assertTrue(bad, KeyLayout.parse(bad).let { it.size == 4 && it.all { r -> r.isEmpty() } })
        assertEquals(KeyLayout.MAX, KeyLayout.parse("ESC ".repeat(50))[0].size); assertTrue((KeyLayout.NAMED + KeyLayout.SYMBOLS).all { KeyLayout.parse(it)[0] == listOf(it) })
    }
}
