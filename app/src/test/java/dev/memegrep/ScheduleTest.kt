package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class ScheduleTest {
    // Synthetic relative timings.
    private fun row(cpu:Long,gpu:Long,npu:Long=-1L)=mapOf(Chip.CPU to cpu,Chip.HTP to npu,Chip.GPU to gpu)
    private val table=mapOf(
        "clip" to row(300,1000,3400),
        "eslav" to row(300,130),
        "cyrillic" to row(300,140),
        "siglip" to row(1300,3500),
        "mobile" to row(1100,2500),
        "det" to row(1300,400)
    )
    @Test fun compareProfiles() {
        val plans=(1..3).map { route(table,it,emptyMap()) }
        assertEquals(table.keys.associateWith { Chip.CPU },plans[0])
        assertEquals(table.keys.associateWith { if(it in listOf("siglip","mobile")) Chip.CPU else Chip.GPU },plans[1])
        assertEquals(table.keys.associateWith { when(it) {
            "clip"->Chip.HTP
            "det","eslav","cyrillic"->Chip.GPU
            else->Chip.CPU
        } },plans[2])
        assertEquals(listOf(4600L,2400L,3400L),plans.map { laneTimes(table,it).values.max() })
    }
    @Test fun fourThreadProfilesBalanceTwoQueuesWithoutForcingSlowNpu() {
        val first=mapOf(
            "clip" to row(260,980,3800),"eslav" to row(240,120),"cyrillic" to row(250,120),
            "siglip" to row(1000,3800),"mobile" to row(970,2200),"det" to row(1070,440)
        )
        val second=mapOf(
            "clip" to row(210,840,3100),"eslav" to row(230,120),"cyrillic" to row(230,120),
            "siglip" to row(800,3300),"mobile" to row(720,2200),"det" to row(830,420)
        )
        assertEquals(mapOf(Chip.CPU to 1970L,Chip.GPU to 1660L),laneTimes(first,schedule(first,2)))
        assertEquals(mapOf(Chip.CPU to 1520L,Chip.GPU to 1500L),laneTimes(second,schedule(second,2)))
        // Same 310 ms bottleneck as CPU OCR, but both readers are twice as fast on GPU.
        assertEquals(mapOf(Chip.CPU to 1520L,Chip.GPU to 660L,Chip.HTP to 3100L),laneTimes(second,schedule(second,3)))
    }
    @Test fun manualPinsRequirePassedTestAndNeverMoveOtherModels() {
        val pins=mapOf("eslav" to Chip.GPU,"mobile" to Chip.HTP,"clip" to Chip.HTP,"det" to Chip.NNAPI)
        val expected=table.keys.associateWith { Chip.CPU }
        assertEquals(expected+mapOf("eslav" to Chip.GPU,"clip" to Chip.HTP),route(table,MANUAL,pins))
        assertEquals(expected,route(table.mapValues { emptyMap() },MANUAL,pins))
        assertEquals(expected,route(table,MANUAL,emptyMap()))
        assertEquals(listOf("clip","eslav","cyrillic","det"),localKeys(listOf("clip","eslav","caption","cyrillic")))
    }
}
