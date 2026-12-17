package dev.memegrep

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.*
import android.provider.MediaStore
import java.io.File

data class Load(val threads:Int,val parallel:Int,val batch:Int,val delayMs:Int,val economical:Boolean)

fun Load.limitOnBattery(economy:Boolean,charging:Boolean,active:Boolean,speed:Int):Load {
    if(!economy || charging || active || (speed!=1 && speed!=MANUAL)) return this
    return Load(minOf(2,threads),1,minOf(2,batch),maxOf(400,delayMs),true)
}

fun Context.load()=Load(num("threads",2),num("parallel",1),num("batch",4),num("delay",100),false)
    .limitOnBattery(on("economy"),getSystemService(BatteryManager::class.java).isCharging,
        on("boost"),speedMode())

fun Context.lowMemory():Boolean {
    val info=ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return info.lowMemory
}

// Scoped/selected grants and SAF trees can change independently of the MediaStore
// generation counter. Never short-circuit inventory in those cases.
fun Context.galleryStamp():String? {
    if(Build.VERSION.SDK_INT<30 || extraFolders().isNotEmpty() || !dbFile().exists() ||
        File(filesDir,"legacy.bin").exists()) return null
    val required=if(Build.VERSION.SDK_INT>=33)
        listOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
        else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    if(required.any {checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED}) return null
    return try {
        val volumes=MediaStore.getExternalVolumeNames(this).sorted()
        if(volumes.isEmpty()) return null
        val generation=volumes.map { volume->
            val version=MediaStore.getVersion(this,volume)?:return null
            "$volume/$version/"+MediaStore.getGeneration(this,volume)
        }
        org.json.JSONArray(listOf(generation,enabled(),num("sample",0),str("include"),str("exclude"))).toString()
    } catch(_:Exception) { null }
}

// The battery gauge covers the entire device. A non-positive charge counter, a
// short interval or any observed charging makes this reading unsuitable.
fun drainMah(start:Int,end:Int,elapsedMs:Long,charging:Boolean):Double? {
    if(charging || elapsedMs<60_000L || start<=0 || end<=0 || end>=start) return null
    return (start-end)/1000.0
}

class RunMeter(val ctx:Context,private val load:Load) {
    private val battery=ctx.getSystemService(BatteryManager::class.java)
    private fun charge()=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    private val started=SystemClock.elapsedRealtime()
    private val initial=charge()
    private var charging=battery.isCharging
    private var peak=0L
    private var heat=0
    private var sampled=-1L
    var files=0
    fun sample(last:Boolean=false) {
        val elapsed=SystemClock.elapsedRealtime()-started
        if(files==0 || !last && sampled>=0 && elapsed-sampled<30_000) return
        sampled=elapsed
        charging=charging || battery.isCharging
        peak=maxOf(peak,Debug.getPss()/1024)
        heat=maxOf(heat,ctx.getSystemService(PowerManager::class.java).currentThermalStatus)
        val mah=drainMah(initial,charge(),elapsed,charging)
        val info=buildString {
            append(if(load.economical) tr(R.string.economical) else tr(R.string.usual))
            append(tr(R.string.session_files,files,elapsed/1000))
            append(tr(R.string.session_peaks,peak,heat))
            append(tr(R.string.session_drain))
            append(when {
                charging -> tr(R.string.was_charging)
                mah!=null -> tr(R.string.drain).format(mah)
                else -> tr(R.string.unreliable)
            })
        }
        ctx.prefs.edit().putString("meter",info).apply()
    }
}
