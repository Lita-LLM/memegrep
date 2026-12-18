package dev.memegrep

import org.junit.Assert.*
import org.junit.Test

class PowerTest {
    private val settings=Load(4,2,8,100,false)
    @Test fun savesBatteryOnStandard() {
        assertEquals(Load(2,1,2,400,true),settings.limitOnBattery(true,false,false,1))
        assertEquals(Load(2,1,2,400,true),settings.limitOnBattery(true,false,false,MANUAL))
        val gentle=Load(1,1,1,2000,false)
        assertEquals(gentle.copy(economical=true),gentle.limitOnBattery(true,false,false,1))
    }
    @Test fun userLimits() {
        assertEquals(settings,settings.limitOnBattery(false,false,false,1))
        assertEquals(settings,settings.limitOnBattery(true,true,false,1))
        assertEquals(settings,settings.limitOnBattery(true,false,true,1))
        for(speed in 2..3) assertEquals(settings,settings.limitOnBattery(true,false,false,speed))
    }
    @Test fun ignoresUnusableBatteryCounters() {
        assertNull(drainMah(90000,80000,59999,false))
        assertNull(drainMah(90000,80000,75000,true))
        assertNull(drainMah(90000,Int.MIN_VALUE,75000,false))
        assertNull(drainMah(90000,92000,75000,false))
        assertEquals(10.0,drainMah(90000,80000,75000,false)!!,.001)
    }
}
