package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class OnnxRunTest {
    private var now=10L
    private val run=OnnxRun(emptyMap(),2,Load(2,2,2,0,false)) { now }

    @Test fun measuresUnionAndParallelTimeWithoutCountingSameLaneTwice() {
        run.measure(Chip.CPU,"clip") {
            now+=2
            run.measure(Chip.CPU,"clip") {
                now+=3
                assertEquals(2,run.snapshot().lanes.getValue(Chip.CPU).models.getValue("clip").active)
                run.measure(Chip.GPU,"det") {
                    now+=4
                    assertEquals(4L,run.snapshot().overlapNs)
                    run.measure(Chip.HTP,"mobile") { now+=2 }
                }
            }
            now+=1
        }
        now+=2
        run.finish()
        now+=100
        val s=run.snapshot()
        assertFalse(s.running)
        assertEquals(14L,s.elapsedNs)
        assertEquals(6L,s.overlapNs)
        assertEquals(12L,s.lanes.getValue(Chip.CPU).occupiedNs)
        assertEquals(Calls(0,2,21),s.lanes.getValue(Chip.CPU).models["clip"])
        assertEquals(6L,s.lanes.getValue(Chip.GPU).occupiedNs)
    }

    @Test fun failedCallsReleaseTheirLaneAndAreExcludedFromMean() {
        assertThrows(IllegalStateException::class.java) {
            run.measure(Chip.GPU,"det") { now+=7; error("driver failure") }
        }
        run.fallback("det",Chip.GPU)
        run.measure(Chip.CPU,"det") { now+=10 }
        val s=run.snapshot()
        assertEquals(0L,s.overlapNs)
        assertEquals(Chip.GPU,s.fallbacks["det"])
        assertEquals(Calls(0,0,0),s.lanes.getValue(Chip.GPU).models["det"])
        assertEquals(Calls(0,1,10),s.lanes.getValue(Chip.CPU).models["det"])
    }
}
