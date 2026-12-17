package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class ComputeTest {
    private val ms=mapOf(
        "clip" to mapOf(Chip.CPU to 18L,Chip.GPU to 8L),
        "mobile" to mapOf(Chip.CPU to 10L,Chip.HTP to 7L,Chip.GPU to 11L),
        "det" to mapOf(Chip.CPU to 4L,Chip.GPU to 6L,Chip.HTP to -1L)
    )
    @Test fun singleBest()=assertEquals(setOf(Chip.GPU),schedule(ms,1).values.toSet())
    @Test fun two()=assertEquals(2,schedule(ms,2).values.distinct().size)
    @Test fun three()=assertEquals(mapOf("clip" to Chip.GPU,"mobile" to Chip.HTP,"det" to Chip.CPU),schedule(ms,3))
    @Test fun fallback() {
        assertEquals(setOf(Chip.CPU,Chip.GPU),schedule(ms-"mobile",3).values.toSet())
        assertEquals(setOf(Chip.GPU),schedule(ms-"mobile"-"det",3).values.toSet())
    }
    @Test fun nnapiIsOpaque() {
        val times=ms.mapValues { mapOf(Chip.CPU to 5L,Chip.NNAPI to 3L) }
        assertEquals(setOf(Chip.CPU,Chip.NNAPI),schedule(times,3).values.toSet())
    }
    @Test fun portableDevices() {
        val portable=listOf(Chip.CPU,Chip.WEBGPU,Chip.NNAPI)
        for(soc in listOf("Google Tensor","MT6897","Samsung Exynos","unknown","QTI SM8735"))
            assertEquals(portable,candidateChips(soc,false,true,true))
        assertEquals(listOf(Chip.CPU),candidateChips("unknown",true,false,false))
        assertEquals(listOf(Chip.CPU,Chip.HTP,Chip.GPU),candidateChips("QTI SM8735",true,false,false))
        val rows=ms.mapValues { mapOf(Chip.CPU to 20L,Chip.NNAPI to 10L,Chip.WEBGPU to 5L) }
        assertEquals(setOf(Chip.WEBGPU),schedule(rows,1).values.toSet())
        assertEquals(setOf(Chip.WEBGPU,Chip.CPU),schedule(rows,3).values.toSet())
        assertEquals(30L,mapOf(Chip.CPU to 22L,Chip.WEBGPU to 10L,Chip.NNAPI to 20L).busiest())
        val failed=rows.mapValues { mapOf(Chip.CPU to 20L,Chip.NNAPI to -2L,Chip.WEBGPU to -3L) }
        for(m in 1..MANUAL) assertEquals(setOf(Chip.CPU),route(failed,m,mapOf("clip" to Chip.WEBGPU)).values.toSet())
        assertTrue(profileUses("""{"provider":"WebGpuExecutionProvider"}""",Chip.WEBGPU))
        assertFalse(profileUses("""{"provider":"CPUExecutionProvider"}""",Chip.WEBGPU))
    }
    @Test fun rejectNonFiniteDriverOutput() {
        val good=floatArrayOf(.3f,.4f)
        assertTrue(reliableOutput(good,good))
        assertFalse(reliableOutput(floatArrayOf(Float.NaN,1f),good))
        assertFalse(reliableOutput(FloatArray(2),good))
        assertFalse(reliableOutput(floatArrayOf(1f),good))
    }
    @Test fun profile() {
        assertTrue(profileUses("""{"args":{"provider" : "QNNExecutionProvider"}}""",Chip.HTP))
        assertFalse(profileUses("""{"name":"QNNExecutionProvider","provider":"CPUExecutionProvider"}""",Chip.GPU))
    }
}
