package dev.memegrep

import android.content.Context
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

val titles get() = stockTitles + CustomCatalog.entries.mapValues { it.value.label }
internal val stockTitles get() = linkedMapOf("clip" to "CLIP · Multilingual", "eslav" to "PaddleOCR · East Slavic",
    "cyrillic" to "PaddleOCR · Cyrillic", "siglip" to "SigLIP 2 Base",
    "en" to "PaddleOCR · English", "latin" to "PaddleOCR · Latin",
    "cjk" to "PaddleOCR · 中文 / 日本語", "korean" to "PaddleOCR · 한국어",
    "arabic" to "PaddleOCR · العربية", "devanagari" to "PaddleOCR · देवनागरी",
    "el" to "PaddleOCR · Ελληνικά", "th" to "PaddleOCR · ไทย",
    "ta" to "PaddleOCR · தமிழ்", "te" to "PaddleOCR · తెలుగు",
    "caption" to tr(R.string.caption_model))
val Context.prefs get() = getSharedPreferences("settings",0)
fun Context.on(k:String) = prefs.getBoolean(k,k in listOf("clip","eslav","fuzzy","notify","history","expand","outline","economy"))
fun Context.num(k:String,default:Int) = prefs.getInt(k,default)
fun Context.str(k:String) = prefs.getString(k,"").orEmpty()
fun Context.enabled() = titles.keys.filter { on(it) && (it!="caption" || on("remote") || on("loopback")) && ready(it) }
fun Context.indexKeys():List<String> {
    val remoteOnly=on("remote") && on("serverOnly")
    return enabled().map(::featureKey).distinct().filterNot { remoteOnly && it.startsWith("hf_") }
}
fun Context.modelDir(key:String) = File(noBackupFilesDir,"v1/$key")
internal fun packId(key:String)=if(key in listOf("eslav","cyrillic","det")) "ocr" else key
internal fun Context.detectorFolder()=if(ready("ocr")) "ocr" else "det"
internal fun included(id:String,bundled:Boolean)=bundled && (id=="ocr" || id=="clip")
internal fun packReady(key:String,bundled:Boolean,installed:(String)->Boolean):Boolean {
    val id=packId(key)
    if(id in extraReaders) return installed(id) && (bundled || installed("ocr") || installed("det"))
    return id=="caption" || included(id,bundled) || installed(id)
}
fun Context.ready(key:String):Boolean {
    if(key.startsWith("hf_")) {
        val profile=CustomCatalog.entries[key] ?: return false
        return profile.shared.isEmpty() || ready(profile.shared)
    }
    return packReady(key,BuildConfig.BUNDLED_MODELS) { Packs.installed(this,it) }
}

object Packs {
    // A package can only be added while the process is alive. Avoid stat() on every recomposition.
    private val installed=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal fun installed(ctx:Context,id:String):Boolean {
        if(id in installed) return true
        if(!File(ctx.modelDir(id),"ok").isFile) return false
        installed.add(id)
        return true
    }
    @Synchronized fun install(ctx:Context, id:String, archive:android.net.Uri?=null,
                              download:Boolean=false, progress:(Long)->Unit={}) {
        require(id in extraReaders || id in listOf("clip","siglip","ocr"))
        val directory=ctx.modelDir(id)
        if(ctx.ready(id) && installed(ctx,id)) return
        // The old bundle already has a verified detector. New readers share
        // a single copy even if neither Cyrillic reader has been installed.
        val needDetector=id in extraReaders && !ctx.ready("ocr") && !installed(ctx,"det")
        val detector=ctx.modelDir("det")
        val bundled=included(id,BuildConfig.BUNDLED_MODELS)
        check(archive!=null || bundled || download) { tr(R.string.install_hint) }
        val files=ctx.assets.open("models.lock").bufferedReader().useLines { lines ->
            lines.map { it.split(" ") }.filter { (it[0].startsWith("$id/") ||
                needDetector && it[0]=="ocr/det.onnx") && !it[0].endsWith("gpu.onnx") }
                .associateBy { it[0].substringAfter('/') }.toMutableMap()
        }
        require(files.isNotEmpty())
        directory.mkdirs()
        var bytes=0L
        fun copy(name:String,input:java.io.InputStream) {
            val entry=files[name]?:return
            val sha=MessageDigest.getInstance("SHA-256")
            val target=if(needDetector && name=="det.onnx") detector else directory
            target.mkdirs()
            val temp=File(target,"$name.part")
            temp.outputStream().buffered().use { out ->
                val buf=ByteArray(131072)
                while(true) {
                    val n=input.read(buf)
                    if(n<0) break
                    out.write(buf,0,n)
                    sha.update(buf,0,n)
                    bytes+=n
                    require(bytes<500_000_000)
                    progress(bytes)
                }
            }
            check(sha.digest().joinToString(""){"%02x".format(it)}==entry[2]) { tr(R.string.invalid_hash,name) }
            check(temp.renameTo(File(target,name)))
            files.remove(name)
        }
        if(archive!=null) {
            ZipInputStream(ctx.contentResolver.openInputStream(archive)!!).use { zip ->
                while(files.isNotEmpty()) {
                    val name=zip.nextEntry?.name?.substringAfterLast('/')?:break
                    if(name=="det.onnx" && id in extraReaders && !needDetector) continue
                    require(name in files)
                    copy(name,zip)
                }
            }
        } else {
            files.toMap().forEach { (name,row) ->
                val input=if(bundled) ctx.assets.open(row[0])
                else URL(row[1]).openConnection().apply { connectTimeout=12000; readTimeout=60000 }.getInputStream()
                input.use { copy(name,it) }
            }
        }
        require(files.isEmpty()) { tr(R.string.missing_files) }
        if(needDetector) File(detector,"ok").writeText("1")
        File(directory,"ok").writeText("1")
    }
}

fun Context.dbFile()=getDatabasePath("lab.db")
fun Store(ctx:Context)=Store(ctx.dbFile().absolutePath,ctx.enabled(),ctx::num)
