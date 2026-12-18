package dev.memegrep


import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.nio.*
import java.io.DataInputStream
import java.io.File
import kotlin.math.max

data class Item(val id:Long,val uri:String,val name:String,val mime:String,val stamp:String="",val modified:Long=0)
data class Recent(val query:String,val mode:String)
data class Stat(val count:Int,val ms:Long,val failed:Int)
data class Task(val item:Item,val missing:List<String>)

fun FloatArray.blob()=ByteBuffer.allocate(size*4).order(ByteOrder.LITTLE_ENDIAN).apply {
    asFloatBuffer().put(this@blob)
}.array()

private const val MiB=1024L*1024
data class DbSpace(val bytes:Long,val reusable:Long,val incremental:Boolean)
enum class Cleanup { DONE, DEFERRED, LOW_SPACE }

class Store(path:String,private val models:List<String>,private val setting:(String,Int)->Int):AutoCloseable {
    private val db=BundledSQLiteDriver().open(path)
    private fun exec(sql:String,vararg args:Any,read:(SQLiteStatement)->Unit={}) {
        db.prepare(sql).use { s ->
            args.forEachIndexed { i,v ->
                when(v) {
                    is String->s.bindText(i+1,v)
                    is Number->s.bindLong(i+1,v.toLong())
                    is ByteArray->s.bindBlob(i+1,v)
                    else->error("Unknown type")
                }
            }
            while(s.step()) read(s)
        }
    }
    init {
        exec("PRAGMA busy_timeout=8000")
        // Existing databases need VACUUM to change mode. Never do that on open.
        if(path==":memory:" || File(path).length()==0L) exec("PRAGMA auto_vacuum=INCREMENTAL")
        exec("PRAGMA journal_mode=WAL")
        exec("PRAGMA journal_size_limit=4194304")
        exec("PRAGMA foreign_keys=ON")
        exec("CREATE TABLE IF NOT EXISTS history(query TEXT PRIMARY KEY,mode TEXT,used INTEGER)")
        exec("CREATE TABLE IF NOT EXISTS query_vec(query TEXT REFERENCES history(query) ON DELETE CASCADE,encoder TEXT,vec BLOB,PRIMARY KEY(query,encoder))")
        exec("CREATE TABLE IF NOT EXISTS media(id INTEGER PRIMARY KEY,uri TEXT UNIQUE,name TEXT,mime TEXT,stamp TEXT,modified INTEGER)")
        exec("CREATE TABLE IF NOT EXISTS redo(item INTEGER REFERENCES media ON DELETE CASCADE,k TEXT,PRIMARY KEY(item,k))")
        exec("CREATE TABLE IF NOT EXISTS feat(id INTEGER PRIMARY KEY,item INTEGER REFERENCES media ON DELETE CASCADE,k TEXT,raw TEXT,vec BLOB,ms INTEGER,error TEXT,UNIQUE(item,k))")
        exec("CREATE INDEX IF NOT EXISTS models ON feat(k,item)")
        exec("CREATE VIRTUAL TABLE IF NOT EXISTS ft USING fts5(words,stems,grams)")
        exec("CREATE TRIGGER IF NOT EXISTS forget AFTER DELETE ON feat WHEN old.raw<>'' BEGIN DELETE FROM ft WHERE rowid=old.id; END")
    }
    fun transaction(body:()->Unit) {
        exec("BEGIN IMMEDIATE")
        try { body(); exec("COMMIT") } catch(t:Throwable) { exec("ROLLBACK"); throw t }
    }
    private fun pragma(name:String):Long {
        var result=0L
        exec("PRAGMA $name") { result=it.getLong(0) }
        return result
    }
    fun space():DbSpace {
        val page=pragma("page_size")
        return DbSpace(page*pragma("page_count"),page*pragma("freelist_count"),pragma("auto_vacuum")==2L)
    }

