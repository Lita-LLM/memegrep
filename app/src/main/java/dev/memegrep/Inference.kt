package dev.memegrep

import ai.onnxruntime.*
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.BatteryManager
import android.os.PowerManager
import android.system.Os
import kotlinx.coroutines.*
import java.io.File
import java.nio.*
import kotlin.math.*

private fun session(ctx:Context,key:String,name:String,chip:Chip=Chip.CPU,
                    resolution:Int=640,profile:String?=null,threads:Int=ctx.num("threads",2)):OrtSession {
    val folder=if(key=="det") ctx.detectorFolder() else packId(key)
    if(folder=="ocr"||folder=="clip") Packs.install(ctx,folder)
    return OrtSession.SessionOptions().use { opts ->
        opts.setIntraOpNumThreads(threads)
        // There can be multiple resident sessions for a batch. Park idle thread pools.
        opts.addConfigEntry("session.intra_op.allow_spinning","0")
        opts.addConfigEntry("session.inter_op.allow_spinning","0")
        opts.setInterOpNumThreads(1)
        opts.setCPUArenaAllocator(false)
        if(chip!=Chip.CPU) {
            for((dim,n) in dimensions(key,resolution)) opts.setSymbolicDimensionValue(dim,n)
            if(profile!=null) opts.enableProfiling(profile)
            if(chip==Chip.WEBGPU) {
                opts.addWebGPU(emptyMap())
            } else if(chip==Chip.NNAPI) {
                opts.addNnapi(java.util.EnumSet.of(ai.onnxruntime.providers.NNAPIFlags.CPU_DISABLED))
            } else {
                val folderPath=ctx.applicationInfo.nativeLibraryDir
                val backend=if(chip==Chip.HTP) "Htp" else "Gpu"
                val config=mutableMapOf("backend_path" to "$folderPath/libQnn$backend.so")
                if(chip==Chip.HTP) {
                    Os.setenv("ADSP_LIBRARY_PATH","$folderPath;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",true)
                    config["enable_htp_fp16_precision"]="1"
                }
                opts.addQnn(config)
            }
        }
        val file=File(ctx.modelDir(folder),"$name.onnx")
        if(key.startsWith("hf_")) customSession(file,opts) else ort.createSession(file.path,opts)
    }
}

private fun OrtSession.infer(data:Map<String,OnnxTensor>,idx:Int=0):FloatArray {
    try {
        return run(data).use { result ->
            val buf=(result[idx] as OnnxTensor).floatBuffer
            FloatArray(buf.remaining()).also { buf.get(it) }
        }
    } finally { data.values.forEach { it.close() } }
}

