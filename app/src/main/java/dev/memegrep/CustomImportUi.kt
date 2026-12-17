package dev.memegrep

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import kotlinx.coroutines.*

private fun importError(e:Exception)=tr(when(e) {
    is ImportProblem -> e.label
    is IOException, is SecurityException -> R.string.install_failed
    else -> R.string.unsupported_model
})

@Composable
internal fun Context.CustomImportButton(enabled:Boolean,changed:(String)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Button({open=true},Modifier.fillMaxWidth(),enabled=enabled) {
        Icon(Icons.Rounded.Add,null)
        Spacer(Modifier.width(8.dp))
        Text(tr(R.string.custom_model))
    }
    if(!open) return
    var repo by rememberSaveable { mutableStateOf("") }
    var plan by remember { mutableStateOf<HubPlan?>(null) }
    var error by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    var bytes by remember { mutableLongStateOf(0) }
    val scope=rememberCoroutineScope()
    val current=plan
    val idle=task==null
    fun start(block:suspend ()->Unit) {
        error=""
        bytes=0
        task=scope.launch {
            try { block() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { error=importError(e) }
            finally { task=null }
        }
    }
    fun install(source:HubPlan?,uri:Uri?)=start {
        val model=withContext(Dispatchers.IO) { importModel(source,uri) { bytes=it } }
        changed(tr(R.string.import_ready,model.label))
        open=false
    }
    val choose=rememberLauncherForActivityResult(OpenDocument()) { uri->
        if(uri!=null) install(null,uri)
    }
    AlertDialog(onDismissRequest={ if(idle) open=false },title={Text(tr(R.string.custom_model))},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(tr(R.string.custom_help),fontSize=14.sp)
                OutlinedTextField(repo,{ repo=it.take(240);plan=null;error="" },singleLine=true,
                    enabled=idle,label={Text("Hugging Face")},placeholder={Text("owner/repo")},
                    modifier=Modifier.fillMaxWidth())
                if(current==null && idle) {
                    for((label,id) in listOf("CLIP ViT-B/32 · EN" to "Xenova/clip-vit-base-patch32",
                        "SigLIP 2 Base · 384 px" to "onnx-community/siglip2-base-patch16-384-ONNX")) {
                        TextButton({repo=id;error=""}) { Text(label) }
                    }
                    OutlinedButton({choose.launch(arrayOf("application/zip","application/octet-stream"))},
                        Modifier.fillMaxWidth()) { Text(tr(R.string.zip_import)) }
                }
                if(current!=null) {
                    Card {
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(current.repo,fontWeight=FontWeight.Bold)
                            Text("${current.layout.family} · ${current.layout.side} px · "+
                                "%.1f MiB".format(current.downloadSize/1048576.0),color=MaterialTheme.colorScheme.primary)
                            Text("${current.revision.take(12)} · ${current.license}",fontSize=13.sp)
                            Text(current.files.getValue("text.onnx").path.substringAfterLast('/'),fontSize=13.sp)
                            if(current.shared.isNotEmpty()) Text(tr(R.string.shared_index,modelLabel(current.shared)))
                            else Text(current.files.getValue("vision.onnx").path.substringAfterLast('/'),fontSize=13.sp)
                        }
                    }
                }
                if(current!=null && BuildConfig.FDROID) Text(tr(R.string.external_models),fontSize=14.sp)
                if(!idle) {
                    if(bytes>0 && current!=null)
                        LinearProgressIndicator(progress={ (bytes.toFloat()/current.downloadSize).coerceIn(0f,1f) },Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(bytes<0) Text(tr(R.string.probing_model))
                    else if(bytes>0) Text(tr(R.string.downloading,bytes/1048576))
                }
                if(error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            if(idle) Button({
                if(current==null) start {
                    val input=repo
                    plan=withContext(Dispatchers.IO) { inspectModel(input) }
                } else install(current,null)
            },enabled=repo.isNotBlank()) { Text(tr(if(current==null) R.string.inspect_model else R.string.download)) }
        },dismissButton={
            TextButton({ if(idle) open=false else task?.cancel() }) { Text(tr(R.string.cancel)) }
        })
}

@Composable
internal fun Context.CustomModelDetails(model:CustomModel,changed:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    Text("${model.source} · ${model.family} · ${model.side} px · ${model.dimension}D"+
        if(model.revision.isEmpty()) "" else " · "+model.revision.take(12),fontSize=13.sp)
    if(model.shared.isNotEmpty()) Text(tr(R.string.shared_index,modelLabel(model.shared)),fontSize=14.sp)
    else if(on("remote") && on("serverOnly")) Text(tr(R.string.custom_local),color=MaterialTheme.colorScheme.error)
    TextButton({deleting=true}) { Text(tr(R.string.remove_model)) }
    if(deleting) AlertDialog(onDismissRequest={deleting=false},title={Text(model.label)},
        text={Text(tr(R.string.remove_model_confirm))},
        confirmButton={TextButton({
            deleting=false
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { removeModel(model) }
                    changed("")
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) { changed(importError(e)) }
            }
        }) { Text(tr(R.string.remove_model)) }},
        dismissButton={TextButton({deleting=false}) { Text(tr(R.string.cancel)) }})
}
