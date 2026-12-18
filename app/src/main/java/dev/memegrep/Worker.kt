package dev.memegrep

import android.Manifest
import android.os.SystemClock
import android.content.pm.PackageManager
import android.app.*
import android.content.*
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import androidx.work.*
import kotlinx.coroutines.*
import java.io.*
import java.util.concurrent.TimeUnit
import kotlin.math.*

val collections=listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
private fun Context.canReadMedia():Boolean {
    fun granted(p:String)=checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED
    return if(Build.VERSION.SDK_INT<33) granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        else granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) ||
            (Build.VERSION.SDK_INT>=34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
}

suspend fun Context.inventory():List<Item> = buildList {
    check(canReadMedia()) { tr(R.string.access_denied) }
    val known=hashSetOf<String>()
    val extra=extraFolders().isNotEmpty()
    val cols=arrayOf("_id","_display_name","mime_type","date_modified","_size","volume_name","relative_path")
    val filter="is_pending=0 AND _size>0"+if(Build.VERSION.SDK_INT>=30) " AND is_trashed=0" else ""
    for((index,table) in collections.withIndex()) {
        contentResolver.query(table,cols,filter,null,null)?.use { cursor ->
            while(cursor.moveToNext()) {
                val path=cursor.getString(6).orEmpty()
                if(!includes(path)) continue
                val volume=cursor.getString(5)
                val base=if(index==0) MediaStore.Images.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
                val name=cursor.getString(1).orEmpty()
                if(extra) known.add(mediaPath(volume,path,name))
                val modified=cursor.getLong(3)
                val stamp="$modified/"+cursor.getLong(4)+"/"+name
                add(Item(0,ContentUris.withAppendedId(base,cursor.getLong(0)).toString(),name,
                    cursor.getString(2).orEmpty(),stamp,modified))
            }
        } ?: error(tr(R.string.mediastore_failed))
    }
    if(extra) {
        val items=fromFolders(known)
        prefs.edit().putInt("extraCount",items.size).apply()
        addAll(items)
    }
    currentCoroutineContext().ensureActive()
    check(canReadMedia()) { tr(R.string.revoked) }
}

@Suppress("DEPRECATION")
suspend fun Context.frames(item:Item,accept:suspend (Bitmap)->Unit) {
    val uri=Uri.parse(item.uri)
    val fractions=when(num("frames",3)) {1->listOf(.5); 2->listOf(.1,.9); else->listOf(.08,.5,.92)}
    suspend fun consume(bitmap:Bitmap) {
        try { accept(bitmap) } finally { bitmap.recycle() }
    }
    if(item.mime.startsWith("video")) {
        val retriever=MediaMetadataRetriever()
        try {
            retriever.setDataSource(this,uri)
            val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0
            var decoded=false
            for(t in fractions) {
                val frame=retriever.getScaledFrameAtTime((duration*1000*t).toLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST,1280,1280)?:continue
                consume(frame)
                decoded=true
            }
            check(decoded) { tr(R.string.video_read) }
        } finally {retriever.release()}
        return
    }
    if(item.mime=="image/gif") {
        val movie=contentResolver.openInputStream(uri)?.use { Movie.decodeStream(it) }
        if(movie!=null && movie.duration()>0) {
            val scale=min(1f,1280f/max(movie.width(),movie.height()))
            for(t in fractions) {
                val b=Bitmap.createBitmap(max(1,(movie.width()*scale).toInt()),max(1,(movie.height()*scale).toInt()),Bitmap.Config.ARGB_8888)
                movie.setTime((t*movie.duration()).toInt())
                movie.draw(Canvas(b).apply {scale(scale,scale)},0f,0f)
                consume(b)
            }
            return
        }
    }
    consume(ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { d,info,_ ->
        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val scale=min(1f,1440f/max(info.size.width,info.size.height))
        d.setTargetSize(max(1,(info.size.width*scale).toInt()),max(1,(info.size.height*scale).toInt()))
    })
}