class QueryEncoder(ctx:Context,val key:String):AutoCloseable {
    private val custom=CustomCatalog.entries[key]
    private val model=session(ctx,key,"text")
    private val tokens=try {
        custom?.family?.tokens(ctx.modelDir(key)) ?: Tokens(key,ctx.modelDir(key))
    } catch(t:Throwable) { model.close();throw t }
    private val dense=if(key=="clip") {
        val buf=ByteBuffer.wrap(File(ctx.modelDir(key),"dense").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val size=buf.long.toInt()
        buf.position(8+size)
        FloatArray(512*768).also { buf.asFloatBuffer().get(it) }
    } else null

    fun encode(text:String):FloatArray {
        val ids=tokens.encode(text)
        custom?.let { return model.customText(ids,it.family).also { v-> require(v.size==it.dimension) } }
        fun tensor(data:LongArray) = OnnxTensor.createTensor(ort,LongBuffer.wrap(data),longArrayOf(1,data.size.toLong()))
        val inputs=mutableMapOf("input_ids" to tensor(ids))
        if(key=="clip") inputs["attention_mask"]=tensor(LongArray(ids.size){1})
        val out=model.infer(inputs,if(key=="siglip") 1 else 0)
        if(dense==null) return out.unit()
        val mean=FloatArray(768)
        for(i in out.indices) mean[i%768]+=out[i]/ids.size
        return FloatArray(512) { row ->
            var sum=0f
            for(i in mean.indices) sum+=mean[i]*dense[row*768+i]
            sum
        }.unit()
    }
    override fun close() = model.close()
}

private fun OrtSession.image(run:OnnxRun,chip:Chip,bmp:Bitmap,key:String,w:Int,h:Int,pad:Int=w,rows:Int=h):FloatArray {
    val scaled=Bitmap.createScaledBitmap(bmp,w,h,true)
    val pixels=IntArray(w*h)
    scaled.getPixels(pixels,0,w,0,0,w,h)
    if(scaled!==bmp) scaled.recycle()
    val data=FloatArray(3*pad*rows)
    val bgr=key !in visual
    val profile=if(CustomCatalog.entries[key]?.family==Family.CLIP) "clip" else key
    val mean=when(profile) {
        "clip" -> clipMean
        "mobile" -> FloatArray(3)
        "det" -> floatArrayOf(.485f,.456f,.406f)
        else -> FloatArray(3){.5f}
    }
    val sigma=when(profile) {
        "clip" -> clipStd
        "mobile" -> FloatArray(3){1f}
        "det" -> floatArrayOf(.229f,.224f,.225f)
        else -> FloatArray(3){.5f}
    }
    for(c in 0..2) {
        val shift=8*if(bgr) c else 2-c
        for(y in 0 until h) for(x in 0 until w)
            data[(c*rows+y)*pad+x]=(((pixels[y*w+x] ushr shift) and 255)/255f-mean[c])/sigma[c]
    }
    val input=OnnxTensor.createTensor(ort,FloatBuffer.wrap(data),longArrayOf(1,3,rows.toLong(),pad.toLong()))
    return run.measure(chip,key) {
        CustomCatalog.entries[key]?.let { customVector(input,it.family,true) }
            ?: infer(mapOf(inputNames.first() to input),if(key=="siglip") 1 else 0)
    }
}

// Connected regions of the DB probability map, expanded to include ascenders and outlines.
internal fun boxes(mask:FloatArray,w:Int,h:Int):List<IntArray> {
    val queue=IntArray(w*h)
    val result=mutableListOf<IntArray>()
    for(i in mask.indices) {
        if(mask[i]<.3f) continue
        var x0=w; var y0=h; var x1=0; var y1=0
        var confidence=mask[i]
        var head=0; var tail=1
        queue[0]=i
        mask[i]=0f
        while(head<tail) {
            val at=queue[head++]
            val x=at%w; val y=at/w
            x0=min(x0,x); y0=min(y0,y); x1=max(x1,x); y1=max(y1,y)
            for(b in max(0,y-1)..min(h-1,y+1)) for(a in max(0,x-1)..min(w-1,x+1)) {
                val p=b*w+a
                if(mask[p]>=.3f) {
                    confidence=max(confidence,mask[p])
                    mask[p]=0f
                    queue[tail++]=p
                }
            }
        }
        if(confidence<.55f || x1-x0<3 || y1-y0<2) continue
        val pad=(min(y1-y0+1,x1-x0+1)*.65).roundToInt()
        result.add(intArrayOf(x0-pad,y0-pad,x1+1+pad,y1+1+pad))
    }
    return result.sortedByDescending { (it[2]-it[0])*(it[3]-it[1]) }
        .take(48).sortedBy { it[1]/10*w+it[0] }
}

fun deviceName() = if(Build.VERSION.SDK_INT>=31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE

fun Context.availableChips():List<Chip> {
    val providers=OrtEnvironment.getAvailableProviders()
    return candidateChips("${deviceName()} ${Build.HARDWARE} ${Build.BOARD}",
        OrtProvider.QNN in providers,
        OrtProvider.WEBGPU in providers && packageManager.hasSystemFeature(
            android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION),
        OrtProvider.NNAPI in providers)
}

private fun graph(key:String)=when(key) { "mobile"->"visual"; in visual->"vision"; else->key }

private class ProbeFailure(val code:Long):Exception()

private fun Context.benchmark(key:String,chip:Chip,res:Int,threads:Int,reference:FloatArray?):Pair<Long,FloatArray> {
    val (w,h)=inputSize(key,res)
    val input=FloatArray(w*h*3) { ((it*17+it/w*13)%255)/255f }
    val prefix=if(chip==Chip.CPU) null else File(cacheDir,"ort_trial").path
    val session=try { session(this,key,graph(key),chip,res,prefix,threads) }
    catch(e:Exception) {
        if(chip==Chip.CPU || e is CancellationException) throw e
        throw ProbeFailure(OPEN_FAILED)
    }
    session.use { m ->
        fun run():FloatArray {
            val tensor=OnnxTensor.createTensor(ort,FloatBuffer.wrap(input),longArrayOf(1,3,h.toLong(),w.toLong()))
            return CustomCatalog.entries[key]?.let { m.customVector(tensor,it.family,true) }
                ?: m.infer(mapOf(m.inputNames.first() to tensor),if(key=="siglip") 1 else 0)
        }
        val output=run()
        if(prefix!=null) {
            val profile=File(m.endProfiling())
            try {
                if(!profile.useLines { lines->lines.any { profileUses(it,chip) } }) throw ProbeFailure(NO_OPS)
            } finally { profile.delete() }
        }
        // Reject the route if FP16 or graph partitioning changes the answer substantially.
        if(reference!=null) {
            if(!reliableOutput(output,reference)) throw ProbeFailure(MISMATCH)
        }
        val duration=List(3) {
            val start=System.nanoTime()
            run()
            System.nanoTime()-start
        }.sorted()[1]
        return duration to output
    }
}

private const val BENCH="bench-v4-ort1243"
fun Context.speedMode():Int {
    val requested=if(on("cpuOnly")) MANUAL else num("speed",1).coerceIn(1,MANUAL)
    return if(requested==3 && BuildConfig.RUNTIME=="Universal") 2 else requested
}
fun Context.pins(models:List<String>)=models.associateWith { key ->
    Chip.entries.find { it.name==str("pin.$key") } ?: Chip.CPU
}

class Calibration(ctx:Context,private val threads:Int,private val res:Int) {
    val trials=ctx.getSharedPreferences(BENCH,0)
    fun tag(k:String,c:Chip)="${BuildConfig.RUNTIME}/${Build.FINGERPRINT}/$threads/$res/$k/$c"
    fun cached(models:List<String>,chips:List<Chip>):Timings=models.associateWith { k ->
        chips.filter { trials.contains(tag(k,it)) }.associateWith { trials.getLong(tag(k,it),-1) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class Local(private val ctx:Context,val load:Load):AutoCloseable {
    private val sessions=mutableMapOf<String,OrtSession>()
    private val letters=mutableMapOf<String,List<String>>()
    private val res=ctx.num("resolution",640)
    private val mode=ctx.speedMode()
    private val candidates by lazy { ctx.availableChips() }
    private val assigned=java.util.concurrent.ConcurrentHashMap<String,Chip>()
    private val tracker=lazy { OnnxRun(assigned.toMap(),mode,load).also { Pulse.latest=it } }
    private val times=linkedMapOf<String,Map<Chip,Long>>()
    // NNAPI may dispatch to the same physical GPU, including with manual pins.
    private val portableLane=Dispatchers.Default.limitedParallelism(1)
    private val lanes=Chip.entries.associateWith {
        if(it==Chip.WEBGPU || it==Chip.NNAPI) portableLane
        else Dispatchers.Default.limitedParallelism(if(it==Chip.CPU) load.parallel else 1)
    }
    private val calibration=Calibration(ctx,load.threads,res)
    private val trials=calibration.trials
    private fun tag(k:String,c:Chip)=calibration.tag(k,c)
    private fun describe() {
        val plan=BenchPlan(System.currentTimeMillis(),mode,load.threads,res,candidates,times,assigned.toMap(),
            ctx.getSystemService(PowerManager::class.java).currentThermalStatus,
            ctx.getSystemService(BatteryManager::class.java).isCharging)
        val old=ctx.str("compute")
        val saved=plan.save(old)
        if(saved!=old) ctx.prefs.edit().putString("compute",saved).apply()
    }
    @Suppress("ApplySharedPref") // Persist the watchdog marker before entering the native driver.
    suspend fun prepare(keys:List<String>) {
        if(assigned.isNotEmpty()) return
        val models=localKeys(keys)
        if(models.isEmpty()) return
        val pins=ctx.pins(models)
        val useCacheOnly=mode==MANUAL
        val saved=calibration.cached(models,candidates)
        for(k in models) {
            if(useCacheOnly) {
                times[k]=saved.getValue(k)
                continue
            }
            val speeds=linkedMapOf<Chip,Long>()
            times[k]=speeds
            if(candidates.size==1 && saved.getValue(k).isEmpty()) continue
            val cached=candidates.all { trials.contains(tag(k,it)) }
            var reference:FloatArray?=null
            for(chip in candidates) {
                currentCoroutineContext().ensureActive()
                val id=tag(k,chip)
                var duration=trials.getLong(id,-1)
                if(!cached && (chip==Chip.CPU || !trials.contains(id))) {
                    ctx.waiting()?.let { error(it) }
                    val step=(times.size-1)*candidates.size+candidates.indexOf(chip)+1
                    val total=models.size*candidates.size
                    ctx.report(tr(R.string.calibration,step,total)+modelLabel(k)+" / "+chip.label,step,total)
                    // A native driver crash must not cause a startup crash loop.
                    if(chip!=Chip.CPU) trials.edit().putLong(id,INTERRUPTED).commit()
                    try {
                        val trial=ctx.benchmark(k,chip,res,load.threads,reference)
                        duration=trial.first
                        if(chip==Chip.CPU) reference=trial.second
                    } catch(e:Exception) {
                        if(chip==Chip.CPU || e is CancellationException) throw e
                        duration=(e as? ProbeFailure)?.code?:DRIVER
                    }
                    trials.edit().putLong(id,duration).apply()
                }
                speeds[chip]=duration
            }
        }
        assigned.putAll(route(times,mode,pins))
        describe()
    }

    @Synchronized private fun model(k:String)=sessions.getOrPut(k) {
        session(ctx,k,graph(k),assigned.getValue(k),res,threads=load.threads)
    }

    // Dispatch all files through the same accelerator lanes. Only CPU sessions run concurrently.
    private suspend fun <T:Any> execute(k:String,block:(OrtSession,Chip)->T):T {
        val run=tracker.value
        while(true) {
            val selected=assigned.getValue(k)
            val result=withContext(lanes.getValue(selected)) {
                // A previous file could have changed the route while this one queued.
                if(assigned.getValue(k)!=selected) return@withContext null
                try {
                    block(model(k),selected)
                } catch(e:Exception) {
                    if(selected==Chip.CPU || e is CancellationException) throw e
                    synchronized(this@Local) {
                        trials.edit().putLong(tag(k,selected),FALLBACK).apply()
                        times[k]=times.getValue(k)+(selected to FALLBACK)
                        sessions.remove(k)?.close()
                        assigned[k]=Chip.CPU
                        run.fallback(k,selected)
                        describe()
                    }
                    null // Retry through the CPU dispatcher so its concurrency limit still applies.
                }
            }
            if(result!=null) return result
        }
    }
    @Synchronized private fun alphabet(k:String)=letters.getOrPut(k) {
        alphabetFrom(File(ctx.modelDir(packId(k)),"$k.yml").readText())
    }
    private suspend fun read(k:String,bmp:Bitmap,threshold:Float=.46f):String {
        val width=(48f*bmp.width/bmp.height).roundToInt().coerceIn(8,960)
        val data=if(width>320 && assigned[k]!=Chip.CPU) {
            val cpu=synchronized(this) { sessions.getOrPut("$k-wide") { session(ctx,k,k,threads=load.threads) } }
            withContext(lanes.getValue(Chip.CPU)) { cpu.image(tracker.value,Chip.CPU,bmp,k,width,48) }
        } else execute(k) { m,c->m.image(tracker.value,c,bmp,k,width,48,max(320,width)) }
        return decodeLine(k,data,alphabet(k),threshold)
    }
    private suspend fun recognize(bmp:Bitmap,ocr:List<String>):Map<String,Feature> {
        val texts=ocr.associateWith { mutableListOf<String>() }
        val scale=res.toFloat()/max(bmp.width,bmp.height)
        fun resized(n:Int)=max(32,32*(n*scale/32).roundToInt())
        val w=resized(bmp.width)
        val h=resized(bmp.height)
        val mask=execute("det") { model,c ->
            if(c!=Chip.CPU) {
                val padded=model.image(tracker.value,c,bmp,"det",w,h,res,res)
                FloatArray(w*h) { padded[it/w*res+it%w] }
            } else model.image(tracker.value,c,bmp,"det",w,h)
        }
        var rtlRow=Int.MIN_VALUE
        var rtlStart=0
        for(box in boxes(mask,w,h)) {
            val left=(box[0]*bmp.width/w).coerceIn(0,bmp.width-1)
            val top=(box[1]*bmp.height/h).coerceIn(0,bmp.height-1)
            val width=(box[2]*bmp.width/w-left).coerceIn(1,bmp.width-left)
            val height=(box[3]*bmp.height/h-top).coerceIn(1,bmp.height-top)
            val crop=Bitmap.createBitmap(bmp,left,top,width,height)
            try {
                coroutineScope {
                    for(k in ocr) launch {
                        val line=read(k,crop)
                        val row=box[1]/10
                        if(k=="arabic" && row!=rtlRow) {
                            rtlRow=row
                            rtlStart=texts.getValue(k).size
                        }
                        val group=texts.getValue(k)
                        group.add(if(k=="arabic") rtlStart else group.size,line)
                    }
                }
            } finally { if(crop!==bmp) crop.recycle() }
        }
        if(ctx.on("outline")) {
            val scale=min(1f,448f/max(bmp.width,bmp.height))
            val cw=max(1,(bmp.width*scale).roundToInt())
            val ch=max(1,(bmp.height*scale).roundToInt())
            val sample=Bitmap.createScaledBitmap(bmp,cw,ch,true)
            val colors=IntArray(cw*ch)
            sample.getPixels(colors,0,cw,0,0,cw,ch)
            if(sample!==bmp) sample.recycle()
            for(strip in outlinedText(colors,cw,ch)) {
                val line=Bitmap.createBitmap(strip.pixels,strip.width,strip.height,Bitmap.Config.ARGB_8888)
                try {
                    for(k in ocr) {
                        val extra=read(k,line,.65f)
                        if(extra.count { it.isLetterOrDigit() }>=3) texts.getValue(k).add(extra)
                    }
                } finally { line.recycle() }
            }
        }
        return texts.mapValues { (_,v) -> Feature(v.filter(String::isNotBlank).distinct().joinToString("\n").take(5000)) }
    }
    suspend fun process(bmp:Bitmap,keys:List<String>):Map<String,Feature> = coroutineScope {
        val jobs=keys.filter { it in visual }.map { k -> async {
            val side=imageSide(k)
            val edge=min(bmp.width,bmp.height)
            val crop=if(isSiglip(k)) bmp else Bitmap.createBitmap(bmp,(bmp.width-edge)/2,(bmp.height-edge)/2,edge,edge)
            try {
                val vec=execute(k) { m,c -> m.image(tracker.value,c,crop,k,side,side).unit().also { require(it.size==dims[k]) } }
                k to Feature(vec=vec)
            } finally { if(crop!==bmp) crop.recycle() }
        } }
        val ocr=keys.filter { it in readers }
        val output=mutableMapOf<String,Feature>()
        if(ocr.isNotEmpty()) output+=recognize(bmp,ocr)
        output+=jobs.awaitAll()
        if("caption" in keys && ctx.on("loopback") && !ctx.on("remote")) output["caption"]=Feature(ctx.localCaption(bmp))
        output
    }
    override fun close() {
        if(tracker.isInitialized()) tracker.value.finish()
        sessions.values.forEach { it.close() }
    }
}

// A shared reference never enters the indexer, home server, history or disk cache.
internal fun Context.referenceVector(k:String,bmp:Bitmap):FloatArray {
    require(k in visual && k!="mobile")
    val edge=min(bmp.width,bmp.height)
    val crop=if(isSiglip(k)) bmp else Bitmap.createBitmap(bmp,(bmp.width-edge)/2,(bmp.height-edge)/2,edge,edge)
    val run=OnnxRun(mapOf(k to Chip.CPU),MANUAL,load())
    return try {
        session(this,k,graph(k),threads=load().threads).use {
            it.image(run,Chip.CPU,crop,k,imageSide(k),imageSide(k)).unit().also { vector -> require(vector.size==dims[k]) }
        }
    } finally { if(crop!==bmp) crop.recycle() }
}
