package dev.memegrep

import android.content.Context
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val encoding=Mutex()
data class Results(val hits:List<Hit>,val cached:Int,val hints:List<String>)

private fun Context.revisions():Map<String,String> {
    val lock=assets.open("models.lock").bufferedReader().use { it.readLines() }
    return listOf("clip","siglip","mobile").associateWith { k->
        val files=lock.filter { it.startsWith("$k/") }.sorted().joinToString("\n")
        val hash=MessageDigest.getInstance("SHA-256").digest(files.toByteArray())
        hash.joinToString("") { "%02x".format(it) }
    }
}

// Serialize heavy text encoders across cancelled searches. Never cache a list of media IDs.
suspend fun Context.search(q:String,mode:String):Results=encoding.withLock {
    Store(this).use { db ->
        val lists=mutableListOf<Ranking>()
        val revision=revisions()
        val query=q.trim()
        val remember=on("history")
        val vectors=mutableMapOf<String,FloatArray>()
        var cached=0
        val hints=linkedSetOf<String>()
        if(mode!="Смысл" && mode !in visual) lists+=db.textRanks(query,mode=="Точно" || !on("fuzzy"))
            .filter { mode !in titles || it.model==mode }
        if(mode=="Всё" || mode=="Смысл" || mode in visual) {
            val stats=db.stats()
            for(k in enabled().filter { it in visual && (mode !in visual || mode==it) && (stats[featureKey(it)]?.count?:0)>0 }) {
                currentCoroutineContext().ensureActive()
                val weight=if(mode==k) 100 else num("w"+k,100)
                if(weight<=0) continue
                val prompts=Prompts.variants(k,query,on("expand"))
                hints+=prompts.drop(1).map { it.first }
                val version="$k/${revision[k]?:k}/${tokenizerRevision(k,query)}/$prompts"
                val old=if(remember) db.cached(query,version,dims.getValue(k)) else null
                val vec=if(old!=null) {
                    cached++
                    old
                } else QueryEncoder(this,k).use { encoder ->
                    val v=FloatArray(dims.getValue(k))
                    for((prompt,factor) in prompts) {
                        currentCoroutineContext().ensureActive()
                        val part=encoder.encode(prompt)
                        for(i in v.indices) v[i]+=part[i]*factor
                    }
                    v.unit().also { vectors[version]=it }
                }
                currentCoroutineContext().ensureActive()
                lists.add(Ranking(k,weight/100.0,db.nearest(featureKey(k),vec)))
            }
        }
        val hits=fuse(lists)
        currentCoroutineContext().ensureActive()
        if(remember && on("history")) db.record(Recent(query,mode),vectors)
        Results(hits,cached,hints.toList())
    }
}

internal fun matchesPicker(mime:String,type:String?,allowed:List<String>):Boolean {
    fun matches(pattern:String)=pattern=="*/*" || pattern==mime || pattern==mime.substringBefore('/')+"/*"
    return (mime.startsWith("image/") || mime.startsWith("video/")) &&
        (type==null || matches(type)) && (allowed.isEmpty() || allowed.any(::matches))
}

internal suspend fun Context.similarTo(uri:android.net.Uri,video:Boolean):List<Hit>?=encoding.withLock {
    Store(this).use { db ->
        val stats=db.stats()
        val keys=enabled().filter { it in visual && num("w"+it,100)>0 && (stats[featureKey(it)]?.count ?: 0)>0 }.distinctBy(::featureKey)
        if(keys.isEmpty()) return@withLock null
        val bitmap=referenceFrame(uri,video)
        try {
            fuse(keys.map { k ->
                currentCoroutineContext().ensureActive()
                Ranking(k,num("w"+k,100)/100.0,db.nearest(featureKey(k),referenceVector(featureKey(k),bitmap)))
            })
        } finally { bitmap.recycle() }
    }
}
