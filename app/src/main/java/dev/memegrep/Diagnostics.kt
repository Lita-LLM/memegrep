package dev.memegrep

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun BenchPlan.stamp()=if(at==0L) tr(R.string.cached) else SimpleDateFormat("dd.MM HH:mm",Locale.ROOT).format(Date(at))

// Use only numeric timings. Old free-form status lines cannot be localized reliably.
internal fun Context.plans(raw:String):List<BenchPlan> {
    val saved=BenchPlan.read(raw)
    if(saved.isNotEmpty()) return saved
    val keys=localKeys(indexKeys())
    val chips=availableChips()
    val threads=load().threads
    val res=num("resolution",640)
    val times=Calibration(this,threads,res).cached(keys,chips)
    if(times.values.none { row->row.values.any { it>0 } }) return emptyList()
    val mode=speedMode()
    return listOf(BenchPlan(0L,mode,threads,res,chips,times,route(times,mode,pins(keys))))
}
