package com.example.ibizacustommap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardSimulatorTest {

    @Test
    fun siempreMarcaModoSimulacion() {
        assertEquals(LinkState.SIMULATION, DashboardSimulator.at(0f).link)
        assertEquals(LinkState.SIMULATION, DashboardSimulator.at(37.2f).link)
    }

    @Test
    fun valoresDentroDeRangoFisicoRazonable() {
        for (tick in 0..200) {
            val s = DashboardSimulator.at(tick * 0.1f)
            assertTrue("speedKmh=${s.speedKmh}", s.speedKmh in 0f..200f)
            assertTrue("oilTemp=${s.oilTemp}", s.oilTemp in 0f..150f)
            assertTrue("throttlePercent=${s.throttlePercent}", s.throttlePercent in 0f..100f)
            assertTrue("engineLoad=${s.engineLoad}", s.engineLoad in 0f..100f)
            assertTrue("rpm=${s.rpm}", s.rpm in 0f..RpmScale.MAX_RPM)
            assertTrue("lambda=${s.lambda}", s.lambda in 0.7f..1.2f)
            assertTrue("ignitionTiming=${s.ignitionTiming}", s.ignitionTiming in -10f..45f)
            assertTrue(listOf("N", "1", "2", "3", "4", "5").contains(s.gearDisplay))
        }
    }

    @Test
    fun nuncaDevuelveNanEnLosCamposQueRenderizaComoNumero() {
        val s = DashboardSimulator.at(12.3f)
        assertTrue(!s.speedKmh.isNaN())
        assertTrue(!s.oilTemp.isNaN())
        assertTrue(!s.turboPressure.isNaN())
        assertTrue(!s.intakeTemp.isNaN())
        assertTrue(!s.throttlePercent.isNaN())
        assertTrue(!s.lambda.isNaN())
        assertTrue(!s.engineLoad.isNaN())
        assertTrue(!s.gForce.isNaN())
        assertTrue(!s.ignitionTiming.isNaN())
    }

    @Test
    fun simulacionRapidaCambiaCadaFrameYRecorreCifras() {
        val frames = (0 until 60).map { DashboardSimulator.fast(it * 0.05f) }
        // Cambia en cada frame (paso de 0.05, como la vista previa).
        for (k in 1 until frames.size) assertTrue("frame $k", frames[k].speedKmh != frames[k - 1].speedKmh)
        // Recorre números de 1, 2 y 3 cifras y negativos.
        assertTrue(frames.any { it.speedKmh < 10f } && frames.any { it.speedKmh >= 100f })
        assertTrue(frames.any { it.turboPressure < 0f })
        assertTrue(frames.any { it.rangeKm >= 1000f })
        for (s in frames) {
            assertEquals(LinkState.SIMULATION, s.link)
            assertTrue("speed=${s.speedKmh}", s.speedKmh in 0f..199f)
            assertTrue("rpm=${s.rpm}", s.rpm in 0f..RpmScale.MAX_RPM)
            assertTrue("pedal=${s.throttlePercent}", s.throttlePercent in 0f..100f)
        }
    }
}
