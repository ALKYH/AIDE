package com.alky.aide

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Guard the default catalog, translated format arguments, and Android fallback. */
class LocaleResourcesTest {
    private val res = File("src/main/res")
    private fun parse(file: File) =
        DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(file).documentElement

    private fun strings(folder: String) = buildMap {
        File(res, folder).listFiles()!!.filter { it.extension=="xml" }.forEach { file ->
            val entries = parse(file).getElementsByTagName("string")
            for (i in 0 until entries.length) {
                val item = entries.item(i) as Element
                if (item.getAttribute("translatable")=="false") continue
                val key = item.getAttribute("name")
                val value = item.textContent
                assertTrue("Blank label $key", value.isNotBlank())
                check(put(key, value)==null) { "Duplicate $folder/$key" }
            }
        }
    }
    @Test fun catalogsAndPlaceholdersMatch() {
        val en = strings("values")
        val zh = strings("values-zh")
        assertTrue(en.isNotEmpty())
        assertEquals("Missing translations", en.keys, zh.keys)
        val arg=Regex("""%(?:[1-9]\d*\$)?[-+0,.\d]*[a-zA-Z]""")
        fun placeholders(value:String) = arg.findAll(value.replace("%%","")).map { it.value }.sorted().toList()
        en.forEach { (name,value) ->
            assertEquals(name, placeholders(value), placeholders(zh.getValue(name)))
            assertTrue("Untranslated $name", value.none { it in '\u4e00'..'\u9fff' })
        }
        val supported = parse(File(res, "xml/app_locales.xml")).getElementsByTagName("locale")
        assertEquals(setOf("zh-Hans", "en"), (0 until supported.length).map {
            (supported.item(it) as Element).getAttribute("android:name")
        }.toSet())
    }
}
