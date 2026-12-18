package dev.memegrep

// Retain one local indexing run, without tensors, media, model sessions or Android context.
internal object Pulse {
    @Volatile var latest:OnnxRun?=null
}

internal data class Calls(val active:Int,val completed:Int,val elapsedNs:Long)
internal data class Lane(val occupiedNs:Long,val models:Map<String,Calls>)
internal data class RunSnapshot(
    val elapsedNs:Long,val overlapNs:Long,val running:Boolean,
    val lanes:Map<Chip,Lane>,val fallbacks:Map<String,Chip>
)

internal class OnnxRun(
    val plan:Map<String,Chip>,val mode:Int,val load:Load,
    private val nanos:()->Long=System::nanoTime
) {
    private class Counter {
        var active=0
        var completed=0
        var elapsed=0L
    }
    private class Track {
        var active=0
        var occupied=0L
        val calls=mutableMapOf<String,Counter>()
    }
    private val lanes=Chip.entries.associateWith { Track() }
    private val fallbacks=mutableMapOf<String,Chip>()
    private val start=nanos()
    private var last=start
    private var overlap=0L
    private var running=true
    @Volatile private var activeCalls=0
    val executing get()=activeCalls>0

    // Integrate the union of intervals. Concurrent files on CPU must not double-count time.
    private fun tick():Long {
        if(running) {
            val now=nanos()
            val dt=now-last
            var count=0
            for(lane in lanes.values) if(lane.active>0) {
                lane.occupied+=dt
                count++
            }
            if(count>=2) overlap+=dt
            last=now
        }
        return last
    }
    @Synchronized fun snapshot():RunSnapshot {
        tick()
        return RunSnapshot(last-start,overlap,running,lanes.mapValues { (_,l)->
            Lane(l.occupied,l.calls.mapValues { (_,c)-> Calls(c.active,c.completed,c.elapsed) })
        },fallbacks.toMap())
    }
    @Synchronized fun finish() { tick(); running=false }
    @Synchronized fun fallback(k:String,chip:Chip) { fallbacks[k]=chip }

    fun <T> measure(chip:Chip,k:String,block:()->T):T {
        val lane=lanes.getValue(chip)
        val counter:Counter
        val begin:Long
        synchronized(this) {
            counter=lane.calls.getOrPut(k) { Counter() }
            begin=tick()
            lane.active++
            activeCalls++
            counter.active++
        }
        var ok=false
        try {
            return block().also { ok=true }
        } finally {
            synchronized(this) {
                val end=tick()
                lane.active--
                activeCalls--
                counter.active--
                if(ok) {
                    counter.completed++
                    counter.elapsed+=end-begin
                }
            }
        }
    }
}