    // Call outside transactions and model sessions. Small gaps are reused on the next insert.
    fun reclaim(usable:Long,charging:Boolean,manual:Boolean=false):Cleanup {
        val s=space()
        if(!manual && s.reusable==0L) return Cleanup.DONE
        val empty=count()==0
        if(!manual && !empty && s.reusable<MiB/4) return Cleanup.DONE
        if(!manual && s.incremental) {
            // Move live pages in bounded chunks. A later sync can reclaim the remainder.
            val budget=if(charging) 32*MiB else 4*MiB
            if(usable<minOf(budget,s.reusable)*2+MiB) return Cleanup.LOW_SPACE
            val pages=maxOf(1,budget/pragma("page_size"))
            exec("PRAGMA incremental_vacuum($pages)")
        } else {
            if(!manual && !empty && s.reusable<minOf(32*MiB,maxOf(MiB,s.bytes/10))) return Cleanup.DONE
            if(!manual && !charging && s.bytes>16*MiB) return Cleanup.DEFERRED
            if(usable<2*s.bytes+8*MiB) return Cleanup.LOW_SPACE
            // Merge FTS segments so deleted terms no longer occupy old posting lists.
            exec("INSERT INTO ft(ft) VALUES('optimize')")
            exec("PRAGMA auto_vacuum=INCREMENTAL")
            exec("VACUUM")
        }
        // Don't wait behind a long-lived reader. SQLite will finish on the next checkpoint.
        exec("PRAGMA busy_timeout=100")
        try { exec("PRAGMA wal_checkpoint(TRUNCATE)") }
        finally { exec("PRAGMA busy_timeout=8000") }
        return if(space().reusable>=MiB/4) Cleanup.DEFERRED else Cleanup.DONE
    }

    fun history()=buildList {
        exec("SELECT query,mode FROM history ORDER BY used DESC") { add(Recent(it.getText(0),it.getText(1))) }
    }

    fun record(entry:Recent,vectors:Map<String,FloatArray>)=transaction {
        exec("""INSERT INTO history(query,mode,used) VALUES(?,?,(SELECT coalesce(max(used),0)+1 FROM history))
            ON CONFLICT(query) DO UPDATE SET mode=excluded.mode,used=excluded.used""",entry.query,entry.mode)
        for((k,v) in vectors)
            exec("INSERT OR REPLACE INTO query_vec VALUES(?,?,?)",entry.query,k,v.blob())
        exec("DELETE FROM history WHERE query IN (SELECT query FROM history ORDER BY used DESC LIMIT -1 OFFSET 60)")
    }

