package dev.memegrep

import android.app.Activity
import android.content.*
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlin.math.max

internal const val SELECT_ACTION="dev.memegrep.SELECT"
internal const val HISTORY_ACTION="dev.memegrep.HISTORY"
internal const val FOCUS_ACTION="dev.memegrep.SEARCH"

internal fun Intent.initialQuery():String {
    val key=when(action) {
        Intent.ACTION_SEND -> if(type=="text/plain") Intent.EXTRA_TEXT else return ""
        Intent.ACTION_PROCESS_TEXT -> Intent.EXTRA_PROCESS_TEXT
        Intent.ACTION_PICK,Intent.ACTION_GET_CONTENT,Intent.ACTION_SEARCH -> "query"
        else -> return ""
    }
    return getCharSequenceExtra(key)?.take(320)?.toString()?.trim().orEmpty()
}

@Suppress("DEPRECATION")
internal fun Intent.reference():Uri? {
    if(action!=Intent.ACTION_SEND || !matchesPicker(type.orEmpty(),null,emptyList())) return null
    val stream=getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri
    return (stream ?: clipData?.takeIf { it.itemCount==1 }?.getItemAt(0)?.uri)
        ?.takeIf { it.scheme==ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrEmpty() }
}

internal fun Context.referenceFrame(uri:Uri,video:Boolean):Bitmap {
    require(uri.scheme=="content")
    if(!video) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { d,info,_ ->
        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val scale=minOf(1f,1024f/max(info.size.width,info.size.height))
        d.setTargetSize(max(1,(info.size.width*scale).toInt()),max(1,(info.size.height*scale).toInt()))
    }
    val retriever=MediaMetadataRetriever()
    return try {
        checkNotNull(contentResolver.openFileDescriptor(uri,"r")).use { retriever.setDataSource(it.fileDescriptor) }
        val ms=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        checkNotNull(retriever.getScaledFrameAtTime(ms*500,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,1024,1024))
    } finally { retriever.release() }
}

internal fun commonType(types:List<String>):String {
    require(types.isNotEmpty())
    val first=types.first()
    return when {
        types.all { it==first } -> first
        types.all { it.substringBefore('/')==first.substringBefore('/') } -> first.substringBefore('/')+"/*"
        else -> "*/*"
    }
}

// Build a fresh result, never forward an incoming Intent, ClipData or flags.
internal fun Activity.deliver(files:List<Item>,returnToCaller:Boolean) {
    if(files.isEmpty()) return
    val uris=ArrayList(files.map { Uri.parse(it.uri) })
    require(uris.all { it.scheme=="content" })
    val types=files.map { it.mime }.distinct()
    val clips=ClipData("MemeGrep",types.toTypedArray(),ClipData.Item(uris.first()))
    for(i in 1 until uris.size) clips.addItem(ClipData.Item(uris[i]))
    val out=Intent().apply {
        type=commonType(types)
        clipData=clips
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if(returnToCaller) {
        if(uris.size==1) out.setDataAndType(uris.first(),types.first())
        setResult(Activity.RESULT_OK,out)
        finish()
    } else {
        if(uris.size==1) out.setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,uris.first())
        else out.setAction(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
        try { startActivity(Intent.createChooser(out,tr(R.string.share))) }
        catch(_:ActivityNotFoundException) { Toast.makeText(this,tr(R.string.no_receiver),Toast.LENGTH_LONG).show() }
    }
}

@Composable internal fun SelectionBar(
    selected:List<Item>,loader:ImageLoader,picking:Boolean,remove:(Item)->Unit,cancel:()->Unit,done:()->Unit
) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        IconButton(cancel) { Icon(Icons.Rounded.Close,tr(R.string.cancel)) }
        Text(tr(R.string.selected_count,selected.size),Modifier.weight(1f))
        Button(done,enabled=selected.isNotEmpty()) {Text(tr(if(picking) R.string.give_access else R.string.share))}
    }
    if(selected.isEmpty()) Text(tr(R.string.multi_hint),style=MaterialTheme.typography.bodySmall)
    else LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        items(selected,key={it.uri}) { item ->
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).clickable { remove(item) }) {
                AsyncImage(Uri.parse(item.uri),item.name,loader,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                Icon(Icons.Rounded.Close,tr(R.string.deselect),Modifier.align(Alignment.TopEnd)
                    .background(Color.Black.copy(alpha=.75f)).size(18.dp),tint=Color.White)
            }
        }
    }
}
