package dev.memegrep

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val imports=Mutex()
internal class ImportProblem(val label:Int):Exception()

internal fun Context.stockVision():Map<String,String> =
    assets.open("models.lock").bufferedReader().useLines { lines ->
        lines.filter { it.substringBefore(" ").endsWith("/vision.onnx") && ready(it.substringBefore('/')) }
            .associate { it.substringBefore('/') to it.substringAfterLast(' ') }
    }

internal fun Context.inspectModel(input:String):HubPlan {
    val plan=HubPlan.inspect(input,stockVision())
    if(CustomCatalog.entries.values.any { it.source.equals(plan.repo,true) && it.revision==plan.revision })
        throw ImportProblem(R.string.already_imported)
    if(plan.shared=="siglip") {
        val stock=assets.open("models.lock").bufferedReader().useLines { lines ->
            lines.filter { it.startsWith("siglip/") }.associate { it.substringBefore(' ').substringAfter('/') to it.substringAfterLast(' ') }
        }
        if(listOf("text.onnx","tokenizer.model").all { stock[it]==plan.files[it]?.digest })
            throw ImportProblem(R.string.already_imported)
    }
    return plan
}

internal suspend fun Context.importModel(plan:HubPlan?,zip:Uri?,progress:(Long)->Unit):CustomModel=imports.withLock {
    require((zip==null)!=(plan==null))
    val context=currentCoroutineContext()
    val stageDir=modelDir(".import")
    // Recover the staging directory after a process kill. Existing installations never change.
    stageDir.deleteRecursively()
    if(!stageDir.mkdirs()) throw IOException()
    try {
        val reserve=32L*1024*1024
        if(stageDir.usableSpace<(plan?.downloadSize ?: 0L)+reserve) throw IOException()
        var last=-1L
        val stage=PackageStage(stageDir) { bytes ->
            context.ensureActive()
            if(bytes-last>=1048576 || last<0) {
                if(stageDir.usableSpace<reserve) throw IOException()
                progress(bytes)
                last=bytes
            }
        }
        if(plan!=null) plan.download(stage)
        else {
            require(zip?.scheme=="content")
            stage.unzip(contentResolver.openInputStream(requireNotNull(zip)) ?: throw IOException())
        }
        val layout=stage.layout()
        val key=fingerprint(stage.hashes)
        if(key in CustomCatalog.entries) throw ImportProblem(R.string.already_imported)
        val shared=layout.sharedKey(stockVision(),stage.hashes.getValue("vision.onnx"))
        if(shared.isNotEmpty()) {
            if(!Packs.installed(this,shared)) Packs.install(this,shared)
            File(stageDir,"vision.onnx").delete()
        }
        progress(-1)
        val dimension=probePackage(stageDir,layout,shared) {
            context.ensureActive()
            if(lowMemory()) throw ImportProblem(R.string.low_memory)
        }
        val model=CustomModel(key,plan?.repo ?: "ZIP",plan?.revision.orEmpty(),
            layout.family,layout.side,dimension,shared)
        File(stageDir,"profile.json").writeText(model.json())
        context.ensureActive()
        val target=modelDir(key)
        if(target.exists() || !stageDir.renameTo(target)) throw IOException()
        CustomCatalog.reload(target.parentFile!!)
        return@withLock model
    } finally { stageDir.deleteRecursively() }
}

internal suspend fun Context.removeModel(model:CustomModel)=imports.withLock {
    // Never delete weights underneath the indexer or an in-flight text/image query.
    if(!gate.tryLock()) throw ImportProblem(R.string.busy)
    try {
        encoding.withLock {
            val key=model.key
            require(CustomCatalog.entries[key]==model)
            val dir=modelDir(key)
            Store(this).use { it.removeCustom(key) }
            prefs.edit().remove(key).remove("w$key").remove("pin.$key").remove("completeStamp")
                .putBoolean("compactPending",true).putLong("changed",System.currentTimeMillis()).apply()
            val deleted=dir.deleteRecursively()
            CustomCatalog.reload(dir.parentFile!!)
            if(!deleted) throw IOException()
        }
    } finally { gate.unlock() }
}
