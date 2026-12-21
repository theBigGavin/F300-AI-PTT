package com.f300.aiptt

import com.f300.aiptt.piperstream.ThermalGovernor
import com.f300.aiptt.piperstream.ThermalGovernor.Action
import com.f300.aiptt.piperstream.ThermalGovernor.Level
import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalGovernorTest {
    private val governor = ThermalGovernor()
    private fun reading(cpu: Double, battery: Double = 20.0) = ThermalGovernor.Reading.valid(cpu, battery)

    @Test
    fun defaultsAreCalibratedToT2ObservedSensorBand() {
        val thresholds = ThermalGovernor.Thresholds.defaults()
        assertEquals(50.5, thresholds.warmCpuC, 0.0)
        assertEquals(51.0, thresholds.hotCpuC, 0.0)
        assertEquals(51.5, thresholds.criticalCpuC, 0.0)
        assertEquals(0.3, thresholds.cpuHysteresisC, 0.0)
        // P3 final T2 calibration: the 50.5/51.0/51.5 ladder is reachable on real hardware
        // (real stress probe observed NORMAL->WARM->HOT->CRITICAL) and is a candidate kill
        // switch. Normal TTS can exceed it, mainly while production OfflineTts fallback runs;
        // that baseline path is protected and is never aborted by this governor.
        assertEquals(40.0, thresholds.warmBatteryC, 0.0)
        assertEquals(43.0, thresholds.hotBatteryC, 0.0)
        assertEquals(46.0, thresholds.criticalBatteryC, 0.0)
    }

    @Test
    fun levelsMapToAllowFallbackAndAbort() {
        assertEquals(Level.NORMAL, governor.observe(reading(50.49)))
        assertEquals(Action.ALLOW, ThermalGovernor.actionFor(Level.NORMAL))
        assertEquals(Level.WARM, governor.observe(reading(50.5)))
        assertEquals(Action.ALLOW, ThermalGovernor.actionFor(Level.WARM))
        assertEquals(Level.HOT, governor.observe(reading(51.0)))
        assertEquals(Action.FALLBACK, ThermalGovernor.actionFor(Level.HOT))
        assertEquals(Level.CRITICAL, governor.observe(reading(51.5)))
        assertEquals(Action.ABORT, ThermalGovernor.actionFor(Level.CRITICAL))
    }

    @Test
    fun hysteresisPreventsChatterOnBothSidesOfEachThreshold() {
        assertEquals(Level.HOT, governor.observe(reading(51.2)))
        assertEquals(Level.HOT, governor.observe(reading(50.9)))
        assertEquals(Level.HOT, governor.observe(reading(50.7)))
        assertEquals(Level.WARM, governor.observe(reading(50.6)))
        assertEquals(Level.WARM, governor.observe(reading(50.3)))
        assertEquals(Level.NORMAL, governor.observe(reading(50.1)))
    }

    @Test
    fun invalidReadingsHoldLastValidState() {
        assertEquals(Level.HOT, governor.observe(reading(51.2)))
        assertEquals(Level.HOT, governor.observe(ThermalGovernor.Reading.invalid()))
        assertEquals(Level.HOT, governor.observe(reading(Double.NaN, 20.0)))
        assertEquals(Level.HOT, governor.observe(reading(30.0, Double.NaN)))
    }

    @Test
    fun batterySensorCanStillEscalateIndependently() {
        assertEquals(Level.WARM, governor.observe(reading(40.0, 41.0)))
        assertEquals(Level.HOT, governor.observe(reading(40.0, 44.0)))
        assertEquals(Level.CRITICAL, governor.observe(reading(40.0, 46.0)))
    }
}
