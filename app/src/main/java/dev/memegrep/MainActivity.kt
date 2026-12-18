package dev.memegrep

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.channels.Channel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.*
import java.util.Date
import java.text.SimpleDateFormat
import java.util.Locale

private val mint=Color(0xff98f5c2)
private val dim=Color(0xffadbcb9)
private val panel=Color(0xff1b2528)
private val bg=Color(0xff0c1417)
private val colors=darkColorScheme(primary=mint,onPrimary=Color(0xff053122),background=bg,
    surface=bg,surfaceVariant=panel,secondaryContainer=Color(0xff234536),onSecondaryContainer=mint)
private data class Summary(val total:Int=0,val stats:Map<String,Stat> = emptyMap(),val status:String="",
    val time:Long=0,val dbSize:Long=0,val mode:String="",val rate:Int=0,val compute:String="",val meter:String="",
    val reusable:Long=0,val revision:Long=0)

class MainActivity:ComponentActivity() {
    override fun attachBaseContext(base:Context) = super.attachBaseContext(base.localized())
    private val loader by lazy { ImageLoader.Builder(this).components {
        add(VideoFrameDecoder.Factory()); add(ImageDecoderDecoder.Factory())
    }.build() }
    private val permissions get()=when {
        Build.VERSION.SDK_INT>=34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,Manifest.permission.POST_NOTIFICATIONS)
        Build.VERSION.SDK_INT>=33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.POST_NOTIFICATIONS)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    private fun allowed()=permissions.any { (Build.VERSION.SDK_INT<33 || it!=Manifest.permission.POST_NOTIFICATIONS) && checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }
    private fun toast(message:String)=Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    private fun share(item:Item)=deliver(listOf(item),false)
    private val picking get()=intent.action==Intent.ACTION_PICK || intent.action==Intent.ACTION_GET_CONTENT
    private val multiple get()=picking && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false)
    private fun pick(item:Item)=deliver(listOf(item),true)
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        setContent { MaterialTheme(colorScheme=colors) { Home() } }
    }
    @Composable private fun Home() {
        var tab by rememberSaveable {mutableIntStateOf(0)}
        var query by rememberSaveable {mutableStateOf(intent.initialQuery())}
        val searchState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        var collecting by rememberSaveable { mutableStateOf(multiple || intent.action==SELECT_ACTION) }
        var mode by rememberSaveable {mutableStateOf(searchModes.first())}
        var granted by remember { mutableStateOf(allowed()) }
        var stats by remember {mutableStateOf(Summary())}
        var generation by remember { mutableIntStateOf(0) }
        val access=rememberLauncherForActivityResult(RequestMultiplePermissions()) {
            granted=allowed()
            if(granted) enqueue(true)
        }
        LaunchedEffect(Unit) {
            if(granted) {watch();enqueue()}
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                granted=allowed()
                val changes=Channel<Unit>(Channel.CONFLATED)
                val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
                    if(key=="changed" || key=="boost" || key=="meter" || key=="compute") changes.trySend(Unit)
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                try {
                    changes.trySend(Unit)
                    for(signal in changes) {
                        stats=withContext(Dispatchers.IO) {
                            Store(this@MainActivity).use { db ->
                                Summary(db.count(),db.stats(true),if(on("paused")) tr(R.string.pause) else str("status"),
                                    prefs.getLong("changed",0),dbFile().length()+java.io.File(dbFile().path+"-wal").length(),
                                    (if(on("boost")) tr(R.string.boost_active) else "")+(if(on("remote") || on("loopback") && on("caption")) str("route") else tr(R.string.phone)),
                                    num("rate",0),str("compute"),str("meter"),db.space().reusable,prefs.getLong("inventoryChange",0))
                            }
                        }
                        delay(650)
                    }
                } finally {
                    prefs.unregisterOnSharedPreferenceChangeListener(listener)
                    changes.close()
                }
            }
        }
        val labels=tabNames
        val icons=listOf(Icons.Rounded.Search,Icons.Rounded.DataUsage,Icons.Rounded.MonitorHeart,Icons.Rounded.Science,Icons.Rounded.Tune)
        BackHandler(tab!=0){tab=0}
        Scaffold(bottomBar={
            NavigationBar(containerColor=panel) {
                labels.forEachIndexed {i,s ->
                    NavigationBarItem(selected=tab==i,onClick={tab=i},icon={Icon(icons[i],s)},label={Text(s,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)})
                }
            }
        }) { pad ->
            Column(Modifier.padding(pad).padding(horizontal=16.dp).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(64.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(if(tab==0) "MemeGrep" else labels[tab],fontSize=26.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                    if(tab==0 && !picking && !collecting && granted)
                        IconButton({collecting=true}) {Icon(Icons.Rounded.Checklist,tr(R.string.select_many))}
                    LanguageButton()
                }
                if(!granted && tab in 0..1) {
                    Spacer(Modifier.height(42.dp))
                    Text(tr(R.string.welcome),fontSize=28.sp,lineHeight=34.sp)
                    if(!BuildConfig.BUNDLED_MODELS && enabled().isEmpty()) Hint(tr(R.string.get_started))
                    Hint(tr(if(on("remote")) R.string.access_server else R.string.access_local))
                    Button({access.launch(permissions)}) { Text(tr(R.string.open_gallery)) }
                } else when(tab) {
                    0 -> {
                        if(!collecting) {
                            if(picking) Hint(tr(R.string.pick_hint)) else SummaryBar(stats){tab=1}
                        }
                        searchState.SaveableStateProvider("search") {
                            Search(query,{query=it},mode,{mode=it},stats,generation,collecting) {
                                if(picking) finish() else collecting=false
                            }
                        }
                    }
                    1 -> Dashboard(stats){generation++}
                    2 -> PulseScreen(stats.status)
                    3 -> Settings(true,{generation++}) {access.launch(permissions)}
                    4 -> Settings(false,{generation++}) {access.launch(permissions)}
                }
            }
        }
    }
    @Composable private fun SummaryBar(s:Summary,click:()->Unit) {
        val keys=indexKeys()
        val target=if(num("sample",0)>0) minOf(s.total,num("sample",0)) else s.total
        val count=keys.sumOf { minOf(target,s.stats[it]?.count?:0) }
        val progress=count.toFloat()/maxOf(1,target*keys.size)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel)
            .clickable(onClick=click).padding(14.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(s.status.ifBlank { tr(R.string.idle) },fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                Text("  "+(100*progress).toInt()+" %",color=mint,fontWeight=FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth(),color=mint,trackColor=Color(0xff37494b))
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Search(q:String,change:(String)->Unit,mode:String,select:(String)->Unit,s:Summary,gen:Int,collecting:Boolean,leave:()->Unit) {
        var all by remember {mutableStateOf(emptyList<Item>())}
        var hits by remember {mutableStateOf(emptyList<Hit>())}
        var busy by remember {mutableStateOf(false)}
        var warning by remember {mutableStateOf("")}
        var current by remember {mutableStateOf<Item?>(null)}
        var copies by remember {mutableStateOf<Set<Long>?>(null)}
        var selection by rememberSaveable {mutableStateOf<List<String>>(emptyList())}
        var reference by rememberSaveable { mutableStateOf(intent.reference()) }
        fun toggle(item:Item) {
            selection=ArrayList(selection).apply { if(!remove(item.uri)) add(item.uri) }
        }
        fun cancelSelection() { selection=emptyList();leave() }
        BackHandler(collecting && current==null) { cancelSelection() }
        LaunchedEffect(mode,gen) {
            if(mode.startsWith("hf_") && mode !in enabled()) select(searchModes.first())
        }
        val grid=rememberLazyGridState()
        val scope=rememberCoroutineScope()
        LaunchedEffect(s.total,gen,s.revision,s.status.startsWith(tr(R.string.up_to_date))) {
            all=withContext(Dispatchers.IO) { Store(this@MainActivity).use { db ->
                val items=db.gallery()
                if(!picking) items else {
                    val type=intent.type
                    val allowed=intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filterNotNull()?.take(64).orEmpty()
                    items.filter { matchesPicker(it.mime,type,allowed) }
                }
            } }
            current?.let { if(it !in all) current=null }
        }
        var history by rememberSaveable {mutableStateOf(intent.action==HISTORY_ACTION)}
        val focusQuery=remember { FocusRequester() }
        var autofocus by rememberSaveable { mutableStateOf(intent.action==FOCUS_ACTION) }
        LaunchedEffect(Unit) {
            if(autofocus) { autofocus=false;focusQuery.requestFocus() }
        }
        var again by remember {mutableIntStateOf(0)}
        var detail by remember {mutableStateOf("")}
        val focus=androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(reference,gen) {
            val uri=reference ?: return@LaunchedEffect
            busy=true
            warning=""
            try {
                val results=withContext(Dispatchers.Default) { similarTo(uri,intent.type?.startsWith("video/")==true) }
                if(results==null) warning=tr(R.string.need_visual)
                hits=results.orEmpty()
                grid.scrollToItem(0)
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { warning=tr(R.string.search_failed) }
            finally { if(isActive) busy=false }
        }
        LaunchedEffect(q,mode,gen,all,again,s.revision,reference) {
            if(reference!=null) return@LaunchedEffect
            grid.scrollToItem(0)
            warning=""
            detail=""
            hits=emptyList()
            busy=q.isNotBlank()
            if(!busy) return@LaunchedEffect
            try {
                if(again==0) delay(400)
                val result=withContext(Dispatchers.IO) { search(q,mode) }
                hits=result.hits
                detail=buildList {
                    add(tr(R.string.found)+hits.size)
                    addAll(result.hints)
                }.joinToString("   /   ")
                grid.scrollToItem(0)
            } catch(e:CancellationException){throw e}
            catch(e:Exception){warning=tr(R.string.search_failed)}
            finally {if(isActive) busy=false}
        }
        if(history) HistoryDialog({ entry ->
            history=false
            copies=null
            change(entry.query)
            select(if(entry.mode !in searchModes && entry.mode !in enabled()) searchModes.first() else entry.mode)
            again++
        },{history=false})
        if(collecting) {
            val byUri=remember(all) { all.associateBy { it.uri } }
            val selected=remember(byUri,selection) {
                selection.mapNotNull { byUri[it] }
            }
            SelectionBar(selected,loader,picking,::toggle,::cancelSelection) { deliver(selected,picking) }
        }
        if(reference!=null) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(tr(R.string.by_image),Modifier.weight(1f),color=mint)
                IconButton({reference=null}) { Icon(Icons.Rounded.Close,tr(R.string.clear)) }
            }
        } else {
            OutlinedTextField(q,{copies=null;again=0;change(it.take(320))},placeholder={Text(tr(R.string.query))},
                leadingIcon={Icon(Icons.Rounded.Search,null)},trailingIcon={
                    Row {
                        if(q.isNotEmpty()) IconButton({copies=null;change("")}) { Icon(Icons.Rounded.Close,tr(R.string.clear)) }
                        IconButton({focus.clearFocus();history=true}) { Icon(Icons.Rounded.History,tr(R.string.search_history),tint=mint) }
                    }
                },keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={focus.clearFocus();again++}),
                singleLine=true,shape=RoundedCornerShape(18.dp),modifier=Modifier.focusRequester(focusQuery).fillMaxWidth().padding(top=12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(m in searchModes+enabled()) FilterChip(m==mode,{copies=null;select(m)},{Text(modeLabel(m))})
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(detail.isNotBlank() && copies==null) Text(detail,Modifier.horizontalScroll(rememberScrollState()).padding(bottom=7.dp),fontSize=12.sp,color=mint)
        if(warning.isNotEmpty()) Hint(warning)
        val map=remember(all){all.associateBy {it.id}}
        val visible=remember(all,hits,copies,q,reference) {
            when {copies!=null->all.filter { it.id in copies!! }; q.isBlank() && reference==null->all; else->hits.mapNotNull { map[it.id] }}
        }
        if(copies!=null) TextButton({copies=null}) {Text(tr(R.string.similar)+visible.size+"   ×")}
        if(!busy && warning.isEmpty() && visible.isEmpty()) Hint(if(s.total>0) tr(R.string.no_matches) else tr(R.string.waiting_media))
        LazyVerticalGrid(GridCells.Fixed(3),state=grid,verticalArrangement=Arrangement.spacedBy(4.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            items(visible,key={it.id}) { item ->
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(panel)
                    .combinedClickable(onClick={ if(collecting) toggle(item) else if(picking) pick(item) else current=item },onLongClick={if(picking || collecting) current=item else share(item)})) {
                    AsyncImage(Uri.parse(item.uri),item.name,loader,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                    if(collecting) {
                        val selected=item.uri in selection
                        Icon(if(selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            tr(if(selected) R.string.deselect else R.string.pick_file),
                            Modifier.align(Alignment.TopEnd).padding(5.dp).background(bg.copy(alpha=.75f),CircleShape),
                            tint=if(selected) mint else Color.White)
                    }
                    if(item.mime.startsWith("video") || item.mime=="image/gif")
                        Icon(Icons.Rounded.PlayCircle,tr(R.string.animation),Modifier.padding(5.dp),tint=Color.White)
                }
            }
        }
        current?.let { item ->
            Dialog({current=null},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                var texts by remember {mutableStateOf(emptyMap<String,String>())}
                LaunchedEffect(item) {texts=withContext(Dispatchers.IO){Store(this@MainActivity).use {it.texts(item.id)}}}
                Column(Modifier.fillMaxSize().background(bg).padding(16.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(item.name,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        IconButton({current=null}) {Icon(Icons.Rounded.Close,tr(R.string.close))}
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val mediaSize=Modifier.fillMaxWidth().height((maxHeight*.62f).coerceAtLeast(200.dp))
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            if(item.mime.startsWith("video/")) Video(Uri.parse(item.uri),mediaSize)
                            else AsyncImage(Uri.parse(item.uri),item.name,loader,mediaSize)
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                Button({share(item)}) {Text(tr(R.string.share))}
                                TextButton({
                                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(contentResolver,item.name,Uri.parse(item.uri)))
                                    toast(tr(R.string.copied))
                                }){Text(tr(R.string.copy))}
                                if(!picking) TouchButton(item)
                                TextButton({
                                    scope.launch {
                                        copies=withContext(Dispatchers.IO) { Store(this@MainActivity).use {it.copies(item.id)} }
                                        current=null
                                        grid.scrollToItem(0)
                                    }
                                }){Text(tr(R.string.duplicates))}
                            }
                            if(collecting) Button({toggle(item);current=null},Modifier.fillMaxWidth()) {
                                Text(tr(if(item.uri in selection) R.string.deselect else R.string.pick_file))
                            }
                            else if(picking) Button({pick(item)},Modifier.fillMaxWidth()) { Text(tr(R.string.pick_file)) }
                            FileActions(item)
                            if(enabled().any { it in readers }) OutlinedButton({
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        Store(this@MainActivity).use { it.retryText(item.id,enabled()) }
                                    }
                                    enqueue(true)
                                    toast(if(on("paused")) tr(R.string.ocr_paused) else tr(R.string.ocr_first))
                                    current=null
                                }
                            },Modifier.fillMaxWidth()) {Text(tr(R.string.retry_ocr))}
                            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                hits.find { it.id==item.id }?.let { Hint(tr(R.string.matched)+it.evidence.joinToString { k -> modeLabel(k) }) }
                                texts.filterKeys { it !in visual && it!="name" }.forEach { (k,v) ->
                                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel).padding(14.dp)) {
                                        Text(titles[k]?:k,color=mint,fontWeight=FontWeight.Bold)
                                        androidx.compose.foundation.text.selection.SelectionContainer {Text(v.ifBlank {tr(R.string.no_text)})}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Dashboard(s:Summary,refresh:()->Unit) {
        val scope=rememberCoroutineScope()
        var cleaning by remember { mutableStateOf(false) }
        var outcome by remember { mutableStateOf("") }
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            SummaryBar(s){}
            val done=indexKeys().minOfOrNull {s.stats[it]?.count?:0}?:0
            val target=num("sample",0).let {if(it>0) minOf(it,s.total) else s.total}
            val estimate=if(s.rate>0 && target>done && !on("paused")) tr(R.string.time_left,(target-done)/s.rate+1) else ""
            Text(tr(R.string.db_size,s.total,s.dbSize/1048576.0))
            Hint(tr(R.string.rate,s.mode,s.rate,estimate)+"\n"+tr(R.string.updated)+if(s.time==0L) "—" else SimpleDateFormat("HH:mm:ss",Locale.ROOT).format(Date(s.time)))
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Button({
                    val stop=!on("paused")
                    prefs.edit().putBoolean("paused",stop).apply()
                    if(stop) stopIndexing()
                    else enqueue(true)
                    refresh()
                }) {Text(if(on("paused")) tr(R.string.resume) else tr(R.string.pause))}
                OutlinedButton({prefs.edit().putBoolean("paused",false).apply();enqueue(true);refresh()}) {Text(tr(R.string.scan_now))}
            }
            OutlinedButton({
                prefs.edit().putBoolean("paused",false).apply()
                enqueue(restart=true,foreground=true)
                refresh()
            },Modifier.fillMaxWidth()) {Text(tr(R.string.boost))}
            Hint(tr(R.string.boost_hint))
            Section(tr(R.string.storage))
            Hint(tr(R.string.reusable).format(s.reusable/1048576.0)+
                if(on("compactPending")) tr(R.string.deferred) else "")
            Hint(tr(R.string.compact_hint))
            OutlinedButton({
                cleaning=true
                outcome=""
                scope.launch {
                    try { outcome=cleanDatabase();refresh() }
                    catch(e:CancellationException) { throw e }
                    catch(e:Exception) { outcome=tr(R.string.cleanup_failed) }
                    finally { cleaning=false }
                }
            },enabled=!cleaning) { Text(if(cleaning) tr(R.string.checking_db) else tr(R.string.compact)) }
            if(outcome.isNotEmpty()) Text(outcome,color=mint)
            if(s.meter.isNotBlank()) {
                Section(tr(R.string.last_session))
                Text(s.meter,lineHeight=23.sp)
                Hint(tr(R.string.meter_hint))
            }
            Section(tr(R.string.last_plan))
            Text(deviceName(),fontWeight=FontWeight.SemiBold)
            BenchSection(s.compute)
            Section(tr(R.string.by_model))
            for(k in indexKeys()) {
                val v=s.stats[k]?:Stat(0,0,0)
                Text(modeLabel(k),fontWeight=FontWeight.SemiBold)
                LinearProgressIndicator(progress={minOf(1f,v.count.toFloat()/maxOf(1,target))},modifier=Modifier.fillMaxWidth())
                Text(tr(R.string.model_count,v.count,target,v.failed),color=dim,fontSize=14.sp)
            }
            if(s.stats.values.any { it.failed>0 }) TextButton({
                scope.launch {withContext(Dispatchers.IO){Store(this@MainActivity).use {it.reset("errors")}};enqueue(true)}
            }) {Text(tr(R.string.retry_errors))}
            Spacer(Modifier.height(22.dp))
        }
    }
    @Composable private fun Hint(s:String) {Text(s,Modifier.padding(vertical=7.dp),color=dim,fontSize=14.sp,lineHeight=20.sp)}
    @Composable private fun Section(s:String) {Text(s,Modifier.padding(top=14.dp,bottom=6.dp),fontWeight=FontWeight.Bold,color=mint,fontSize=18.sp)}
    @Composable private fun Toggle(label:String,k:String) {
        var value by remember(k) {mutableStateOf(on(k))}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(label,Modifier.weight(1f))
            Switch(value,{value=it;prefs.edit().putBoolean(k,it).apply()})
        }
    }
    @Composable private fun Choice(label:String,k:String,default:Int,options:List<Int>) {
        var value by remember(k) {mutableIntStateOf(num(k,default))}
        Text(label,Modifier.padding(top=8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(x in options) FilterChip(value==x,{value=x;prefs.edit().putInt(k,x).apply()},
                {Text(if(x==0 && k=="sample") tr(R.string.all_files) else x.toString())})
        }
    }
    @Composable private fun Field(label:String,k:String) {
        var value by remember(k) {mutableStateOf(str(k))}
        OutlinedTextField(value,{value=it;prefs.edit().putString(k,it.trim()).apply()},label={Text(label)},singleLine=true,
            visualTransformation=if(k=="key") PasswordVisualTransformation() else VisualTransformation.None,
            modifier=Modifier.fillMaxWidth().padding(vertical=4.dp))
    }
    @Composable private fun ColumnScope.Settings(models:Boolean,refresh:()->Unit,request:()->Unit) {
        val scope=rememberCoroutineScope()
        var message by remember {mutableStateOf("")}
        var installing by remember {mutableStateOf("")}
        var custom by remember {mutableStateOf(CustomCatalog.entries)}
        fun updateCustom(status:String) {
            custom=CustomCatalog.entries
            message=status
            refresh()
        }
        var pack by remember {mutableStateOf("")}
        var download by remember {mutableStateOf("")}
        var confirm by remember {mutableStateOf("")}
        var folders by remember {mutableStateOf(extraFolders())}
        val addFolder=rememberLauncherForActivityResult(OpenDocumentTree()) { uri->
            if(uri!=null) try {
                setFolder(uri,true)
                folders=extraFolders()
            } catch(e:Exception) {message=tr(R.string.folder_failed)}
        }
        fun install(id:String,uri:Uri?) {
            installing=id
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        Packs.install(this@MainActivity,id,uri,download=uri==null) { bytes ->
                            if(bytes%1048576<131072) message=tr(R.string.downloading,bytes/1048576)
                        }
                    }
                    if(id in extraReaders) prefs.edit().putBoolean(id,true).apply()
                    message=tr(R.string.pack_ready)
                } catch(e:Exception) {message=tr(R.string.install_failed)}
                finally {installing=""}
            }
        }
        val open=rememberLauncherForActivityResult(OpenDocument()) { uri->if(uri!=null) install(pack,uri) }
        key(models) {
            Column(Modifier.verticalScroll(rememberScrollState()).weight(1f)) {
                if(models) {
                    CustomImportButton(installing.isEmpty(),::updateCustom)
                    for((k,model) in custom) key(k) {
                        Toggle(model.label,k)
                        CustomModelDetails(model,::updateCustom)
                        Choice(tr(R.string.weight),"w"+k,100,listOf(0,50,100,125,175,250))
                        if(model.shared.isEmpty()) TextButton({confirm=k}) {Text(tr(R.string.reindex_one))}
                        HorizontalDivider(Modifier.padding(vertical=10.dp))
                    }
                    if(!BuildConfig.BUNDLED_MODELS) Hint(tr(R.string.download_hint))
                    Hint(tr(R.string.weight_hint))
                    Choice(tr(R.string.sample),"sample",0,listOf(100,200,500,0))
                    Toggle(tr(R.string.fuzzy),"fuzzy")
                    Toggle(tr(R.string.outline),"outline")
                    Hint(tr(R.string.outline_hint))
                    Toggle(tr(R.string.expand),"expand")
                    Hint(tr(R.string.expand_hint))
                    Hint(tr(R.string.reader_hint))
                    for((k,label) in stockTitles) key(k) {
                        HorizontalDivider(Modifier.padding(vertical=10.dp))
                        if(ready(k)) {
                            Toggle(label,k)
                            if(k=="caption") Hint(tr(R.string.caption_hint))
                            Choice(tr(R.string.weight),"w"+k,if(k in visual) 100 else 125,listOf(0,50,100,125,175,250))
                            TextButton({confirm=k}) {Text(tr(R.string.reindex_one))}
                        } else if(k!="cyrillic") {
                            val id=packId(k)
                            Section(if(id=="ocr") tr(R.string.ocr_bundle) else label)
                            Hint(when(id) {
                                in extraReaders -> tr(R.string.reader_info,when(id) {
                                    "cjk" -> 16
                                    "korean" -> 13
                                    else -> 8
                                })
                                "clip" -> tr(R.string.clip_info)
                                "ocr" -> tr(R.string.ocr_info)
                                else -> tr(R.string.siglip_info)
                            })
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                Button({if(BuildConfig.FDROID) download=id else install(id,null)},enabled=installing.isEmpty()) {Text(tr(R.string.download))}
                                TextButton({pack=id;open.launch(arrayOf("application/zip","application/octet-stream"))},enabled=installing.isEmpty()) {Text(tr(R.string.zip_import))}
                            }
                        }
                    }
                    Choice(tr(R.string.name_weight),"wname",35,listOf(0,35,75,100))
                } else {
                    FeedbackButton()
                    Section(tr(R.string.local_index))
                    SpeedCards(this@MainActivity)
                    Section(tr(R.string.workload))
                    Choice(tr(R.string.threads),"threads",2,listOf(1,2,4,6))
                    Choice(tr(R.string.parallel),"parallel",1,listOf(1,2,3))
                    Choice(tr(R.string.batch),"batch",4,listOf(1,2,4,8))
                    Choice(tr(R.string.batch_pause),"delay",100,listOf(0,100,500,2000))
                    Choice(tr(R.string.frames),"frames",3,listOf(1,2,3))
                    Choice(tr(R.string.long_side),"resolution",640,listOf(480,640,960,1280))
                    Section(tr(R.string.constraints))
                    Toggle(tr(R.string.economy),"economy")
                    Hint(tr(R.string.economy_hint))
                    Toggle(tr(R.string.charging_only),"charging")
                    Toggle(tr(R.string.screen_off),"screen")
                    Toggle(tr(R.string.notifications),"notify")
                    Choice(tr(R.string.min_battery),"minBattery",15,listOf(5,15,25,40,60))
                    Choice(tr(R.string.thermal_limit),"heat",3,listOf(1,2,3))
                    Section(tr(R.string.search))
                    Toggle(tr(R.string.history),"history")
                    Hint(tr(R.string.history_hint))
                    Section(tr(R.string.gallery))
                    Field(tr(R.string.path_contains),"include")
                    Field(tr(R.string.path_excludes),"exclude")
                    Hint(tr(R.string.exclude_hint))
                    Section(tr(R.string.hidden))
                    Hint(tr(R.string.hidden_hint))
                    for(raw in folders) Row(verticalAlignment=Alignment.CenterVertically) {
                        val uri=Uri.parse(raw)
                        Text(android.provider.DocumentsContract.getTreeDocumentId(uri),Modifier.weight(1f))
                        IconButton({setFolder(uri,false);folders=extraFolders()}) { Icon(Icons.Rounded.Close,tr(R.string.remove_folder)) }
                    }
                    OutlinedButton({addFolder.launch(null)}) {Text(tr(R.string.add_folder))}
                    if(folders.isNotEmpty()) Hint(tr(R.string.extra_count)+num("extraCount",0))
                    TextButton(request) {Text(tr(R.string.access))}
                    Section(tr(R.string.vlm))
                    Hint(tr(R.string.vlm_hint))
                    Toggle(tr(R.string.loopback),"loopback")
                    Field(tr(R.string.vlm_name),"vlmName")
                    Field(tr(R.string.vlm_port),"localPort")
                    Section(tr(R.string.server))
                    Hint(tr(R.string.server_hint))
                    Toggle(tr(R.string.remote),"remote")
                    Toggle(tr(R.string.server_only),"serverOnly")
                    Field(tr(R.string.local_ip),"ip")
                    Field(tr(R.string.pin),"pin")
                    Field(tr(R.string.server_key),"key")
                    OutlinedButton({
                        scope.launch {
                            message=withContext(Dispatchers.IO) {runCatching { Remote(this@MainActivity).status().let { tr(R.string.connected) } }.getOrElse {tr(R.string.connection_failed)}}
                        }
                    }) {Text(tr(R.string.connect))}
                }
                Spacer(Modifier.height(15.dp))
            }
        }
        if(message.isNotEmpty()) Hint(message.take(180))
        Button({ refresh(); if(grantedForWork()) enqueue(true);toast(tr(R.string.saved)) },Modifier.fillMaxWidth(),enabled=installing.isEmpty()) {Text(tr(R.string.apply_settings))}
        if(download.isNotEmpty()) AlertDialog(onDismissRequest={download=""},
            title={Text(if(download=="ocr") tr(R.string.ocr_bundle) else modeLabel(download))},
            text={Text(tr(R.string.external_models))},
            confirmButton={TextButton({val id=download;download="";install(id,null)}) {Text(tr(R.string.download))}},
            dismissButton={TextButton({download=""}) {Text(tr(R.string.cancel))}})
        if(confirm.isNotEmpty()) AlertDialog(onDismissRequest={confirm=""},title={Text(tr(R.string.reset))},
            text={Text(tr(R.string.reset_confirm,modeLabel(confirm)))},
            confirmButton={TextButton({
                val id=confirm
                confirm=""
                scope.launch {withContext(Dispatchers.IO){Store(this@MainActivity).use {it.reset(id)}};enqueue(true)}
            }){Text(tr(R.string.rebuild))}},dismissButton={TextButton({confirm=""}){Text(tr(R.string.cancel))}})
    }
    private fun grantedForWork()=allowed() && !on("paused")
}
