package dev.memegrep

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

// The multilingual CLIP text encoder uses the cased BERT basic tokenizer.
// Split Han before WordPiece, or the entire word can become one [UNK].
private val han=Regex("\\p{IsHan}")
internal fun basicText(text:String)=han.replace(text) { " ${it.value} " }
internal fun tokenizerRevision(key:String,text:String)=
    if(key=="clip" && han.containsMatchIn(text)) "bpe2" else "bpe1"

class Tokens(val key:String, dir:File) {
    private val ids=HashMap<String,Int>()
    private val merge=HashMap<String,Int>()
    private val bytes=Array(256) { "" }
    init {
        when(key) {
            "clip" -> File(dir,"vocab.txt").useLines { lines -> lines.forEachIndexed { i,s -> ids[s]=i } }
            "mobile", "clip-bpe" -> {
                val m=JSONObject(File(dir,"tokenizer.json").readText()).getJSONObject("model")
                val vocab=m.getJSONObject("vocab")
                vocab.keys().forEach { ids[it]=vocab.getInt(it) }
                val merges=m.getJSONArray("merges")
                require(vocab.length()==49408 && merges.length() in 1..50000)
                require(ids["<|startoftext|>"]==49406 && ids["<|endoftext|>"]==49407)
                require(ids.values.all { it in 0..49407 })
                for(i in 0 until merges.length()) {
                    val pair=merges.optJSONArray(i)
                    val name=if(pair==null) merges.getString(i) else pair.getString(0)+" "+pair.getString(1)
                    merge[name]=i
                }
                var n=256
                for(i in 0..255) bytes[i]=(if(i in 33..126||i in 161..172||i>=174) i else n++).toChar().toString()
            }
            "siglip" -> {
                // SentencePiece ModelProto, repeated SentencePiece field #1. Gemma orders BPE by id.
                val buf=ByteBuffer.wrap(File(dir,"tokenizer.model").readBytes())
                fun varint():Int {
                    var n=0
                    for(s in 0..28 step 7) {
                        val v=buf.get().toInt()
                        n=n or ((v and 127) shl s)
                        if(v>=0) return n
                    }
                    error("Invalid token")
                }
                var i=0
                while(buf.hasRemaining() && varint()==10) {
                    val len=varint()
                    require(len in 1..buf.remaining())
                    val end=buf.position()+len
                    require(varint()==10)
                    val piece=ByteArray(varint().also { require(it in 1..(end-buf.position()) && i<256000) })
                    buf.get(piece)
                    ids[String(piece,Charsets.UTF_8)]=i++
                    buf.position(end)
                }
                require(i==256000)
            }
        }
    }
    private fun bpe(parts:MutableList<String>):List<Int> {
        while(parts.size>1) {
            var best=Int.MAX_VALUE
            var pos=-1
            for(i in 0 until parts.lastIndex) {
                val rank=when(key) {
                    "mobile", "clip-bpe" -> merge[parts[i]+" "+parts[i+1]]
                    else -> ids[parts[i]+parts[i+1]]
                }
                if(rank!=null && rank<best) { best=rank; pos=i }
            }
            if(pos<0) break
            parts[pos]+=parts.removeAt(pos+1)
        }
        return parts.flatMap { s -> ids[s]?.let { listOf(it) } ?: s.toByteArray().map { ids["<0x%02X>".format(it)]?:3 } }
    }
    fun encode(raw:String):LongArray {
        val text=raw.take(320).trim()
        val result=mutableListOf<Int>()
        when(key) {
            "clip" -> {
                result+=101
                for(word in Regex("[\\p{L}\\p{N}]+|[^\\s]").findAll(basicText(text)).map { it.value }) {
                    val pieces=mutableListOf<Int>()
                    var start=0
                    while(start<word.length) {
                        val prefix=if(start==0) "" else "##"
                        val end=(word.length downTo start+1).firstOrNull { ids.containsKey(prefix+word.substring(start,it)) }
                        if(end==null) { pieces.clear(); pieces+=100; break }
                        pieces+=ids.getValue(prefix+word.substring(start,end))
                        start=end
                    }
                    result+=pieces
                }
                return (result.take(127)+102).map { it.toLong() }.toLongArray()
            }
            "mobile", "clip-bpe" -> {
                result+=49406
                for(word in Regex("'s|'t|'re|'ve|'m|'ll|'d|\\p{L}+|\\p{N}|[^\\s\\p{L}\\p{N}]+").findAll(text.lowercase())) {
                    val parts=word.value.toByteArray().map { bytes[it.toInt() and 255] }.toMutableList()
                    parts[parts.lastIndex]+="</w>"
                    result+=bpe(parts)
                }
                return (result.take(76)+49407).map { it.toLong() }.toLongArray().copyOf(77)
            }
            else -> {
                val parts=text.lowercase().replace(Regex("\\p{P}"),"").replace(Regex("\\s+"),"▁")
                    .map { it.toString() }.toMutableList()
                return (bpe(parts).take(63)+1).map { it.toLong() }.toLongArray().copyOf(64)
            }
        }
    }
}
