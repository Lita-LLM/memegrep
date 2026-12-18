package dev.memegrep

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

internal data class FileLocation(val volume:String,val folder:String,val name:String) {
    val parentId get()="$volume:$folder"
    val relative get()=if(folder.isEmpty()) name else "$folder/$name"
    val storage get()=if(volume=="primary") tr(R.string.internal_storage) else tr(R.string.volume,volume)
}

// Only ExternalStorageProvider uses this layout. Document IDs of other providers are opaque.
internal fun locationFromDocument(id:String):FileLocation? {
    val volume=id.substringBefore(':',"")
    val path=id.substringAfter(':',"")
    if(!volume.matches(Regex("[A-Za-z0-9_-]+")) || path.contains('\u0000') ||
        path.split('/').any { it.isEmpty() || it=="." || it==".." }) return null
    return FileLocation(volume,path.substringBeforeLast('/',""),path.substringAfterLast('/'))
}

internal fun locationFromMedia(volume:String,relative:String?,name:String):FileLocation? {
    if(relative==null || volume=="external" || volume=="internal" || '/' in name || ':' in volume) return null
    val root=if(volume=="external_primary") "primary" else volume.uppercase()
    return locationFromDocument("$root:"+relative.trim('/').let { if(it.isEmpty()) name else "$it/$name" })
}

// Re-read the actual location when the viewer resumes. A media ID can survive a move.
private fun Context.locate(item:Item):FileLocation? {
    val uri=Uri.parse(item.uri)
    val columns=when(uri.authority) {
        MediaStore.AUTHORITY -> arrayOf(MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.DISPLAY_NAME)
        external -> arrayOf(Document.COLUMN_DOCUMENT_ID)
        else -> return null
    }
    return contentResolver.query(uri,columns,null,null,null)?.use { c ->
        if(!c.moveToFirst()) return null
        if(uri.authority==external) locationFromDocument(c.getString(0).orEmpty())
        else locationFromMedia(c.getString(0).orEmpty(),c.getString(1),c.getString(2).orEmpty())
    }
}

@Composable internal fun FileActions(item:Item) {
    val ctx=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var location by remember(item.uri) { mutableStateOf<FileLocation?>(null) }
    var checked by remember(item.uri) { mutableStateOf(false) }
    val picker=rememberLauncherForActivityResult(StartActivityForResult()) { /* Viewing only. */ }
    fun message(s:String)=Toast.makeText(ctx,s,Toast.LENGTH_SHORT).show()
    fun copy(text:String) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MemeGrep",text))
        message(tr(R.string.copied))
    }
    LaunchedEffect(lifecycle,item.uri) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            location=try { withContext(Dispatchers.IO) { ctx.locate(item) } }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { null }
            checked=true
        }
    }
    val file=location
    Column(Modifier.fillMaxWidth()) {
        if(file!=null) {
            val parent=DocumentsContract.buildDocumentUri(external,file.parentId)
            fun browse(system:Boolean) {
                try {
                    if(system) {
                        // The picker accepts an initial directory. Never request a tree grant.
                        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type="*/*"
                            putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                            putExtra(DocumentsContract.EXTRA_INITIAL_URI,parent)
                        })
                    } else {
                        // No read grant for the parent or its other files.
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(parent,Document.MIME_TYPE_DIR))
                    }
                } catch(_:ActivityNotFoundException) {
                    if(system) message(tr(R.string.no_files_app)) else browse(true)
                } catch(_:SecurityException) {
                    if(system) message(tr(R.string.no_folder)) else browse(true)
                }
            }
            SelectionContainer {
                Text(file.storage+"  /  "+file.relative,fontSize=14.sp,lineHeight=19.sp,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton({ browse(false) },Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.FolderOpen,null)
                Spacer(Modifier.width(8.dp))
                Text(tr(R.string.show_in_folder))
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                TextButton({ copy(file.name) }) { Text(tr(R.string.copy_name)) }
                TextButton({ copy(file.relative) }) { Text(tr(R.string.copy_path)) }
                TextButton({ browse(true) }) { Text(tr(R.string.android_files)) }
            }
        } else if(checked) {
            Text(tr(R.string.file_gone),fontSize=14.sp)
            TextButton({ copy(item.name) }) { Text(tr(R.string.copy_filename)) }
        }
    }
}
