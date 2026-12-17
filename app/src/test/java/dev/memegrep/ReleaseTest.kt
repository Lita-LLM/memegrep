package dev.memegrep

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class ReleaseTest {
    @Test fun localesHaveIdenticalKeysAndValidArguments() {
        fun strings(dir:String):Map<String,String> {
            val document=DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/$dir/strings.xml"))
            val nodes=document.getElementsByTagName("string")
            return (0 until nodes.length).associate { i ->
                val n=nodes.item(i)
                n.attributes.getNamedItem("name").nodeValue to n.textContent
            }.also { assertEquals(nodes.length,it.size) }
        }
        val dirs=listOf("values","values-ru","values-zh","values-es","values-pt-rBR","values-de",
            "values-fr","values-ja","values-ko")
        val all=dirs.map(::strings)
        val slots=Regex("""%(?:[0-9]+[$])?(?:[.][0-9]+)?[sf]""")
        val locales=listOf("en","ru","zh-Hans","es","pt-BR","de","fr","ja","ko").map(Locale::forLanguageTag)
        val declared=DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/locales.xml")).getElementsByTagName("locale")
        assertEquals(locales.toSet(),(0 until declared.length).map {
            Locale.forLanguageTag(declared.item(it).attributes.getNamedItem("android:name").nodeValue)
        }.toSet())
        for((i,pack) in all.withIndex()) {
            assertEquals(all.first().keys,pack.keys)
            for((key,value) in pack) {
                assertTrue(key,value.isNotBlank())
                fun placeholders(s:String)=slots.findAll(s).map { it.value }.sorted().toList()
                assertEquals(key,placeholders(all.first().getValue(key)),placeholders(value))
                if(slots.containsMatchIn(value))
                    String.format(locales[i],value,1.0,2.0,3.0,4.0,5.0)
            }
        }
        assertEquals(listOf("Всё","Текст","Смысл","Точно"),searchModes)
    }

    @Test fun feedbackIncludesOnlyThePreviewedFields() {
        val plain=feedbackText("Idea","  New option  ","0.4","Universal",null)
        assertEquals("MemeGrep 0.4 · Universal · Idea\n\nNew option",plain)
        val device=feedbackText("Bug","Slow","0.4","QNN","Android API 36 · QTI")
        assertEquals("MemeGrep 0.4 · QNN · Bug\nAndroid API 36 · QTI\n\nSlow",device)
    }
}
