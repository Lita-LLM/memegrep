package dev.memegrep

import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.*

class StoreTest {
    private val models=listOf("clip","eslav","siglip")
    private val a=Item(0,"content://a","cat.jpg","image/jpeg","stamp",1)
    private val b=Item(0,"content://b","dog.jpg","image/jpeg","b",2)
    private val data=FloatArray(512){if(it==0) 1f else 0f}
    private fun store(limit:Int=0)=Store(":memory:",models) {key,n-> if(key=="sample")limit else n}

    @Test fun independentCustomIndicesAndRemoval()=store().use { db ->
        val key="hf_"+"a".repeat(64)
        val other="hf_"+"b".repeat(64)
        db.sync(listOf(a))
        val id=db.gallery().first().id
        for(k in listOf(key,other,"clip")) db.save(id,k,listOf(Feature(vec=data)),1)
        db.record(Recent("cat",key),listOf(key,other,"clip").associate { "$it/query" to data })
        assertTrue(db.pending(listOf(key,other,"clip"),10).isEmpty())
        db.removeCustom(key)
        assertEquals(listOf(key),db.pending(listOf(key,other,"clip"),10).single().missing)
        assertNull(db.cached("cat","$key/query",512))
        assertEquals(Recent("cat","Всё"),db.history().single())
        for(k in listOf(other,"clip")) {
            assertEquals(listOf(id),db.nearest(k,data))
            assertNotNull(db.cached("cat","$k/query",512))
        }
        assertThrows(IllegalArgumentException::class.java) { db.removeCustom("clip") }
        assertTrue(db.copies(id).isEmpty())
    }

    @Test fun incremental()=store().use { db ->
        db.sync(listOf(a,b))
        val id=db.gallery().last().id
        db.transaction {
            db.save(id,"eslav",listOf(Feature("Я устал работать")),200)
            db.save(id,"clip",listOf(Feature(vec=data)),50)
        }
        db.sync(listOf(a,b))
        assertEquals(listOf("siglip"),db.pending(models,4).last().missing)
        assertEquals(listOf(id),db.nearest("clip",data))
        assertTrue(db.nearest("siglip",FloatArray(768)).isEmpty())
        assertEquals(listOf(id),db.textRanks("устал работать",true).first().ids)
        assertEquals(listOf(id),db.textRanks("уcтал рабатать",false).first().ids)
        assertEquals(listOf(id),db.textRanks("устал",false).first().ids)
        assertTrue(db.textRanks("неизвестное",false).isEmpty())
        assertEquals(listOf(id),db.textRanks("cat",false).first().ids)
        db.reset("eslav")
        assertTrue(db.textRanks("устал",false).isEmpty())
        assertEquals(listOf(id),db.nearest("clip",data))
        db.sync(listOf(a.copy(stamp="new")))
        assertTrue(db.nearest("clip",data).isEmpty())
        assertTrue(db.textRanks("dog",false).isEmpty())
    }
    @Test fun migration()=store().use { db ->
        db.sync(listOf(a,b))
        val file=File.createTempFile("old",".bin")
        try {
            DataOutputStream(file.outputStream()).use { w ->
                for(uri in listOf(a.uri,b.uri)) {
                    w.writeUTF(uri);w.writeUTF("stamp");w.writeByte(1);w.write(data.blob())
                }
                w.writeUTF("")
            }
            assertEquals(1,db.importLegacy(file))
            assertEquals(0,db.importLegacy(file))
            assertEquals(listOf(db.gallery().last().id),db.nearest("clip",data))
        } finally { file.delete(); Unit }
    }
    @Test fun sampleAndDuplicates()=store(1).use { db ->
        db.sync(listOf(a,b))
        assertEquals(b.uri,db.pending(models,8).single().item.uri)
        val (x,y)=db.gallery()
        db.save(x.id,"clip",listOf(Feature(vec=data)),50)
        db.save(y.id,"clip",listOf(Feature(vec=data)),50)
        assertEquals(setOf(y.id),db.copies(x.id))
        assertEquals(1,db.stats(true)["clip"]?.count)
        assertEquals(2,db.stats()["clip"]?.count)
    }
    @Test fun siglipBpe() {
        val dir=File("../models/siglip")
        assumeTrue(dir.isDirectory)
        assertEquals(listOf(135695L,228973L,1416L,130754L,1L),Tokens("siglip",dir).encode("кот сидит на столе").take(5))
    }
    @Test fun mobileBpe() {
        val dir=File("../models/mobile")
        assumeTrue(dir.isDirectory)
        assertEquals(listOf(49406L,320L,2368L,49407L),Tokens("mobile",dir).encode("a cat").take(4))
    }
    @Test fun historyAndEviction()=store().use { db ->
        val entry=Recent("лев пчела","Всё")
        db.record(entry,mapOf("clip-v1" to data))
        db.record(entry.copy(mode="Смысл"),mapOf("mobile" to data))
        assertEquals("Смысл",db.history().single().mode)
        assertArrayEquals(data,db.cached(entry.query,"clip-v1",512),0f)
        assertNull(db.cached(entry.query,"clip-v2",512))
        assertNull(db.cached(entry.query,"clip-v1",768))
        repeat(60) { db.record(Recent("item$it","Текст"),emptyMap()) }
        assertEquals(60,db.history().size)
        assertNull(db.cached(entry.query,"mobile",512))
        db.record(entry,mapOf("clip-v1" to data))
        db.forget(entry.query)
        assertNull(db.cached(entry.query,"clip-v1",512))
        db.forget()
        assertTrue(db.history().isEmpty())
    }
    @Test fun brokenCaption()=store().use { db ->
        db.sync(listOf(a))
        db.save(db.gallery().first().id,"eslav",listOf(Feature("ГОЙ ДА")),5)
        assertTrue(db.textRanks("гойда",true).isEmpty())
        assertEquals(1,db.textRanks("лев пчела тигр гойда",false).size)
        assertEquals(1,db.textRanks("гойда",false).size)
        assertEquals(listOf("lion bee tiger","lion bee"),Prompts.hints("лев пчела тигр гойда"))
        assertEquals(listOf("cat dog"),Prompts.hints("кот и собака"))
        assertTrue(Prompts.hints("funny cat").isEmpty())
    }
    @Test fun retryOneOldItem()=store(1).use { db ->
        db.sync(listOf(a,b))
        val old=db.gallery().last().id
        db.save(old,"clip",listOf(Feature(vec=data)),90)
        db.save(old,"eslav",listOf(Feature("before")),90)
        db.retryText(old,models)
        assertEquals(listOf("eslav"),db.pending(models,3).single().missing)
        assertEquals("before",db.texts(old)["eslav"])
        db.save(old,"eslav",listOf(Feature("ФОЙДА")),30)
        assertEquals(listOf(old),db.textRanks("лев пчела тигр гойда",false).first().ids)
        assertEquals(listOf(old),db.nearest("clip",data))
        assertEquals(b.uri,db.pending(models,3).single().item.uri)
    }
}
