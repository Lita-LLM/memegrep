package dev.memegrep

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

// Only fixed profiles implemented in the app. Repository metadata is never executable.
internal enum class Family(val tokenizer:String) {
    CLIP("tokenizer.json"), SIGLIP2("tokenizer.model")
}

internal fun ByteArray.hex()=joinToString("") { "%02x".format(it) }
internal fun fingerprint(files:Map<String,String>):String {
    val data=files.toSortedMap().entries.joinToString("\n") { (name,hash)->"$name $hash" }
    return "hf_"+MessageDigest.getInstance("SHA-256").digest("vision-v1\n$data".toByteArray()).hex()
}

internal data class CustomModel(val key:String,val source:String,val revision:String,val family:Family,
                                val side:Int,val dimension:Int,val shared:String="") {
    val label get()=source.substringAfterLast('/').takeUnless { it=="ZIP" }
        ?.plus(" · "+key.substring(3,9)) ?: "$family · $side · "+key.substring(3,9)
    init {
        require(key.matches(Regex("hf_[a-f0-9]{64}")) && side in 128..512 && dimension in 64..2048)
        require(shared.isEmpty() || side==224 && (shared=="clip" && family==Family.CLIP && dimension==512 ||
            shared=="siglip" && family==Family.SIGLIP2 && dimension==768))
    }

    fun json()=JSONObject().put("key",key).put("source",source).put("revision",revision)
        .put("family",family.name).put("side",side).put("dim",dimension).put("shared",shared).toString()

    companion object {
        fun read(dir:File):CustomModel {
            val data=JSONObject(File(dir,"profile.json").readText())
            require(data.getString("key")==dir.name)
            val profile=CustomModel(dir.name,data.getString("source"),data.getString("revision"),
                Family.valueOf(data.getString("family")),data.getInt("side"),data.getInt("dim"),data.getString("shared"))
            require(File(dir,"text.onnx").isFile && File(dir,profile.family.tokenizer).isFile &&
                (profile.shared.isNotEmpty() || File(dir,"vision.onnx").isFile))
            return profile
        }
    }
}

internal object CustomCatalog {
    private class Snapshot(val models:Map<String,CustomModel>) {
        val dimensions=mapOf("clip" to 512,"mobile" to 512,"siglip" to 768)+models.mapValues { it.value.dimension }
        val keys=dimensions.keys.toList()
    }
    @Volatile private var snapshot=Snapshot(emptyMap())
    val entries get()=snapshot.models
    val dimensions get()=snapshot.dimensions
    val keys get()=snapshot.keys
    // Immutable snapshots for the worker, picker and settings. No disk reads during search.
    @Synchronized fun reload(root:File) {
        snapshot=Snapshot(root.listFiles().orEmpty().filter { it.name.startsWith("hf_") }
            .mapNotNull { runCatching { CustomModel.read(it) }.getOrNull() }
            .sortedBy { it.label }.associateBy { it.key })
    }
}
internal fun featureKey(key:String)=CustomCatalog.entries[key]?.shared?.ifEmpty { key } ?: key
internal fun isSiglip(key:String)=key=="siglip" || CustomCatalog.entries[key]?.family==Family.SIGLIP2
internal fun imageSide(key:String)=CustomCatalog.entries[key]?.side ?: if(key=="mobile") 256 else 224
