package dev.memegrep

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable
fun SpeedCards(ctx:Context) {
    var value by remember { mutableIntStateOf(ctx.speedMode()) }
    fun select(mode:Int) {
        value=mode
        ctx.prefs.edit().remove("cpuOnly").putInt("speed",mode).apply()
    }
    val accents=listOf(Color(0xff90efbe),Color(0xffffca72),Color(0xffff92ca),Color(0xff95d4ff))
    val colors=listOf(Color(0xff125342),Color(0xff733516),Color(0xff582c89),Color(0xff184679))
    val icons=listOf(Icons.Rounded.Eco,Icons.Rounded.Bolt,Icons.Rounded.LocalFireDepartment,Icons.Rounded.Tune)
    val details=listOf(tr(R.string.one_chip),tr(R.string.two_chips),tr(R.string.three_chips),tr(R.string.choose_chip))
    val shape=RoundedCornerShape(20.dp)
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        repeat(speedNames.size) { i ->
            // Portable NNAPI and Vulkan share a single hardware queue.
            if(i==2 && BuildConfig.RUNTIME=="Universal") return@repeat
            val active=value==i+1
            val accent=accents[i]
            val fill=Brush.linearGradient(listOf(colors[i].copy(alpha=if(active) .95f else .48f),Color(0xff182127)))
            Row(Modifier.fillMaxWidth().clip(shape).background(fill)
                .border(1.dp,if(active) accent else Color.White.copy(alpha=.08f),shape)
                .clickable { select(i+1) }
                .padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(icons[i],null,Modifier.size(32.dp),tint=accent)
                Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                    Text(speedNames[i],fontWeight=FontWeight.Bold,fontSize=19.sp,color=accent)
                    Text(details[i],fontSize=13.sp,lineHeight=17.sp)
                }
                Icon(if(active) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    if(active) tr(R.string.selected_profile) else null,tint=if(active) accent else Color.Gray)
            }
        }
    }
    RoutePreview(ctx,value) { select(MANUAL) }
}

internal fun modelLabel(key:String)=if(key=="det") tr(R.string.detector) else modeLabel(key)
internal fun chipTint(chip:Chip)=when(chip) {
    Chip.CPU -> Color(0xff91f4c2)
    Chip.GPU, Chip.WEBGPU -> Color(0xff8ccaff)
    Chip.HTP -> Color(0xffffa3d0)
    Chip.NNAPI -> Color(0xffffd381)
}

@Composable
private fun RoutePreview(ctx:Context,mode:Int,manual:()->Unit) {
    var revision by remember { mutableIntStateOf(0) }
    val changes=remember { setOf("threads","boost","economy","resolution","compute") }
    DisposableEffect(ctx) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,k ->
            if(k in changes || k?.startsWith("pin.")==true) revision++
        }
        ctx.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { ctx.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val models=remember { localKeys(ctx.indexKeys()) }
    if(models.isEmpty()) return
    var chips by remember { mutableStateOf(emptyList<Chip>()) }
    LaunchedEffect(ctx) { chips=withContext(Dispatchers.IO) { ctx.availableChips() } }
    if(chips.isEmpty()) return
    if(Chip.NNAPI in chips) Text(tr(R.string.shared_driver),fontSize=14.sp)
    val load=remember(mode,revision) { ctx.load() }
    val res=ctx.num("resolution",640)
    val times=remember(chips,revision,load.threads,res) {
        Calibration(ctx,load.threads,res).cached(models,chips)
    }
    val pins=remember(revision) { ctx.pins(models) }
    val ready=chips.size==1 || times.values.all { it.keys.containsAll(chips) && (it[Chip.CPU]?:0)>0 }
    val plan=remember(times,mode,pins) { route(times,mode,pins) }
    val muted=Color(0xffadbcb9)
    Text(tr(R.string.plan)+deviceName(),Modifier.padding(top=16.dp),fontWeight=FontWeight.Bold)
    Text(tr(R.string.plan_info,load.threads,res),color=muted,fontSize=14.sp)
    if(mode==MANUAL) {
        Text(tr(R.string.pin_hint),Modifier.padding(vertical=8.dp),color=muted)
        for((key,chip) in plan) {
            Text(modelLabel(key),fontWeight=FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(c in chips) {
                    val ns=times.getValue(key)[c]
                    FilterChip(modifier=Modifier.weight(1f),selected=chip==c,enabled=c==Chip.CPU || (ns?:0)>0,
                        colors=FilterChipDefaults.filterChipColors(selectedContainerColor=chipTint(c),selectedLabelColor=Color(0xff0c1417)),
                        onClick={ ctx.prefs.edit().putString("pin.$key",c.name).apply() },
                        label={
                            Column(Modifier.fillMaxWidth().padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                Text(c.label,fontWeight=FontWeight.Bold)
                                Text(if(ns!=null && ns>0) tr(R.string.milliseconds).format(ns/1e6) else "—",fontSize=12.sp)
                            }
                        })
                }
            }
            if(pins[key]!=chip) Text(tr(R.string.pin_mismatch,pins[key]?.label),color=muted)
        }
        TextButton({ ctx.prefs.edit().apply { for(k in titles.keys+"det") remove("pin.$k") }.apply() }) { Text(tr(R.string.cpu_only)) }
    } else if(ready) {
        for((chip,keys) in models.groupBy { plan.getValue(it) }) {
            Text(chip.label,Modifier.padding(top=10.dp),fontWeight=FontWeight.Bold,color=chipTint(chip))
            Text(keys.joinToString("  /  ",transform=::modelLabel),fontSize=14.sp)
        }
        if(plan.values.distinct().size<mode) Text(tr(R.string.fewer_chips),color=muted)
        TextButton({
            ctx.prefs.edit().apply { plan.forEach { (k,c)-> putString("pin.$k",c.name) } }.apply()
            manual()
        }) { Text(tr(R.string.custom_plan)) }
    } else {
        Text(tr(R.string.no_profile),color=muted)
    }
    if(ready && chips.size>1) {
        val costs=remember(times,mode,plan) {
            (1..if(mode==MANUAL) MANUAL else 3).filterNot { it==3 && Chip.HTP !in chips }.associateWith {
                laneTimes(times,if(it==mode) plan else route(times,it,emptyMap())).busiest()
            }
        }
        Text(tr(R.string.one_call),fontWeight=FontWeight.SemiBold)
        ComparisonBars(costs,mode)
        Text(tr(R.string.longest_queue),color=muted,fontSize=14.sp,lineHeight=20.sp)
    }
    Text(tr(R.string.wide_hint),Modifier.padding(vertical=8.dp),color=muted,fontSize=14.sp,lineHeight=20.sp)
}
