package com.mobiledivecontrol.ui.components

import com.mobiledivecontrol.core.FRESHWATER_KPA_PER_METER
import com.mobiledivecontrol.core.HousingSealTransitions.Location
import com.mobiledivecontrol.core.HousingSealTransitions.Observation
import com.mobiledivecontrol.core.HousingSealTransitions.Vacuum
import com.mobiledivecontrol.core.STANDARD_SURFACE_PRESSURE_KPA
import com.mobiledivecontrol.core.SafetyState
import com.mobiledivecontrol.core.SealMonitor
import com.mobiledivecontrol.core.SealReading
import com.mobiledivecontrol.core.SealState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The VACUUM reading is the housing's own vacuum: an app restart must not move it, and depth must not either. */
class VacuumReadoutTest {
    /** The hold as the seal monitor saved it: pumped from 103.6 kPa down to 82.3 kPa. */
    private val savedHold = SealReading(Observation(Location.Surface, Vacuum.Stable), 21.3, 0.0, 1L, 103.6)

    private fun waterAt(depthM: Double) = STANDARD_SURFACE_PRESSURE_KPA + depthM * FRESHWATER_KPA_PER_METER

    /** An app restart during the hold: the state machine adopted it, nothing was captured, the monitor's memory came back. */
    private fun restarted(waterKpa: Double, location: Location) = SafetyState(sealState = SealState.Passed,
        barometricPressureKpa = 82.3, waterPressureKpa = waterKpa, sealMonitor = SealMonitor(last = savedHold, location = location))

    @Test fun `a restart during a hold leaves the reading where it was`() {
        val pumped = restarted(101.2, Location.Surface).copy(surfaceAmbientKpa = 103.6)
        assertEquals(21.3, vacuumReadout(pumped)!!.kpa, 1e-9)
        assertEquals(21.3, vacuumReadout(restarted(101.2, Location.Surface))!!.kpa, 1e-9)
        // Before the first reading after the restart is classified, the saved hold is still a snapshot.
        val waiting = restarted(101.2, Location.Surface).copy(sealMonitor = SealMonitor(snapshot = savedHold))
        assertEquals(21.3, vacuumReadout(waiting)!!.kpa, 1e-9)
        assertTrue(vacuumReadout(waiting)!!.passed)
    }

    @Test fun `the reading does not move with depth`() {
        // The report: a simulated 14.0 m read as -156.3 kPa after the lab build was reinstalled.
        assertEquals(21.3, vacuumReadout(restarted(waterAt(14.0), Location.Underwater))!!.kpa, 1e-9)
        for (tenths in 0..900) { // 0 to 90 m, the range Depth Lab can set
            val depth = tenths / 10.0
            val location = if (depth > 0.5) Location.Underwater else Location.Surface
            assertEquals(21.3, vacuumReadout(restarted(waterAt(depth), location))!!.kpa, 1e-9, "at $depth m")
        }
    }

    @Test fun `with nothing saved the water sensor is the reference only at a confirmed surface`() {
        val adopted = SafetyState(sealState = SealState.LeakMonitoring, barometricPressureKpa = 82.3, waterPressureKpa = 101.2,
            sealMonitor = SealMonitor(location = Location.Surface))
        assertEquals(18.9, vacuumReadout(adopted)!!.kpa, 1e-9)
        assertFalse(vacuumReadout(adopted)!!.passed)
        val seaLevel = STANDARD_SURFACE_PRESSURE_KPA - 82.3
        assertEquals(seaLevel, vacuumReadout(adopted.copy(sealMonitor = SealMonitor()))!!.kpa, 1e-9)
        assertEquals(seaLevel, vacuumReadout(adopted.copy(waterPressureKpa = waterAt(14.0),
            sealMonitor = SealMonitor(location = Location.Underwater)))!!.kpa, 1e-9)
    }

    @Test fun `an unsealed housing under water shows no vacuum`() {
        // Air at one atmosphere inside, 14 m of water outside: nothing was pulled, so there is no number to show.
        assertNull(vacuumReadout(SafetyState(sealState = SealState.LeakMonitoring, barometricPressureKpa = 101.3,
            waterPressureKpa = waterAt(14.0), sealMonitor = SealMonitor(location = Location.Underwater))))
    }

    @Test fun `only the four holding stages show a reading, as before`() {
        val holding = setOf(SealState.MotorStopping, SealState.WaitingForCoverClosed, SealState.LeakMonitoring, SealState.Passed)
        for (state in SealState.entries) for (baro in listOf(30.0, 82.3, 103.0, 103.1, 103.2, 103.6, 110.0, Double.NaN)) {
            val readout = vacuumReadout(restarted(101.2, Location.Surface).copy(sealState = state, barometricPressureKpa = baro))
            assertEquals(state in holding && 103.6 - baro > 0.5, readout != null, "$state at $baro kPa")
            if (readout != null) {
                assertEquals(103.6 - baro, readout.kpa, 1e-9)
                assertEquals(state == SealState.Passed, readout.passed)
            }
        }
    }

    @Test fun `the reading still needs an engaged seal and a barometer`() {
        val held = restarted(101.2, Location.Surface)
        assertNull(vacuumReadout(held.copy(barometricPressureKpa = null)))
        assertNull(vacuumReadout(held.copy(sealState = SealState.Unknown)))
        assertNull(vacuumReadout(held.copy(barometricPressureKpa = 103.4))) // within 0.5 kPa of the reference
        assertFalse(vacuumReadout(held.copy(sealState = SealState.LeakMonitoring))!!.passed)
    }
}