    fun cached(query:String,version:String,dimension:Int):FloatArray? {
        var vector:FloatArray?=null
        exec("SELECT vec FROM query_vec WHERE query=? AND encoder=?",query,version) {
            val bytes=it.getBlob(0)
            if(bytes.size==dimension*4) vector=FloatArray(dimension).also { v->
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v)
            }.takeIf { v->v.all(Float::isFinite) }
        }
        return vector
    }

    fun forget(query:String?=null) {
        if(query==null) exec("DELETE FROM history") else exec("DELETE FROM history WHERE query=?",query)
    }

    fun sync(items:List<Item>):Int {
        var removed=0
        transaction {
            val old=hashMapOf<String,Pair<Long,String>>()
            exec("SELECT uri,id,stamp FROM media") {old[it.getText(0)]=it.getLong(1) to it.getText(2)}
            for(m in items) {
                val previous=old.remove(m.uri)
                if(previous?.second==m.stamp) continue
                if(previous!=null) {
                    exec("DELETE FROM media WHERE id=?",previous.first)
                    removed++
                }
                exec("INSERT INTO media(uri,name,mime,stamp,modified) VALUES(?,?,?,?,?)",m.uri,m.name,m.mime,m.stamp,m.modified)
                exec("SELECT last_insert_rowid()") { save(it.getLong(0),"name",listOf(Feature(m.name)),0) }
            }
            for((id,_) in old.values) exec("DELETE FROM media WHERE id=?",id)
            removed+=old.size
        }
        return removed
    }
    fun save(id:Long,key:String,data:List<Feature>,ms:Long,error:String="") {
        if(key in readers) exec("DELETE FROM redo WHERE item=? AND k=?",id,key)
        val text=data.map { it.text }.distinct().joinToString("\n").trim()
        val blob=data.mapNotNull { it.vec?.blob() }.fold(byteArrayOf()) { acc,b -> acc+b }
        exec("DELETE FROM feat WHERE item=? AND k=?",id,key)
        exec("INSERT INTO feat(item,k,raw,vec,ms,error) VALUES(?,?,?,?,?,?)",id,key,text,blob,ms,error)
        if(text.isNotEmpty()) {
            val columns=Words.fields(Words.tokens(text).take(1500))
            exec("INSERT INTO ft(rowid,words,stems,grams) VALUES(last_insert_rowid(),?,?,?)",*columns.toTypedArray())
        }
    }
    fun reset(key:String) {
        if(key=="errors") exec("DELETE FROM feat WHERE error<>''") else exec("DELETE FROM feat WHERE k=?",key)
    }
    internal fun removeCustom(key:String)=transaction {
        require(key.matches(Regex("hf_[a-f0-9]{64}")))
        reset(key)
        exec("DELETE FROM query_vec WHERE instr(encoder,?)=1","$key/")
        exec("UPDATE history SET mode='Всё' WHERE mode=?",key)
    }
    fun texts(id:Long)=buildMap {
        exec("SELECT k,raw,error FROM feat WHERE item=?",id) {
            put(it.getText(0),it.getText(2).ifEmpty { it.getText(1) })
        }
    }
    fun count():Int {
        var count=0
        exec("SELECT count(*) FROM media") {count=it.getLong(0).toInt()}
        return count
    }
    fun stats(sample:Boolean=false)=buildMap {
        val limit=if(sample) setting("sample",0) else 0
        val where=if(limit<=0) "" else "WHERE item IN (SELECT id FROM media ORDER BY modified DESC,id DESC LIMIT $limit)"
        exec("SELECT k,sum(error=''),sum(ms),sum(error<>'') FROM feat $where GROUP BY k") {
            put(it.getText(0),Stat(it.getLong(1).toInt(),it.getLong(2),it.getLong(3).toInt()))
        }
    }
    fun retryText(id:Long,keys:List<String>)=transaction {
        for(k in keys.filter { it in readers }) exec("INSERT OR IGNORE INTO redo VALUES(?,?)",id,k)
    }
    fun pending(enabled:List<String>,limit:Int):List<Task> {
        if(enabled.isEmpty()) return emptyList()
        val total=setting("sample",0)
        val list=mutableListOf<Task>()
        val args=enabled.joinToString(",") {"?"}
        exec("""SELECT m.id,m.uri,m.name,m.mime,group_concat(r.k) FROM redo r
            JOIN media m ON m.id=r.item WHERE r.k IN ($args) GROUP BY m.id LIMIT ?""",*enabled.toTypedArray(),limit) {
            list+=Task(Item(it.getLong(0),it.getText(1),it.getText(2),it.getText(3)),it.getText(4).split(","))
        }
        if(list.isNotEmpty()) return list
        val sql="""WITH pool AS (SELECT * FROM media ORDER BY modified DESC,id DESC LIMIT ?)
            SELECT m.id,m.uri,m.name,m.mime,coalesce(group_concat(f.k),'') FROM pool m
            LEFT JOIN feat f ON m.id=f.item AND f.k IN ($args)
            GROUP BY m.id HAVING count(f.k)<? ORDER BY m.modified DESC,m.id DESC LIMIT ?"""
        exec(sql,if(total==0) -1 else total,*enabled.toTypedArray(),enabled.size,limit) {
            list+=Task(Item(it.getLong(0),it.getText(1),it.getText(2),it.getText(3)),enabled-it.getText(4).split(",").toSet())
        }
        return list
    }
    // Preserve features only on a known, metadata-only operation.
    fun retime(item:Item,old:Long,new:Long,size:Long) {
        exec("UPDATE media SET stamp=?,modified=? WHERE id=? AND uri=? AND stamp=?",
            "$new/$size/${item.name}",new,item.id,item.uri,"$old/$size/${item.name}")
    }
    fun gallery()=buildList {
        exec("SELECT id,uri,name,mime FROM media ORDER BY modified DESC,id DESC") {
            add(Item(it.getLong(0),it.getText(1),it.getText(2),it.getText(3)))
        }
    }
    fun textRanks(query:String,exact:Boolean):List<Ranking> {
        val q=Words.tokens(query).take(16)
        if(q.isEmpty()) return emptyList()
        val terms=q.distinct().flatMap { w ->
            val basic=if(Words.compact(w)) listOf("words:$w","grams:"+Words.lookup(w)) else listOf("words:$w")
            if(exact) basic else basic+listOf("words:$w*","stems:"+Words.stem(w))+
                (if(w.length in 4..12) (2..w.length-2).map { "words : \"${w.take(it)} ${w.drop(it)}\"" } else emptyList())+Words.grams(w).take(12).map { "grams:$it" }
        }
        val scores=mutableMapOf<String,MutableMap<Long,Double>>()
        val enabled=models+"name"
        fun collect(s:SQLiteStatement) {
            val key=s.getText(1)
            if(key !in enabled) return
            val score=Words.score(q,s.getText(2).split(" "),!exact)
            if(score>0) scores.getOrPut(key){mutableMapOf()}[s.getLong(0)]=score
        }
        exec("""SELECT feat.item,feat.k,ft.words FROM ft JOIN feat ON feat.id=ft.rowid
            WHERE ft MATCH ? ORDER BY bm25(ft,6,3,0.5) LIMIT 1400""",terms.joinToString(" OR "),read=::collect)
        // A swapped letter in a short word can destroy all its trigrams.
        if(!exact && scores.isEmpty() && q.size==1 && q[0].length in 4..6) {
            val w=q[0]
            val patterns=w.indices.joinToString(" OR ") { "(' '||ft.words||' ') LIKE ?" }
            val args=w.indices.map { "% "+w.replaceRange(it,it+1,"_")+" %" }
            exec("SELECT feat.item,feat.k,ft.words FROM ft JOIN feat ON feat.id=ft.rowid WHERE $patterns LIMIT 400",*args.toTypedArray(),read=::collect)
        }
        return scores.map { (key,v) ->
            Ranking(key,setting("w$key",if(key=="name") 35 else 125)/100.0,v.entries.sortedByDescending { it.value }.map { it.key })
        }
    }
    fun nearest(k:String,query:FloatArray,min:Float=-1f):List<Long> {
        val scores=mutableListOf<Pair<Long,Float>>()
        val vec=FloatArray(query.size)
        exec("SELECT item,vec FROM feat WHERE k=? AND error=''",k) { s ->
            val buf=ByteBuffer.wrap(s.getBlob(1)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            var best=-1f
            while(buf.remaining()>=vec.size) { buf.get(vec); best=max(best,query.cosine(vec)) }
            if(best>=min) scores.add(s.getLong(0) to best)
        }
        return scores.sortedByDescending { it.second }.take(300).map { it.first }
    }
    fun copies(id:Long):Set<Long> {
        val out=mutableSetOf<Long>()
        exec("SELECT k,vec FROM feat WHERE item=? AND length(vec)>0",id) {
            val key=it.getText(0)
            val buf=ByteBuffer.wrap(it.getBlob(1)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val vec=FloatArray(dims[key] ?: return@exec)
            while(buf.remaining()>=vec.size) { buf.get(vec); out.addAll(nearest(key,vec,.97f)) }
        }
        return out-id
    }
    fun importLegacy(file:File):Int {
        var imported=0
        transaction {
            DataInputStream(file.inputStream().buffered()).use { stream ->
                while(true) {
                    val uri=stream.readUTF()
                    if(uri.isEmpty()) break
                    val stamp=String(ByteArray(stream.readUnsignedShort()).also { stream.readFully(it) },Charsets.UTF_8)
                    val bytes=ByteArray(stream.readUnsignedByte()*512*4)
                    stream.readFully(bytes)
                    require(bytes.size in 2048..6144)
                    exec("INSERT OR IGNORE INTO feat(item,k,raw,vec,ms,error) SELECT id,'clip','',?,0,'' FROM media WHERE uri=? AND stamp=?",bytes,uri,stamp)
                    exec("SELECT changes()") {imported+=it.getLong(0).toInt()}
                }
            }
        }
        return imported
    }
    override fun close()=db.close()
}

val visual get()=CustomCatalog.keys
val extraReaders=listOf("en","latin","cjk","korean","arabic","devanagari","el","th","ta","te")
val readers = listOf("eslav","cyrillic")+extraReaders
val dims get()=CustomCatalog.dimensions
data class Feature(val text:String="", val vec:FloatArray?=null)
