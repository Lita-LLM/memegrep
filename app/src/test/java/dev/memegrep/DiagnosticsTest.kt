package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class DiagnosticsTest {
    // Synthetic timings. Re-evaluate every policy on the same input.
    private fun row(cpu:Long,gpu:Long,npu:Long=-1)=mapOf(
        Chip.CPU to cpu*100000,Chip.GPU to gpu*100000,Chip.HTP to if(npu>0) npu*100000 else npu)
    private val table=mapOf(
        "clip" to row(200,900,3000),"eslav" to row(200,100),"cyrillic" to row(200,100),
        "siglip" to row(800,3400),"mobile" to row(700,2200),"det" to row(800,400,NO_OPS)
    )
    private val plan=BenchPlan(1000,3,4,640,listOf(Chip.CPU,Chip.GPU,Chip.HTP),table,schedule(table,3))

    @Test fun estimatesMatchReportedNumbersAndKeepFailedChipsSeparate() {
        assertEquals(listOf("290.0","150.0","300.0"),plan.estimates().values.map { ms(it.values.max()) })
        assertEquals("15.0",plan.biggestTradeoff()!!.ratio)
        assertEquals(NO_OPS, plan.times.getValue("det")[Chip.HTP])
        assertTrue(plan.copy(times=table.mapValues { it.value-Chip.GPU }).estimates().isEmpty())
    }

    @Test fun onlyKeepFourDistinctRecentPlansAndIgnoreLegacyText() {
        var raw="старый отчёт · private/path"
        assertTrue(BenchPlan.read(raw).isEmpty())
        for(i in 1..6) raw=plan.copy(threads=i).save(raw)
        assertFalse(raw.contains("private"))
        assertEquals(listOf(6,5,4,3),BenchPlan.read(raw).map { it.threads })
        assertEquals(raw,plan.copy(at=3333,threads=6,heat=3,charging=true).save(raw))
        assertEquals(plan,BenchPlan.read(raw)[2])
        assertTrue(BenchPlan.read(raw.replace("clip","secret")).isEmpty())
        assertTrue(BenchPlan.read("[").isEmpty())
    }

    @Test fun manualUnmeasuredAndClassicProfiles() {
        val partial=BenchPlan(0,MANUAL,1,640,listOf(Chip.CPU),mapOf("clip" to emptyMap()),mapOf("clip" to Chip.CPU))
        assertTrue(partial.estimates().isEmpty())
        assertEquals(partial,BenchPlan.read(partial.save("")).single())
        val classic=partial.copy(chips=listOf(Chip.CPU,Chip.NNAPI),times=mapOf("clip" to mapOf(Chip.CPU to 500L,Chip.NNAPI to 200L)))
        assertEquals(200L,classic.estimates()[1]!![Chip.NNAPI])
        assertEquals(500L,classic.estimates()[MANUAL]!![Chip.CPU])
    }

    @Test fun indexingCounterIncludesSimultaneousProvidersAndClearsOnFailure() {
        val run=OnnxRun(plan.assigned,plan.mode,Load(4,2,2,100,false))
        assertFalse(run.executing)
        assertThrows(IllegalStateException::class.java) {
            run.measure(Chip.CPU,"mobile") {
                run.measure(Chip.GPU,"det") { assertTrue(run.executing) }
                assertTrue(run.executing)
                error("secret")
            }
        }
        assertFalse(run.executing)
        assertFalse(run.snapshot().toString().contains("secret"))
    }
}
