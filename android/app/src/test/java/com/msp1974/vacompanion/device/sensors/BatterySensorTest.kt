package com.msp1974.vacompanion.device.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatterySensorTest {
    @Test
    fun readsTenthsOfADegree() {
        assertEquals(43.7f, BatterySensor.celsius(437)!!, 0.001f)
        assertEquals(-5f, BatterySensor.celsius(-50)!!, 0.001f)
    }

    @Test
    fun saysNothingWhenItIsNotMeasured() {
        assertNull(BatterySensor.celsius(Int.MIN_VALUE))
        assertNull(BatterySensor.celsius(0))
        assertFalse(BatterySensor.worthTelling(null, 30f, 3_600_000))
        assertFalse("battery_temperature" in BatteryState(hasBattery = true).toMap())
    }

    @Test
    fun tellsEveryHalfDegreeOrTenMinutes() {
        assertTrue(BatterySensor.worthTelling(30f, null, 0))
        assertFalse(BatterySensor.worthTelling(30.4f, 30f, 60_000))
        assertTrue(BatterySensor.worthTelling(30.5f, 30f, 0))
        assertTrue(BatterySensor.worthTelling(29.5f, 30f, 0))
        assertTrue(BatterySensor.worthTelling(30f, 30f, 600_000))
    }

    @Test
    fun goesWithItsOwnName() {
        val map = BatteryState(hasBattery = true, level = 80f, temperature = 43.5f).toMap()
        assertEquals(43.5f, map["battery_temperature"])
        assertFalse("temperature" in map)
    }
}
