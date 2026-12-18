package dev.memegrep

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

private val muted=Color(0xffadbfbf)
private val amber=Color(0xffffc47c)
private val tile=Color(0xff172427)

@Composable private fun Caption(text:String,color:Color=muted) {
    Text(text,color=color,fontSize=13.sp,lineHeight=18.sp)
}

@Composable private fun Bar(label:String,value:String,fraction:Float,tint:Color,selected:Boolean=false) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,color=tint,fontSize=14.sp,fontWeight=if(selected) FontWeight.Bold else FontWeight.Normal)
        Canvas(Modifier.weight(1f).height(8.dp)) {
            drawRect(Color.White.copy(.08f))
            if(fraction>0f) drawRect(tint, size=Size(size.width*fraction.coerceAtMost(1f),size.height))
        }
        Text(value,fontSize=14.sp,color=if(selected) tint else Color.White)
    }
}

@Composable internal fun ComparisonBars(costs:Map<Int,Long>,chosen:Int) {
    val peak=costs.values.max().coerceAtLeast(1)
    val best=costs.values.min()
    for((mode,time) in costs) {
        val name=speedNames[mode-1]+if(mode==chosen) " ✓" else ""
        Bar(name,ms(time)+tr(R.string.ms_suffix),time.toFloat()/peak,if(time==best) MaterialTheme.colorScheme.primary else muted,mode==chosen)
    }
}

@Composable internal fun BenchSection(raw:String) {
    val ctx=LocalContext.current
    var history by remember(ctx) { mutableStateOf<List<BenchPlan>?>(null) }
    LaunchedEffect(ctx,raw) {
        history=withContext(Dispatchers.IO) { ctx.plans(raw) }
    }
    val plans=history?:return
    if(plans.isEmpty()) {
        Caption(tr(R.string.no_results))
        return
    }
    var index by remember(plans) { mutableIntStateOf(0) }
    if(plans.size>1) Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        plans.forEachIndexed { i,p ->
            FilterChip(index==i,{ index=i },{ Text(speedNames[p.mode-1]+" · "+p.stamp()) })
        }
    }
    val p=plans[index]
    Text(speedNames[p.mode-1]+tr(R.string.plan_threads,p.threads,p.resolution),fontWeight=FontWeight.Bold)
    if(p.at==0L) Caption(tr(R.string.cached_plan))
    else Caption(p.stamp()+tr(R.string.plan_heat,p.heat)+if(p.charging) tr(R.string.powered) else tr(R.string.unplugged))
    val estimates=remember(p) { p.estimates() }
    if(estimates.isNotEmpty() && p.chips.size>1) {
        Column(Modifier.fillMaxWidth().background(tile,RoundedCornerShape(18.dp)).padding(14.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(tr(R.string.estimate),fontWeight=FontWeight.SemiBold)
            val costs=estimates.mapValues { it.value.busiest() }
            ComparisonBars(costs,p.mode)
            Caption(tr(R.string.estimate_hint))
            HorizontalDivider(color=muted.copy(.18f))
            val loads=estimates.getValue(p.mode)
            for((chip,time) in loads) Bar(chip.label,ms(time)+tr(R.string.ms_suffix),time.toFloat()/loads.values.max(),chipTint(chip))
            if(Chip.WEBGPU in loads && Chip.NNAPI in loads) Caption(tr(R.string.shared_driver))
            p.biggestTradeoff()?.let { Caption(it.description(),amber) }
            if(p.mode!=MANUAL && loads.size<p.mode) Caption(tr(R.string.lane_count,loads.size,p.mode))
        }
    }
    Text(tr(R.string.single_call),fontWeight=FontWeight.SemiBold)
    Caption(tr(R.string.timings_hint))
    for((k,row) in p.times) {
        val assigned=p.assigned.getValue(k)
        val peak=(row.values.maxOrNull()?:0L).coerceAtLeast(1L)
        Column(Modifier.fillMaxWidth().background(tile,RoundedCornerShape(16.dp)).padding(14.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(modelLabel(k),fontWeight=FontWeight.SemiBold)
            for(c in p.chips) {
                val ns=row[c]
                val label=c.label+if(c==assigned) " ✓" else ""
                if(ns!=null && ns>0) Bar(label,ms(ns),ns.toFloat()/peak,chipTint(c),c==assigned)
                else Caption("$label · "+failure(ns),if(ns==FALLBACK) amber else muted)
            }
        }
    }
}
