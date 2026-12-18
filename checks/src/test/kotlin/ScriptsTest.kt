package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class ScriptsTest {
    @Test fun hanSplitDoesNotChangeCachedResultsInOtherScripts() {
        assertEquals(" 宇  航  员 ",basicText("宇航员"))
        assertEquals("bpe2",tokenizerRevision("clip","一杯咖啡"))
        assertEquals("bpe1",tokenizerRevision("clip","кошка"))
        assertEquals("bpe1",tokenizerRevision("siglip","猫"))
    }

    @Test fun changingOnlyTimeKeepsOcrButOtherEditsInvalidateIt() {
        Store(":memory:",readers) { _,n -> n }.use { db ->
            val a=Item(0,"content://media/test","a.png","image/png","100/1000/a.png",100)
            db.sync(listOf(a))
            val selected=db.gallery().single()
            db.save(selected.id,"en",listOf(Feature("Lake")),1)
            db.retime(selected,100,200,1000)
            val moved=a.copy(stamp="200/1000/a.png",modified=200)
            assertEquals(0,db.sync(listOf(moved)))
            assertEquals("Lake",db.texts(selected.id)["en"])
            db.retime(selected,200,100,1000)
            assertEquals(0,db.sync(listOf(a)))
            db.retime(selected,100,200,999)
            assertEquals(1,db.sync(listOf(moved)))
            assertTrue(db.textRanks("Lake",true).isEmpty())
        }
    }

    @Test fun unspacedWordsAndCombiningMarks() {
        Store(":memory:",readers) { _,n -> n }.use { db ->
            db.sync(listOf(Item(0,"content://sample","photo.jpg","image/jpeg")))
            val id=db.gallery().single().id
            val phrases=mapOf("cjk" to "你好世界 東京に行こう", "korean" to "안녕하세요",
                "th" to "สวัสดี", "devanagari" to "नमस्ते दुनिया", "te" to "తెలుగు భాష",
                "arabic" to "مرحبا بالعالم", "ta" to "வணக்கம்", "latin" to "Café mañana",
                "el" to "Καλημέρα")
            phrases.forEach { (k,s) -> db.save(id,k,listOf(Feature(s)),1) }
            for(q in listOf("世界","界","東京","に行","안녕","สวัสดี","नमस्ते","తెలుగు",
                "مرحبا","வணக்கம்","mañana","καλημέρα")) {
                assertTrue(q,db.textRanks(q,true).any { id in it.ids })
            }
            assertTrue(db.textRanks("世界人",true).isEmpty())
            assertTrue(db.textRanks("世界 안녕",true).isEmpty())
        }
    }
}