private fun Context.indexNotice(message:String,done:Int=0,total:Int=0):Notification {
    val nm=getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("index",tr(R.string.indexing),NotificationManager.IMPORTANCE_LOW))
    val intent=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
    return Notification.Builder(this,"index").setContentTitle("MemeGrep")
        .setContentText(message).setContentIntent(intent).setSmallIcon(android.R.drawable.stat_notify_sync)
        .setProgress(total,done,false).setOnlyAlertOnce(true).setAutoCancel(true).build()
}

fun Context.report(message:String,done:Int=0,total:Int=0) {
    prefs.edit().putString("status",message).putLong("changed",System.currentTimeMillis()).apply()
    val nm=getSystemService(NotificationManager::class.java)
    if(on("boost")) nm.notify(72,indexNotice(message,done,total))
    else if(on("notify") && nm.areNotificationsEnabled()) nm.notify(71,indexNotice(message,done,total))
    else nm.cancel(71)
}

fun Context.waiting():String? {
    val power=getSystemService(PowerManager::class.java)
    val battery=getSystemService(BatteryManager::class.java)
    return when {
        on("paused")->tr(R.string.pause)
        on("economy") && power.isPowerSaveMode && !battery.isCharging->tr(R.string.battery_saver)
        power.currentThermalStatus>=num("heat",3)->tr(R.string.cooling)+power.currentThermalStatus
        on("charging") && !battery.isCharging->tr(R.string.need_power)
        on("screen") && power.isInteractive->tr(R.string.need_lock)
        !battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0 until num("minBattery",15)->tr(R.string.low_charge)
        else->null
    }
}

