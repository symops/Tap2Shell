package com.symo.tap2shell

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** No language may fall behind: the same keys, the same placeholders, the required plural forms. */
class TranslationsTest {
    private val res = File("src/main/res")
    private fun root(dir: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$dir/strings.xml")).documentElement
    private fun Element.all(tag: String) = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }
    private fun strings(dir: String) = root(dir).all("string").filter { it.getAttribute("translatable") != "false" }.associate { it.getAttribute("name") to it.textContent }
    private fun args(s: String) = Regex("""%(\d\$)?[sd]""").findAll(s).map { it.value }.sorted().toList()
    private fun dir(code: String) = if (code == "en") "values" else "values-" + if (code == "id") "in" else code

    @Test fun complete() {
        val en = strings("values"); assertTrue(en.size > 150)
        assertEquals("directories and the language list", Languages.all.map { dir(it.first) }.toSet(), res.list()!!.filter { it.startsWith("values") }.toSet())
        for ((code, _) in Languages.all) {
            val t = strings(dir(code)); assertEquals(code, en.keys, t.keys)
            for ((k, v) in t) { assertTrue("$code/$k is empty", v.isNotBlank()); assertEquals("$code/$k", args(en.getValue(k)), args(v)) }
            val need = when (code) { "ru", "uk", "be", "pl" -> setOf("one", "few", "many", "other"); "fr", "es", "it", "pt" -> setOf("one", "many", "other"); "id", "vi", "zh", "ja", "ko" -> setOf("other"); else -> setOf("one", "other") }
            val items = root(dir(code)).all("item"); assertEquals(code, need, items.map { it.getAttribute("quantity") }.toSet()); items.forEach { assertEquals(code, listOf("%d"), args(it.textContent)) }
        }
    }
}
