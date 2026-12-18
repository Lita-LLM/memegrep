package dev.memegrep

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CleanupTest {
    private val models=listOf("clip","eslav")
    private val vector=FloatArray(512){if(it==0) 1f else 0f}
    private val items=(1..360).map { Item(0,"content://$it","asset$it.jpg","image/jpeg","stamp",it.toLong()) }
    private fun open(file:File)=Store(file.path,models) { _,n->n }
    private fun populate(file:File) {
        open(file).use { db->
            db.sync(items)
            db.record(Recent("пример","Всё"),mapOf("cached" to vector))
            val rows=db.gallery()
            db.transaction {
                for(item in rows) {
                    db.save(item.id,"clip",List(3){ Feature(vec=vector) },1)
                    db.save(item.id,"eslav",listOf(Feature(if(item.uri==items.first().uri) "осталось" else "удалено")),1)
                }
            }
            db.retryText(rows.first().id,models)
        }
    }
    private fun verify(file:File) {
        open(file).use { db ->
            assertEquals(listOf(items.first().uri),db.gallery().map { it.uri })
            val id=db.gallery().single().id
            assertEquals(listOf(id),db.nearest("clip",vector))
            assertTrue(db.pending(models,1).isEmpty())
            assertEquals(listOf(id),db.textRanks("осталось",true).single().ids)
            assertTrue(db.textRanks("удалено",true).isEmpty())
            assertTrue(db.textRanks("asset360",true).isEmpty())
            assertArrayEquals(vector,db.cached("пример","cached",512),0f)
            assertTrue(db.space().incremental)
        }
    }
    private fun disk(block:(File)->Unit) {
        val tmp=Files.createTempDirectory("grep-storage").toFile()
        try { block(File(tmp,"lab.db")) } finally { tmp.deleteRecursively() }
    }
    @Test fun incrementalReturnsDiskSpace()=disk { file->
        populate(file)
        val before=file.length()
        open(file).use { db ->
            assertTrue(db.space().incremental)
            assertEquals(items.size-1,db.sync(items.take(1)))
            assertEquals(Cleanup.LOW_SPACE,db.reclaim(0,false))
            assertEquals(Cleanup.DONE,db.reclaim(file.usableSpace,false))
        }
        println("Incremental bytes: $before -> ${file.length()}")
        assertTrue(file.length()<before/2)
        verify(file)
    }
    @Test fun largeLegacyWaitsForPowerAndIncrementalWorkIsBounded()=disk { file->
        val mib=1024L*1024
        for(mode in listOf("NONE","INCREMENTAL")) {
            BundledSQLiteDriver().open(file.path).use { db->
                fun sql(q:String) { db.prepare(q).use { while(it.step()) Unit } }
                sql("PRAGMA auto_vacuum=$mode")
                sql("CREATE TABLE IF NOT EXISTS bulk(payload BLOB)")
                sql("INSERT INTO bulk VALUES(zeroblob(18874368))")
                sql("DELETE FROM bulk")
            }
            open(file).use { db->
                val before=db.space()
                assertTrue(before.reusable>16*mib)
                assertEquals(Cleanup.DEFERRED,db.reclaim(file.usableSpace,false))
                val freed=before.bytes-db.space().bytes
                if(mode=="NONE") assertEquals(0L,freed) else assertTrue(freed in 4*mib..(4*mib+16384))
                assertEquals(Cleanup.DONE,db.reclaim(file.usableSpace,true))
                assertTrue(db.space().incremental)
                assertTrue(db.space().bytes<mib)
            }
        }
    }

    @Test fun existingDatabaseMigratesOnlyOnCleanup()=disk { file->
        BundledSQLiteDriver().open(file.path).use { db ->
            db.prepare("PRAGMA auto_vacuum=NONE").use { it.step() }
            db.prepare("CREATE TABLE legacy(id INTEGER PRIMARY KEY)").use { it.step() }
        }
        populate(file)
        val before=file.length()
        open(file).use { db ->
            assertFalse(db.space().incremental)
            db.sync(items.take(1))
            assertEquals(Cleanup.LOW_SPACE,db.reclaim(1,true,true))
            assertFalse(db.space().incremental)
            assertEquals(Cleanup.DONE,db.reclaim(file.usableSpace,true))
        }
        println("Legacy bytes: $before -> ${file.length()}")
        assertTrue(file.length()<before/2)
        verify(file)
        open(file).use { db->
            db.sync(emptyList())
            assertEquals(Cleanup.DONE,db.reclaim(file.usableSpace,false,true))
            assertTrue(db.nearest("clip",vector).isEmpty())
            assertEquals(1,db.history().size)
        }
    }
}
