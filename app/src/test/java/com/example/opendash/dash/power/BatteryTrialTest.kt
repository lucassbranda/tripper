package com.example.opendash.dash.power
import org.junit.Assert.*
import org.junit.Test
class BatteryTrialTest {
    private val p=TrialProfile(8,4,false)
    @Test fun rateNormalizesToHour() {
        val t=BatteryTrial.measure(p,BatterySample(90.0,false),BatterySample(87.0,false),1_800_000L)!!
        assertEquals(6.0,t.percentPerHour,1e-9)
        assertEquals(30.0,t.minutes,1e-9)
    }
    @Test fun rejectsChargingOrShortSample() {
        assertNull(BatteryTrial.measure(p,BatterySample(90.0,false),BatterySample(89.0,true),1_800_000L))
        assertNull(BatteryTrial.measure(p,BatterySample(90.0,false),BatterySample(89.0,false),599_999L))
        assertNull(BatteryTrial.measure(p,BatterySample(90.0,false),BatterySample(91.0,false),1_800_000L))
    }
}
