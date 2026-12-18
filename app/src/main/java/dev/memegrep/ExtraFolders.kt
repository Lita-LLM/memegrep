package dev.memegrep

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val external="com.android.externalstorage.documents"

fun Context.extraFolders()=prefs.getStringSet("trees",emptySet()).orEmpty().toList().sorted()

fun Context.setFolder(uri:Uri,add:Boolean) {
    require(uri.authority==external) { tr(R.string.select_local) }
    val saved=extraFolders().toMutableSet()
    if(add) {
        contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        saved.add(uri.toString())
    } else {
        saved.remove(uri.toString())
        runCatching { contentResolver.releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
    prefs.edit().putStringSet("trees",saved).apply()
}

// ExternalStorageProvider IDs use primary:Pictures/foo or <volume UUID>:path.
// Prefer the MediaStore row to retain its existing feature index.
internal fun mediaPath(volume:String,relative:String,name:String):String {
    val id=if(volume=="external_primary") "primary" else volume.lowercase()
    return "$id:"+relative.trim('/').let { if(it.isEmpty()) "" else "$it/" }+name
}

private val transientMedia=Regex("""^\.(?:trashed|pending)-\d+-""",RegexOption.IGNORE_CASE)
internal fun supportedMedia(name:String,mime:String)=!name.equals(".nomedia",true) &&
    !transientMedia.containsMatchIn(name) && (mime.startsWith("image/") || mime.startsWith("video/"))

internal fun Context.includes(path:String):Boolean {
    val exclude=str("exclude").trim()
    return path.contains(str("include").trim(),true) && (exclude.isEmpty() || !path.contains(exclude,true))
}

internal suspend fun Context.fromFolders(known:MutableSet<String>):List<Item> {
    val files=mutableListOf<Item>()
    val cols=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_SIZE)
    for(raw in extraFolders()) {
        val root=Uri.parse(raw)
        val id=DocumentsContract.getTreeDocumentId(root)
        val queue=ArrayDeque(listOf(id))
        val seen=hashSetOf<String>()
        while(queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val dir=queue.removeFirst()
            if(!seen.add(dir)) continue
            val children=DocumentsContract.buildChildDocumentsUriUsingTree(root,dir)
            contentResolver.query(children,cols,null,null,null)?.use { cursor ->
                while(cursor.moveToNext()) {
                    val doc=cursor.getString(0)
                    val name=cursor.getString(1).orEmpty()
                    val mime=cursor.getString(2).orEmpty()
                    if(mime==Document.MIME_TYPE_DIR) { queue.addLast(doc); continue }
                    if(!supportedMedia(name,mime)) continue
                    val relative=doc.substringAfter(':').substringBeforeLast('/',"")
                    if(!includes("$relative/") || !known.add(mediaPath(doc.substringBefore(':'),relative,name))) continue
                    val modified=cursor.getLong(3)/1000
                    val uri=DocumentsContract.buildDocumentUriUsingTree(root,doc)
                    files+=Item(0,uri.toString(),name,mime,"$modified/"+cursor.getLong(4)+"/"+name,modified)
                }
            } ?: error(tr(R.string.folder_denied,id))
        }
    }
    return files
}
