package dev.memegrep

import java.io.*
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import kotlin.math.abs

private const val MiB=1048576L
private const val MAX_TOTAL=1280*MiB
private val slug=Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
private val gitId=Regex("[a-f0-9]{40}")
private val sha256=Regex("[a-f0-9]{64}")

internal fun repositoryId(input:String):String {
    var id=input.trim()
    for(prefix in listOf("https://huggingface.co/","https://hf.co/")) {
        if(id.startsWith(prefix)) { id=id.removePrefix(prefix).trimEnd('/').removeSuffix("/tree/main");break }
    }
    require(slug.matches(id) && ".." !in id && !id.endsWith('.'))
    return id
}

internal data class Layout(val family:Family,val side:Int) {
    companion object {
        fun parse(config:JSONObject,pre:JSONObject):Layout {
            val text=config.getJSONObject("text_config")
            val vision=config.getJSONObject("vision_config")
            val side=vision.optInt("image_size",224)
            require(side in 128..512)
            val family=when(config.getString("model_type")) {
                "clip" -> {
                    require(text.optInt("vocab_size",49408)==49408 && text.optInt("max_position_embeddings",77)==77)
                    Family.CLIP
                }
                "siglip","siglip2" -> {
                    require(text.optInt("vocab_size")==256000 && text.optInt("max_position_embeddings",64)==64)
                    Family.SIGLIP2
                }
                else -> throw IllegalArgumentException()
            }
            val clip=family==Family.CLIP
            val size=pre.getJSONObject(if(clip) "crop_size" else "size")
            require(size.getInt("width")==side && size.getInt("height")==side)
            require(pre.optBoolean("do_normalize",true) && pre.optBoolean("do_rescale",true) &&
                pre.optBoolean("do_center_crop",clip)==clip &&
                abs(pre.optDouble("rescale_factor",1.0/255)-1.0/255)<1e-7)
            for((key,values) in listOf("image_mean" to clipMean,"image_std" to clipStd)) {
                val channels=pre.getJSONArray(key)
                require(channels.length()==3)
                for(i in 0..2) require(abs(channels.getDouble(i)-(if(clip) values[i] else .5f))<1e-5)
            }
            return Layout(family,side)
        }
    }
}
internal val clipMean=floatArrayOf(.48145466f,.4578275f,.40821073f)
internal val clipStd=floatArrayOf(.26862954f,.26130258f,.27577711f)

private fun maxSize(name:String)=when(name) {
    "vision.onnx","text.onnx" -> 768*MiB
    "tokenizer.json","tokenizer.model" -> 6*MiB
    else -> 256*1024L
}

internal data class Artifact(val path:String,val size:Long,val digest:String) {
    init { require(sha256.matches(digest) || gitId.matches(digest)) }
    fun verify(actual:Long,sha:String,git:String) {
        if(actual!=size || digest!=if(sha256.matches(digest)) sha else git) throw IOException("Digest")
    }
}

private fun <T> fetch(url:String,consume:(InputStream)->T):T {
    var target=URL(url)
    repeat(6) {
        val host=target.host.lowercase()
        require(target.protocol=="https" && target.userInfo==null && target.port in listOf(-1,443) &&
            (host=="huggingface.co" || host.endsWith(".huggingface.co") || host.endsWith(".hf.co")))
        val connection=target.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects=false
            connection.connectTimeout=15000
            connection.readTimeout=45000
            connection.setRequestProperty("Accept-Encoding","identity")
            when(connection.responseCode) {
                200 -> return connection.inputStream.use(consume)
                301,302,303,307,308 -> target=URL(target,connection.getHeaderField("Location") ?: throw IOException())
                else -> throw IOException("HTTP ${connection.responseCode}")
            }
        } finally { connection.disconnect() }
    }
    throw IOException("Redirects")
}

private fun InputStream.bounded(max:Long):ByteArray {
    val out=ByteArrayOutputStream()
    val buffer=ByteArray(16384)
    while(true) {
        val n=read(buffer)
        if(n<0) return out.toByteArray()
        require(out.size()+n<=max)
        out.write(buffer,0,n)
    }
}

private fun ByteArray.digest(algorithm:String)=MessageDigest.getInstance(algorithm).digest(this).hex()
private fun gitBlob(size:Long)=MessageDigest.getInstance("SHA-1").apply { update("blob $size\u0000".toByteArray()) }

