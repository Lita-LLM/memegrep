package dev.memegrep

import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

private val gray=Color(0xffadbfbe)
private val surface=Color(0xff172427)

private data class Reading(
    val at:Long,val cpuMs:Long,val pss:Long,val heat:Int,val charge:Int,val charging:Boolean,
    val run:OnnxRun?,val snap:RunSnapshot?
)
private data class Point(val cpu:Float,val usage:Map<Chip,Float>)

private fun Reading.since(prev:Reading):Point {
    val delta=maxOf(1,at-prev.at)
    val usage=Chip.entries.associateWith { c->
        val before=prev.snap?.lanes?.get(c)?.occupiedNs.takeIf { prev.run===run }?:0L
        val after=snap?.lanes?.get(c)?.occupiedNs?:0L
        ((after-before).toFloat()/delta).coerceIn(0f,1f)
    }
    return Point((cpuMs-prev.cpuMs).coerceAtLeast(0)*1e6f/delta,usage)
}

@Composable
internal fun ComponentActivity.PulseScreen(status:String) {
    var sample by remember { mutableStateOf<Reading?>(null) }
    var series by remember { mutableStateOf(emptyList<Point>()) }
    var chips by remember { mutableStateOf(listOf(Chip.CPU)) }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val battery=getSystemService(BatteryManager::class.java)
            val power=getSystemService(PowerManager::class.java)
            chips=withContext(Dispatchers.IO) { availableChips() }
            series=emptyList()
            var prev:Reading?=null
            var memory=0L
            var count=0
            while(isActive) {
                if(count++%10==0) memory=withContext(Dispatchers.IO) { Debug.getPss()/1024 }
                val run=Pulse.latest
                val next=Reading(System.nanoTime(),Process.getElapsedCpuTime(),memory,
                    power.currentThermalStatus,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                    battery.isCharging,run,run?.snapshot())
                prev?.let { series=(series+next.since(it)).takeLast(30) }
                sample=next
                prev=next
                delay(1000)
            }
        }
    }
    val r=sample?:return
    val live=series.lastOrNull()
    val light=MaterialTheme.colorScheme.primary
    val cpuCount=remember { Runtime.getRuntime().availableProcessors() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(deviceName()+"   /   "+if(r.charging) tr(R.string.charging) else if(r.charge in 0..100) "${r.charge}%" else tr(R.string.battery),
            fontWeight=FontWeight.Bold,color=light)
        Text(status.ifBlank { tr(R.string.idle) })
        Panel {
            Line(tr(R.string.process_cpu),live?.let { "%.0f%%".format(it.cpu*100) }?:"—",light)
            Graph(series.map { it.cpu/cpuCount },light)
            Note(tr(R.string.core_scale,cpuCount*100))
            HorizontalDivider(color=gray.copy(.15f))
            Line(tr(R.string.pss),tr(R.string.megabytes,r.pss),Color.White)
            Line(tr(R.string.heat),"${r.heat} / 6",if(r.heat>=num("heat",3)) Color(0xffffb881) else light)
        }
        val run=r.run
        val snap=r.snap
        Text(tr(R.string.local_session),fontSize=20.sp,fontWeight=FontWeight.Bold)
        if(run==null || snap==null) {
            Note(tr(R.string.no_session))
        } else {
            val phase=if(snap.running) tr(R.string.this_session) else tr(R.string.last_session)
            val load=run.load
            Text("$phase · "+speedNames[run.mode-1]+tr(R.string.session_seconds,snap.elapsedNs/1_000_000_000))
            Note(tr(R.string.limits,load.threads,load.parallel)+if(load.economical) tr(R.string.saving) else "")
            Line(tr(R.string.overlap),tr(R.string.seconds).format(snap.overlapNs/1e9),light)
        }
        Note(tr(R.string.usage_hint))
        for(chip in chips) {
            val lane=snap?.lanes?.get(chip)
            val plan=run?.plan.orEmpty().filterValues { it==chip }.keys
            val actual=lane?.models.orEmpty()
            val tint=chipTint(chip)
            Panel {
                Line(chip.label+" · ONNX",live?.let { "%.0f%%".format(it.usage.getValue(chip)*100) }?:"—",tint)
                Graph(series.map { it.usage.getValue(chip) },tint)
                if(plan.isEmpty() && actual.isEmpty()) Note(tr(R.string.unassigned))
                for(k in plan+actual.keys) {
                    val calls=actual[k]
                    val active=calls?.active?:0
                    Text(modelLabel(k),fontWeight=FontWeight.SemiBold,color=if(active>0) tint else Color.White)
                    val details=when {
                        snap?.fallbacks?.get(k)==chip -> tr(R.string.fallback)
                        chip==Chip.CPU && snap?.fallbacks?.containsKey(k)==true -> tr(R.string.cpu_retry)
                        chip==Chip.CPU && k !in plan -> tr(R.string.long_line)
                        else -> ""
                    }
                    val timing=if(calls!=null && calls.completed>0)
                        tr(R.string.timing,calls.completed,calls.elapsedNs/1e6/calls.completed)
                        else tr(R.string.no_calls)
                    Note(listOf(if(active>0) tr(R.string.active_calls,active) else "",timing,details).filter { it.isNotEmpty() }.joinToString("   /   "))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable private fun Panel(body:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().background(surface,RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=body)
}
@Composable private fun Note(text:String) {
    Text(text,fontSize=14.sp,lineHeight=19.sp,color=gray)
}
@Composable private fun Line(title:String,number:String,color:Color) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,modifier=Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        Text(number,fontWeight=FontWeight.Bold,color=color,fontSize=19.sp)
    }
}
@Composable private fun Graph(values:List<Float>,color:Color) {
    Canvas(Modifier.fillMaxWidth().height(52.dp)) {
        val step=size.width/30
        for(i in 0..3) {
            val y=size.height*i/3
            drawLine(color.copy(alpha=.14f),Offset(0f,y),Offset(size.width,y))
        }
        values.forEachIndexed { i,value ->
            val h=maxOf(2f,value.coerceIn(0f,1f)*size.height)
            drawRect(color.copy(alpha=if(value>0) .88f else .35f),
                Offset(step*(30-values.size+i),size.height-h),Size(step*.75f,h))
        }
    }
}
