package dev.memegrep

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.File

internal data class FileStamp(val time:Long,val size:Long,val inode:Long)
internal fun mayRestore(previous:FileStamp,current:FileStamp)=previous==current
private data class Change(val before:FileStamp,val after:FileStamp)

// Only the descriptor granted for this MediaStore item is writable. No pixel,
// container or EXIF changes. Never use a truncating mode, even for video.
private fun Context.changeTime(item:Item,undo:Change?):Change {
    val uri=Uri.parse(item.uri)
    require(uri.authority==MediaStore.AUTHORITY && uri.scheme=="content")
    val path=contentResolver.query(uri,arrayOf("_data","_display_name"),null,null,null)?.use {
        check(it.moveToFirst() && it.getString(1)==item.name)
        it.getString(0)
    }
    val result=checkNotNull(contentResolver.openFileDescriptor(uri,"rw")).use { fd ->
        // The descriptor stays open for the entire operation, including verification.
        val file=File("/proc/self/fd/${fd.fd}")
        fun stamp():FileStamp {
            val st=Os.fstat(fd.fileDescriptor)
            check(OsConstants.S_ISREG(st.st_mode))
            return FileStamp(file.lastModified().also { check(it>0) },st.st_size,st.st_ino)
        }
        val before=stamp()
        check(undo==null || mayRestore(undo.after,before))
        val target=undo?.before?.time ?: System.currentTimeMillis()
        check(file.setLastModified(target))
        val after=stamp()
        check(after.time/1000==target/1000 && before.size==after.size)
        Change(before,after)
    }
    // DATE_MODIFIED is computed by MediaProvider. Ask it to refresh one file.
    if(path!=null && path.startsWith("/") && File(path).name==item.name) {
        val app=applicationContext
        runCatching {
            MediaScannerConnection.scanFile(app,arrayOf(path),null) { _,scanned ->
                if(scanned!=null) runCatching {
                    app.contentResolver.query(uri,arrayOf("date_modified","_size"),null,null,null)?.use {
                        if(it.moveToFirst() && it.getLong(0)==result.after.time/1000 && it.getLong(1)==result.after.size) {
                            Store(app).use { db -> db.retime(item,result.before.time/1000,result.after.time/1000,result.after.size) }
                            val now=System.currentTimeMillis()
                            app.prefs.edit().putLong("inventoryChange",now).putLong("changed",now).apply()
                        }
                    }
                }
            }
        }
    }
    return result
}

@Composable internal fun TouchButton(item:Item) {
    val uri=remember(item.uri) { Uri.parse(item.uri) }
    if(uri.authority!=MediaStore.AUTHORITY) return
    val ctx=LocalContext.current
    var explain by remember(item.uri) { mutableStateOf(false) }
    var busy by remember(item.uri) { mutableStateOf(false) }
    var undo by remember(item.uri) { mutableStateOf<Change?>(null) }
    var attempt by remember(item.uri) { mutableIntStateOf(0) }
    fun toast(id:Int)=Toast.makeText(ctx,tr(id),Toast.LENGTH_LONG).show()
    val grant=rememberLauncherForActivityResult(StartIntentSenderForResult()) {
        if(it.resultCode==Activity.RESULT_OK) attempt=2
        else { busy=false; toast(R.string.touch_denied) }
    }
    fun start() { busy=true;attempt=1 }
    LaunchedEffect(attempt) {
        if(attempt==0) return@LaunchedEffect
        val retry=attempt==2
        var request:IntentSender?=null
        try {
            val change=withContext(Dispatchers.IO) { ctx.changeTime(item,undo) }
            toast(if(undo==null) R.string.touch_ok else R.string.touch_restored)
            undo=if(undo==null) change else null
        } catch(e:CancellationException) {
            throw e
        } catch(e:SecurityException) {
            request=if(retry) null else runCatching {
                when {
                    Build.VERSION.SDK_INT>=30 -> MediaStore.createWriteRequest(ctx.contentResolver,listOf(uri)).intentSender
                    e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                    else -> null
                }
            }.getOrNull()
            if(request==null) toast(R.string.touch_failed)
        } catch(_:Exception) { toast(R.string.touch_failed) }
        attempt=0
        val sender=request
        if(sender==null) busy=false
        else try { grant.launch(IntentSenderRequest.Builder(sender).build()) }
        catch(_:Exception) { busy=false;toast(R.string.touch_failed) }
    }
    TextButton({ if(ctx.on("touchExplained") || undo!=null) start() else explain=true },enabled=!busy) {
        Text(tr(if(undo==null) R.string.touch_recent else R.string.undo_touch))
    }
    if(explain) AlertDialog(onDismissRequest={explain=false},
        title={Text(tr(R.string.touch_recent))},text={Text(tr(R.string.touch_hint))},
        confirmButton={TextButton({
            explain=false
            ctx.prefs.edit().putBoolean("touchExplained",true).apply()
            start()
        }) {Text(tr(R.string.touch_change))}},
        dismissButton={TextButton({explain=false}) {Text(tr(R.string.cancel))}})
}