internal data class HubPlan(val repo:String,val revision:String,val license:String,val layout:Layout,
                            val files:Map<String,Artifact>,val shared:String) {
    val downloadSize get()=files.filterKeys { it!="vision.onnx" || shared.isEmpty() }.values.sumOf { it.size }
    fun download(stage:PackageStage) {
        for((name,asset) in files) {
            if(name=="vision.onnx" && shared.isNotEmpty()) stage.hashes[name]=asset.digest
            else fetch("https://huggingface.co/$repo/resolve/$revision/${asset.path}") {
                stage.write(name,it,asset)
            }
        }
    }

    companion object {
        fun inspect(input:String,available:Map<String,String>):HubPlan {
            val repo=repositoryId(input)
            val data=fetch("https://huggingface.co/api/models/$repo?blobs=true") {
                JSONObject(it.bounded(2*MiB).toString(Charsets.UTF_8))
            }
            return plan(repo,data,available) { url,asset ->
                val content=fetch(url) { it.bounded(asset.size) }
                asset.verify(content.size.toLong(),content.digest("SHA-256"),gitBlob(asset.size).digest(content).hex())
                JSONObject(content.toString(Charsets.UTF_8))
            }
        }

        fun plan(repo:String,data:JSONObject,available:Map<String,String>,read:(String,Artifact)->JSONObject):HubPlan {
            require(repositoryId(repo)==repo && repo.equals(data.getString("id"),true))
            val rev=data.getString("sha")
            require(gitId.matches(rev))
            val siblings=data.getJSONArray("siblings")
            val lookup=(0 until siblings.length()).map { siblings.getJSONObject(it) }.associateBy { it.getString("rfilename") }
            val files=linkedMapOf<String,Artifact>()
            fun add(name:String,path:String=name):Artifact {
                val row=requireNotNull(lookup[path])
                val size=row.getLong("size")
                require(size in 1..maxSize(name))
                val hash=row.optJSONObject("lfs")?.getString("sha256") ?: row.getString("blobId")
                return Artifact(path,size,hash).also { files[name]=it }
            }
            fun json(name:String)=read("https://huggingface.co/$repo/resolve/$rev/$name",add(name))
            val layout=Layout.parse(json("config.json"),json("preprocessor_config.json"))
            add(layout.family.tokenizer)
            // Both towers must use the same export convention. Never download a combined model.
            val pair=sequence {
                for(suffix in listOf("_quantized","_int8","_uint8",""))
                    for(dir in listOf("onnx/",""))
                        yield("${dir}vision_model$suffix.onnx" to "${dir}text_model$suffix.onnx")
                yield("vision.onnx" to "text.onnx")
            }.firstOrNull { (v,t)-> v in lookup && t in lookup }
            requireNotNull(pair)
            val vision=add("vision.onnx",pair.first)
            add("text.onnx",pair.second)
            require(files.values.sumOf { it.size }<=MAX_TOTAL)
            val license=data.optJSONObject("cardData")?.optString("license").orEmpty()
                .takeIf { it.matches(Regex("[a-zA-Z0-9.-]{1,48}")) } ?: "—"
            return HubPlan(repo,rev,license,layout,files,layout.sharedKey(available,vision.digest))
        }
    }
}

internal fun Layout.sharedKey(available:Map<String,String>,digest:String):String {
    val stock=if(family==Family.CLIP) "clip" else "siglip"
    return if(side==224 && available[stock]==digest) stock else ""
}

internal class PackageStage(val dir:File,val progress:(Long)->Unit) {
    val hashes=mutableMapOf<String,String>()
    private var bytes=0L
    private val buffer=ByteArray(128*1024)

    private fun canonical(path:String):String {
        val name=path.removePrefix("onnx/")
        return when(name) {
            "config.json","preprocessor_config.json","tokenizer.json","tokenizer.model","vision.onnx","text.onnx" -> name
            else -> Regex("(vision|text)_model(?:_quantized|_int8|_uint8)?[.]onnx")
                .matchEntire(name)?.let { it.groupValues[1]+".onnx" } ?: throw IllegalArgumentException()
        }
    }

    fun unzip(input:InputStream) {
        ZipInputStream(input.buffered()).use { zip ->
            while(true) {
                val item=zip.nextEntry ?: break
                if(item.name=="onnx/" && item.isDirectory) { require(zip.read()==-1); continue }
                val name=canonical(item.name)
                write(name,zip)
            }
        }
    }

    fun write(name:String,input:InputStream,asset:Artifact?=null) {
        require(canonical(name)==name && name !in hashes)
        val sha=MessageDigest.getInstance("SHA-256")
        val git=asset?.takeIf { gitId.matches(it.digest) }?.let { gitBlob(it.size) }
        var count=0L
        File(dir,name).outputStream().buffered().use { out ->
            while(true) {
                val n=input.read(buffer)
                if(n<0) break
                count+=n
                bytes+=n
                require(count<=(asset?.size ?: maxSize(name)) && bytes<=MAX_TOTAL)
                progress(bytes)
                out.write(buffer,0,n)
                sha.update(buffer,0,n)
                git?.update(buffer,0,n)
            }
        }
        require(count>0)
        val hash=sha.digest().hex()
        asset?.verify(count,hash,git?.digest()?.hex().orEmpty())
        hashes[name]=hash
    }

    fun layout():Layout {
        fun config(name:String):JSONObject {
            require(name in hashes)
            return JSONObject(File(dir,name).readText())
        }
        val layout=Layout.parse(config("config.json"),config("preprocessor_config.json"))
        require(hashes.keys==setOf("config.json","preprocessor_config.json",layout.family.tokenizer,"vision.onnx","text.onnx"))
        return layout
    }
}
