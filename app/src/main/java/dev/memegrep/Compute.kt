package dev.memegrep

enum class Chip(val label:String) { CPU("CPU"), GPU("GPU"), HTP("NPU"), NNAPI("NNAPI"), WEBGPU("WebGPU") }

const val MANUAL = 4
val speedNames get()=listOf(tr(R.string.standard),tr(R.string.fast),tr(R.string.turbo),tr(R.string.manual))

fun localKeys(keys:List<String>) = keys.filter { it in visual || it in readers } +
    if(keys.any { it in readers }) listOf("det") else emptyList()

typealias Timings = Map<String,Map<Chip,Long>>

// A manual selection never overrides an absent/failed test. CPU needs no calibration.
fun route(times:Timings,mode:Int,pins:Map<String,Chip>):Map<String,Chip> {
    if(mode==MANUAL) return times.mapValues { (k,row) ->
        pins[k]?.takeIf { (row[it] ?: 0)>0 } ?: Chip.CPU
    }
    return schedule(times,mode).ifEmpty { times.keys.associateWith { Chip.CPU } }
}

fun laneTimes(times:Timings,plan:Map<String,Chip>):Map<Chip,Long> =
    plan.keys.groupBy { plan.getValue(it) }.mapValues { (chip,keys) ->
        keys.sumOf { times.getValue(it).getValue(chip) }
    }

// Manual assignments can share the portable queue. Count their combined time.
internal fun Map<Chip,Long>.busiest():Long = maxOf(values.maxOrNull() ?: 0L,
    getOrDefault(Chip.WEBGPU,0L)+getOrDefault(Chip.NNAPI,0L))

/** Enumerate valid assignments to minimize the busiest lane.
 * NNAPI is a compatibility route. The driver may pick any accelerator. */
fun schedule(times:Map<String,Map<Chip,Long>>,requested:Int):Map<String,Chip> {
    val keys=times.keys.toList()
    val work=mutableMapOf<String,Chip>()
    val loads=LongArray(Chip.entries.size)
    var best=emptyMap<String,Chip>()
    var bestCost=Long.MAX_VALUE
    var bestTotal=Long.MAX_VALUE
    var lanes=0
    fun choose(i:Int) {
        // Once we can use all requested lanes, adding work cannot improve
        // a partial assignment that already exceeds the best time.
        if(lanes==requested && loads.max()>bestCost) return
        if(i==keys.size) {
            val used=loads.count { it>0 }
            val cost=loads.max()
            val total=loads.sum()
            if(used>lanes || used==lanes && (cost<bestCost || cost==bestCost && total<bestTotal)) {
                bestTotal=total
                lanes=used
                bestCost=cost
                best=work.toMap()
            }
            return
        }
        val k=keys[i]
        for((chip,nanos) in times.getValue(k)) {
            if(nanos<=0) continue
            // NNAPI can route work to the same GPU. Never count it as a third
            // physical device, or submit both providers concurrently in auto mode.
            if(chip==Chip.NNAPI && loads[Chip.WEBGPU.ordinal]>0 ||
                chip==Chip.WEBGPU && loads[Chip.NNAPI.ordinal]>0) continue
            val slot=chip.ordinal
            if(loads[slot]==0L && loads.count { it>0 }>=requested) continue
            work[k]=chip
            loads[slot]+=nanos
            choose(i+1)
            loads[slot]-=nanos
        }
    }
    choose(0)
    return best
}

fun inputSize(k:String,resolution:Int)=when(k) {
    "det" -> resolution to resolution
    in readers -> 320 to 48
    else -> imageSide(k) to imageSide(k)
}

fun dimensions(k:String,resolution:Int):Map<String,Long> {
    val (w,h)=inputSize(k,resolution)
    return when(k) {
        in visual -> mapOf("batch_size" to 1L,"num_channels" to 3L,"height" to h.toLong(),"width" to w.toLong())
        "det" -> mapOf("DynamicDimension.0" to 1L,"DynamicDimension.1" to h.toLong(),"DynamicDimension.2" to w.toLong())
        else -> mapOf("DynamicDimension.0" to 1L,"DynamicDimension.1" to w.toLong())
    }
}

fun profileUses(line:String,chip:Chip):Boolean {
    val name=when(chip) {
        Chip.HTP, Chip.GPU -> "QNNExecutionProvider"
        Chip.NNAPI -> "NnapiExecutionProvider"
        Chip.WEBGPU -> "WebGpuExecutionProvider"
        Chip.CPU -> "CPUExecutionProvider"
    }
    return Regex(""""provider"\s*:\s*"$name"""").containsMatchIn(line)
}

internal fun candidateChips(soc:String, qnn:Boolean, webGpu:Boolean, nnapi:Boolean):List<Chip> = buildList {
    add(Chip.CPU)
    if(qnn && listOf("qualcomm","qcom","snapdragon","qti").any { soc.contains(it,ignoreCase=true) }) {
        add(Chip.HTP)
        add(Chip.GPU)
    } else {
        if(webGpu) add(Chip.WEBGPU)
        if(nnapi) add(Chip.NNAPI)
    }
}

internal fun reliableOutput(actual:FloatArray, expected:FloatArray):Boolean {
    if(actual.isEmpty() || actual.size!=expected.size) return false
    val similarity=try { actual.copyOf().unit().cosine(expected.copyOf().unit()) }
    catch(_:IllegalArgumentException) { return false }
    return similarity.isFinite() && similarity>=.98f
}