fun Context.enqueue(restart:Boolean=false,foreground:Boolean=false,after:Long=0) {
    if(on("paused")) return
    val wm=WorkManager.getInstance(this)
    if(restart) {
        prefs.edit().remove("completeStamp").apply()
        watch()
        report(waiting()?:tr(R.string.scheduled))
    }
    val request=OneTimeWorkRequestBuilder<Indexer>()
        .setInputData(workDataOf("foreground" to foreground,"manual" to restart))
        .setConstraints(Constraints.Builder()
            .setRequiresCharging(on("charging"))
            .setRequiresBatteryNotLow(on("economy") && !restart)
            .setRequiresStorageNotLow(true).build())
        .setInitialDelay(after,TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build()
    wm.enqueueUniqueWork("index",when {
        restart->ExistingWorkPolicy.REPLACE
        after>0->ExistingWorkPolicy.APPEND_OR_REPLACE
        else->ExistingWorkPolicy.KEEP
    },request)
}
private fun Context.listen(rearm:Boolean) {
    val constraints=Constraints.Builder().apply {
        collections.forEach { addContentUriTrigger(it,true) }
        setTriggerContentUpdateDelay(30,TimeUnit.SECONDS)
        setTriggerContentMaxDelay(3,TimeUnit.MINUTES)
        setRequiresBatteryNotLow(on("economy"))
        setRequiresCharging(on("charging"))
    }.build()
    WorkManager.getInstance(this).enqueueUniqueWork("media",
        if(rearm) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<Changes>().setInputData(workDataOf("listen" to true))
            .setConstraints(constraints).build())
}

fun Context.watch() {
    if(on("paused")) return
    listen(false)
    val hours=if(extraFolders().isEmpty()) 6L else 3L
    val constraints=Constraints.Builder().setRequiresBatteryNotLow(on("economy"))
        .setRequiresCharging(on("charging")).build()
    WorkManager.getInstance(this).enqueueUniquePeriodicWork("refresh",ExistingPeriodicWorkPolicy.UPDATE,
        PeriodicWorkRequestBuilder<Changes>(hours,TimeUnit.HOURS).setInitialDelay(hours,TimeUnit.HOURS)
            .setConstraints(constraints).build())
}

fun Context.stopIndexing() {
    val wm=WorkManager.getInstance(this)
    for(name in listOf("index","media","refresh")) wm.cancelUniqueWork(name)
    report(tr(R.string.pause))
}

class Changes(ctx:Context,p:WorkerParameters):CoroutineWorker(ctx,p) {
    override suspend fun doWork():Result {
        if(applicationContext.on("paused")) return Result.success()
        if(inputData.getBoolean("listen",false) || triggeredContentAuthorities.isNotEmpty())
            applicationContext.listen(true)
        applicationContext.enqueue()
        return Result.success()
    }
}

private data class Output(val task:Task,val frames:List<Map<String,Feature>>,val error:String="")
internal val gate=kotlinx.coroutines.sync.Mutex()
private fun Context.maintain(db:Store,manual:Boolean):Cleanup {
    val result=try {
        db.reclaim(dbFile().usableSpace,getSystemService(BatteryManager::class.java).isCharging,manual)
    } catch(e:Exception) {
        if(manual || e is CancellationException) throw e
        android.util.Log.w("MemeGrep","Index maintenance deferred")
        Cleanup.DEFERRED
    }
    prefs.edit().putBoolean("compactPending",result!=Cleanup.DONE).apply()
    return result
}

// The same mutex protects indexing and manual maintenance. No model startup or remote calls.
suspend fun Context.cleanDatabase():String=withContext(Dispatchers.IO) {
    if(!gate.tryLock()) return@withContext tr(R.string.busy)
    try {
        if(lowMemory() || getSystemService(PowerManager::class.java).currentThermalStatus>=num("heat",3))
            return@withContext tr(R.string.compact_delayed)
        val items=inventory()
        val before=dbFile().length()+File(dbFile().path+"-wal").length()
        val removed:Int
        val result:Cleanup
        Store(this@cleanDatabase).use { db->
            prefs.edit().remove("completeStamp").apply()
            removed=db.sync(items)
            if(removed>0) prefs.edit().putLong("inventoryChange",System.currentTimeMillis()).apply()
            currentCoroutineContext().ensureActive()
            result=maintain(db,true)
        }
        val after=dbFile().length()+File(dbFile().path+"-wal").length()
        val message=when(result) {
            Cleanup.DONE -> tr(R.string.freed).format(maxOf(0L,before-after)/1048576.0)
            Cleanup.LOW_SPACE -> tr(R.string.low_storage)
            Cleanup.DEFERRED -> tr(R.string.partial_cleanup)
        }
        tr(R.string.removed,removed,message)
    } finally {
        prefs.edit().putLong("changed",System.currentTimeMillis()).apply()
        gate.unlock()
    }
}

class Indexer(private val ctx:Context,p:WorkerParameters):CoroutineWorker(ctx,p) {
    override suspend fun doWork():Result = withContext(Dispatchers.IO) {
        gate.lock()
        try {
            if(ctx.on("paused")) return@withContext Result.success()
            val stamp=ctx.galleryStamp()
            val manual=inputData.getBoolean("manual",false)
            if(!manual && stamp!=null && stamp==ctx.str("completeStamp")) {
                if(ctx.on("compactPending") && ctx.getSystemService(BatteryManager::class.java).isCharging &&
                    ctx.waiting()==null && !ctx.lowMemory()) {
                    Store(ctx).use { ctx.maintain(it,false) }
                    ctx.prefs.edit().putLong("changed",System.currentTimeMillis()).apply()
                }
                return@withContext Result.success()
            }
            if(!ctx.canReadMedia()) {
                ctx.report(tr(R.string.access_denied))
                return@withContext Result.success()
            }
            if(!manual) ctx.waiting()?.let { return@withContext resumeLater(it,600) }
            if(ctx.lowMemory()) return@withContext resumeLater(tr(R.string.low_memory),600)
            ctx.prefs.edit().putBoolean("boost",false).remove("completeStamp").apply()
            if(inputData.getBoolean("foreground",false) && ctx.waiting()==null) {
                try {
                    setForeground(ForegroundInfo(72,ctx.indexNotice(tr(R.string.boost_start)),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
                    ctx.getSystemService(NotificationManager::class.java).cancel(71)
                    ctx.prefs.edit().putBoolean("boost",true).apply()
                } catch(e:Exception) {
                    if(e is CancellationException) throw e
                    android.util.Log.w("MemeGrep","Android declined foreground work")
                }
            }
            Store(ctx).use { db -> runIndex(db,stamp) }
        } catch(e:CancellationException) {throw e}
        catch(e:Exception) {
            val wait=ctx.waiting()
            if(wait!=null) resumeLater(wait,180) else {
                ctx.report(tr(R.string.index_failed))
                Result.retry()
            }
        } finally {
            ctx.prefs.edit().putBoolean("boost",false).apply()
            gate.unlock()
        }
    }
    private fun resumeLater(reason:String,seconds:Long):Result {
        ctx.report(reason)
        ctx.enqueue(after=seconds)
        return Result.success()
    }

    private suspend fun runIndex(db:Store,stamp:String?):Result {
        if(ctx.on("paused")) return Result.success()
        val start=SystemClock.elapsedRealtime()
        ctx.report(tr(R.string.reconciling))
        if(!ctx.on("remote") && ctx.on("caption") && ctx.on("loopback")) ctx.prefs.edit().putString("route",tr(R.string.vlm)).apply()
        val removed=db.sync(ctx.inventory())
        if(removed>0) {
            ctx.prefs.edit().putLong("inventoryChange",System.currentTimeMillis()).apply()
            ctx.report(tr(R.string.obsolete,removed))
        }
        currentCoroutineContext().ensureActive()
        if(ctx.waiting()==null) ctx.maintain(db,false)
        else ctx.prefs.edit().putBoolean("compactPending",true).apply()
        val legacy=File(ctx.filesDir,"legacy.bin")
        if(legacy.exists() && db.count()>0) {
            val n=db.importLegacy(legacy)
            ctx.prefs.edit().putInt("legacy",n).apply()
            legacy.delete()
        }
        val enabled=ctx.indexKeys()
        if(enabled.isEmpty()) {ctx.report(tr(R.string.choose_models));return Result.success()}
        var scanned=0
        val total=db.count().let { min(it,ctx.num("sample",0).takeIf { n->n>0 }?:it) }
        var progress=db.stats(true).filterKeys { it in enabled }.values.sumOf { min(total,it.count+it.failed) }
        val budget=if(ctx.on("boost")) 45*60_000L else 420_000L
        val remote=if(ctx.on("remote") && enabled.any { !it.startsWith("hf_") }) Remote(ctx) else null
        if(remote==null && ctx.on("remote")) ctx.prefs.edit().putString("route",tr(R.string.phone)).apply()
        val load=ctx.load()
        val meter=RunMeter(ctx,load)
        var lastUpdate=0L
        Local(ctx,load).use { local ->
            try {
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val queue=db.pending(enabled,192)
                    if(queue.isEmpty()) break
                    ctx.waiting()?.let { return resumeLater(it,600) }
                    for(tasks in queue.chunked(if("caption" in enabled) 1 else load.batch)) {
                        currentCoroutineContext().ensureActive()
                        ctx.waiting()?.let { return resumeLater(it,300) }
                        if(ctx.lowMemory()) return resumeLater(tr(R.string.low_memory),600)
                        if(load.economical!=ctx.load().economical)
                            return resumeLater(tr(R.string.power_changed),5)
                        if(SystemClock.elapsedRealtime()-start>budget)
                            return resumeLater(tr(R.string.next_job),5)
                        val begin=SystemClock.elapsedRealtime()
                        val batch=if(remote!=null) {
                            try {
                                // Custom encoders stay on the phone. Never send a frame
                                // when the only missing features are local ones.
                                val outputs=tasks.groupBy { it.missing }.flatMap { (keys,group)->
                                    val (custom,stock)=keys.partition { it.startsWith("hf_") }
                                    if(custom.isEmpty()) send(remote,group,stock)
                                    else {
                                        val localRows=phone(local,group.map { it.copy(missing=custom) },enabled)
                                        if(stock.isEmpty()) localRows
                                        else {
                                            val serverRows=send(remote,group,stock)
                                            group.indices.map { i ->
                                                val a=localRows[i]
                                                val b=serverRows[i]
                                                require(a.frames.size==b.frames.size)
                                                Output(group[i],a.frames.zip(b.frames) { x,y->x+y })
                                            }
                                        }
                                    }
                                }
                                val localOnly=tasks.all { task->task.missing.all { it.startsWith("hf_") } }
                                ctx.prefs.edit().putString("route",if(localOnly) tr(R.string.phone) else "Wi-Fi").apply()
                                outputs
                            } catch(e:Exception) {
                                if(e is CancellationException) throw e
                                if(ctx.on("serverOnly") || tasks.any { "caption" in it.missing })
                                    error(tr(R.string.wait_server))
                                ctx.prefs.edit().putString("route",tr(R.string.server_offline)).apply()
                                phone(local,tasks,enabled)
                            }
                        } else phone(local,tasks,enabled)
                        currentCoroutineContext().ensureActive()
                        val elapsed=SystemClock.elapsedRealtime()-begin
                        db.transaction {
                            for(out in batch) {
                                for(k in out.task.missing) db.save(out.task.item.id,k,out.frames.map { it.getValue(k) },
                                    elapsed/batch.size/out.task.missing.size,out.error)
                            }
                        }
                        scanned+=batch.size
                        val rate=(scanned*60000L/max(1L,SystemClock.elapsedRealtime()-start)).toInt()
                        progress=min(total*enabled.size,progress+batch.sumOf { it.task.missing.size })
                        meter.files=scanned
                        val now=SystemClock.elapsedRealtime()
                        if(now-lastUpdate>=2000 || progress==total*enabled.size) {
                            lastUpdate=now
                            meter.sample()
                            ctx.prefs.edit().putInt("rate",rate).apply()
                            ctx.report(tr(R.string.progress,scanned,rate),progress,total*enabled.size)
                        }
                        if(progress<total*enabled.size) delay(load.delayMs.toLong())
                    }
                }
            } finally { meter.sample(last=true) }
        }
        currentCoroutineContext().ensureActive()
        if(stamp!=null) {
            if(ctx.galleryStamp()!=stamp) return resumeLater(tr(R.string.media_changed),30)
            ctx.prefs.edit().putString("completeStamp",stamp).apply()
        }
        val errors=db.stats(true).filterKeys { it in enabled }.values.sumOf { it.failed }
        ctx.report(if(errors>0) tr(R.string.completed,errors) else tr(R.string.up_to_date))
        return Result.success()
    }
    private suspend fun phone(local:Local,tasks:List<Task>,enabled:List<String>):List<Output> = coroutineScope {
        local.prepare(enabled)
        val output=mutableListOf<Output>()
        for(chunk in tasks.chunked(local.load.parallel)) {
            output+=chunk.map { task -> async(Dispatchers.Default) {
                val rows=mutableListOf<Map<String,Feature>>()
                var processing=false
                try {
                    ctx.frames(task.item) { bmp ->
                        processing=true
                        rows+=local.process(bmp,task.missing)
                        processing=false
                    }
                    Output(task,rows)
                } catch(e:Exception) {
                    if(processing || e is CancellationException) throw e
                    Output(task,emptyList(),tr(R.string.index_error))
                }
            }}.awaitAll()
        }
        output
    }
    private suspend fun send(remote:Remote,tasks:List<Task>,keys:List<String>):List<Output> {
        val encoded=mutableListOf<ByteArray>()
        val ranges=tasks.map { task ->
            val start=encoded.size
            ctx.frames(task.item) { bmp ->
                val out=ByteArrayOutputStream()
                check(bmp.compress(Bitmap.CompressFormat.JPEG,90,out))
                encoded.add(out.toByteArray())
            }
            start until encoded.size
        }
        val rows=remote.analyze(keys,encoded)
        return tasks.mapIndexed { i,t -> Output(t,rows.slice(ranges[i])) }
    }
}
