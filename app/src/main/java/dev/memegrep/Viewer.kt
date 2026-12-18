package dev.memegrep

import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*

@Composable
fun Video(uri:Uri,modifier:Modifier) {
    val ctx=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val player=remember(uri) { ExoPlayer.Builder(ctx).build() }
    var error by remember(uri) { mutableStateOf(false) }
    DisposableEffect(player,lifecycle) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_PAUSE) player.pause() }
        lifecycle.addObserver(observer)
        player.addListener(object:Player.Listener {
            override fun onPlayerError(e:PlaybackException) {error=true}
        })
        player.setMediaItem(MediaItem.fromUri(uri))
        player.repeatMode=Player.REPEAT_MODE_ONE
        player.prepare()
        player.playWhenReady=true
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    if(error) Box(modifier,contentAlignment=Alignment.Center) { Text(tr(R.string.video_error)) }
    else AndroidView(factory={ PlayerView(it).also { view -> view.player=player } },modifier=modifier)
}

@Composable
fun HistoryDialog(onSelect:(Recent)->Unit,close:()->Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Recent>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    suspend fun load() {
        rows=withContext(Dispatchers.IO) { Store(ctx).use { it.history() } }
    }
    fun erase(query:String?) {
        scope.launch {
            withContext(Dispatchers.IO) { Store(ctx).use { it.forget(query) } }
            load()
        }
    }
    LaunchedEffect(Unit) {load()}
    AlertDialog(onDismissRequest=close,title={Text(if(confirm) tr(R.string.delete_history) else tr(R.string.recents))},
        text={
            if(confirm) Text(tr(R.string.delete_confirm))
            else Column {
                if(!ctx.on("history")) Text(tr(R.string.history_off))
                if(rows?.isEmpty()==true) Text(tr(R.string.history_empty))
                LazyColumn(Modifier.heightIn(max=400.dp)) {
                    items(rows.orEmpty(),key={it.query}) { entry ->
                        Row(Modifier.fillMaxWidth().clickable {onSelect(entry)}.padding(vertical=6.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.query,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                                Text(modeLabel(entry.mode),color=MaterialTheme.colorScheme.primary,fontSize=12.sp)
                            }
                            IconButton({erase(entry.query)}) {Icon(Icons.Rounded.Close,tr(R.string.delete_query))}
                        }
                    }
                }
            }
        },dismissButton={
            if(!rows.isNullOrEmpty()) TextButton({ if(confirm) {erase(null);confirm=false} else confirm=true }) {
                Text(if(confirm) tr(R.string.delete_all) else tr(R.string.clear))
            }
        },confirmButton={TextButton({if(confirm) confirm=false else close()}) {Text(if(confirm) tr(R.string.cancel) else tr(R.string.close))}})
}
