package dev.memegrep

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal fun ms(ns:Long)=String.format(Locale.ROOT,"%.1f",ns/1e6)

// Positive values are nanoseconds. Persist only fixed reason codes, never a driver message.
internal const val INTERRUPTED = -2L
internal const val NO_OPS = -3L
internal const val MISMATCH = -4L
internal const val DRIVER = -5L
internal const val FALLBACK = -6L
internal const val OPEN_FAILED = -7L

internal fun failure(value:Long?)=when(value) {
    null -> tr(R.string.unmeasured)
    INTERRUPTED -> tr(R.string.interrupted)
    NO_OPS -> tr(R.string.no_ops)
    MISMATCH -> tr(R.string.mismatch)
    DRIVER -> tr(R.string.driver)
    FALLBACK -> tr(R.string.index_error)
    OPEN_FAILED -> tr(R.string.open_failure)
    else -> tr(R.string.not_passed)
}

internal data class BenchPlan(
    val at:Long, val mode:Int, val threads:Int, val resolution:Int,
    val chips:List<Chip>, val times:Timings, val assigned:Map<String,Chip>,
    val heat:Int=-1, val charging:Boolean=false
) {
    val measured get()=times.isNotEmpty() && times.values.all { row ->
        (row[Chip.CPU]?:0)>0 && row.keys.containsAll(chips)
    }

    // Compare every route against the SAME matrix. No extra probes or loading models.
    fun estimates():Map<Int,Map<Chip,Long>> {
        if(!measured) return emptyMap()
        return (1..if(mode==MANUAL) MANUAL else 3).filterNot { it==3 && Chip.HTP !in chips && mode!=3 }.associateWith { m ->
            laneTimes(times,if(m==mode) assigned else route(times,m,emptyMap()))
        }
    }

    data class Tradeoff(val model:String,val used:Chip,val duration:Long,val best:Chip,val ratio:String) {
        fun description()=tr(R.string.tradeoff,modelLabel(model),used.label,ms(duration),best.label,ratio)
    }

    fun biggestTradeoff():Tradeoff? {
        val k=assigned.keys.maxByOrNull { key ->
            val row=times.getValue(key)
            (row[assigned[key]]?:0)-(row.values.filter { it>0 }.minOrNull()?:0)
        }?:return null
        val row=times.getValue(k)
        val best=row.filterValues { it>0 }.minByOrNull { it.value }?:return null
        val used=assigned.getValue(k)
        val duration=row[used]?:return null
        if(duration<=best.value) return null
        val ratio=String.format(Locale.ROOT,"%.1f",duration.toDouble()/best.value)
        return Tradeoff(k,used,duration,best.key,ratio)
    }

    private fun json()=JSONObject().apply {
        put("at",at)
        put("mode",mode)
        put("threads",threads)
        put("resolution",resolution)
        put("heat",heat)
        put("power",charging)
        put("chips",JSONArray(chips.map { it.name }))
        put("models",JSONArray(times.map { (k,row) ->
            JSONObject().apply {
                put("key",k)
                put("choice",assigned.getValue(k).name)
                for((chip,value) in row) put(chip.name,value)
            }
        }))
    }

    fun save(previous:String):String {
        val old=read(previous)
        // A cached plan can be used for hundreds of batches. Keep its original test time.
        val first=old.firstOrNull()
        if(first!=null && first.copy(at=at,heat=heat,charging=charging)==this) return previous
        return JSONArray((listOf(this)+old.take(3)).map { it.json() }).toString()
    }

    companion object {
        fun read(raw:String):List<BenchPlan> {
            if(!raw.startsWith("[")) return emptyList()
            return try {
                val list=JSONArray(raw)
                List(minOf(4,list.length())) { index ->
                    val obj=list.getJSONObject(index)
                    val chipList=obj.getJSONArray("chips")
                    val chips=List(chipList.length()) { Chip.valueOf(chipList.getString(it)) }
                    require(Chip.CPU in chips && chips.size==chips.distinct().size)
                    val models=obj.getJSONArray("models")
                    val times=linkedMapOf<String,Map<Chip,Long>>()
                    val choices=linkedMapOf<String,Chip>()
                    require(models.length() in 1..(visual.size+readers.size+1))
                    for(i in 0 until models.length()) {
                        val row=models.getJSONObject(i)
                        val k=row.getString("key")
                        require(k in visual || k in readers || k=="det")
                        times[k]=chips.filter { row.has(it.name) }.associateWith { row.getLong(it.name) }
                        val chosen=Chip.valueOf(row.getString("choice"))
                        require(chosen==Chip.CPU || (times.getValue(k)[chosen]?:0)>0)
                        choices[k]=chosen
                    }
                    val mode=obj.getInt("mode")
                    require(mode in 1..MANUAL)
                    BenchPlan(obj.getLong("at"),mode,obj.getInt("threads"),obj.getInt("resolution"),
                        chips,times,choices,obj.getInt("heat"),obj.getBoolean("power"))
                }
            } catch(_:Exception) { emptyList() } // 0.3.1 stored a localized description.
        }
    }
}
