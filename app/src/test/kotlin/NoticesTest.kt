package com.symo.tap2shell

import com.termux.terminal.NoticeParser
import org.junit.Assert.*
import org.junit.Test

class NoticesTest {
    private fun parse(s: String, step: Int): List<String> { val got = ArrayList<String>(); val p = NoticeParser { got += it }; s.toByteArray().toList().chunked(step).forEach { p.feed(it.toByteArray(), it.size) }; return got }
    @Test fun messagesOfPrograms() {
        val e = "\u001b"; val s = "text$e]9;готово\u0007 $e]777;notify;Build;done;ok$e\\ $e]0;title\u0007$e]9;4;1;50\u0007$e]52;c;AAAA\u0007$e[31m$e$e]9;a${e}b\u0007$e]9;\u0007$e]9;x\ny\u0007$e]9;" + "z".repeat(5000) + "\u0007$e]9;end$e\\"
        for (step in listOf(1, 2, 3, 7, 10_000)) { val got = parse(s, step); assertEquals("$step", listOf("готово", "Build: done;ok", "x y", "z".repeat(200), "end"), got) }
        assertTrue(parse("$e]9;never ends", 5).isEmpty())
    }
    @Test fun versionsAreCompared() {
        for ((a, b) in listOf("1.3.1" to "1.3.0", "1.10.0" to "1.9.9", "2.0" to "1.9.9", "1.3.0.1" to "1.3.0")) { assertTrue(Updates.newer(a, b)); assertFalse(Updates.newer(b, a)) }
        assertFalse(Updates.newer("1.3", "1.3.0")); assertFalse(Updates.newer("1.3.0", "1.3"))
    }
}
