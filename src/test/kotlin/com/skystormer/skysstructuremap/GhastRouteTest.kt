package com.skystormer.skysstructuremap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.concurrent.CancellationException

/** The ghast's route worked out from what Bobby has saved ([GhastPilot.lanes]). */
class GhastRouteTest {

    private val bounds = intArrayOf(-1000, 1000, -1000, 1000)

    @Test
    fun oneNoLongerWantedIsLetGoOfAtOnce() {
        var asked = 0
        val started = System.currentTimeMillis()
        assertThrows(CancellationException::class.java) {
            GhastPilot.lanes(OVERWORLD, emptyMap(), bounds, null, 8, 0.0, 0.0) { ++asked < 130 }
        }
        assert(System.currentTimeMillis() - started < 10_000) { "it searches for half a minute otherwise" }
    }

    /** The chunks along the border are flown to from inside it. */
    @Test
    fun noPointIsOutsideTheBorder() {
        val all = HashMap<Long, IntArray>()
        for (x in -3..3) for (z in -3..3) all[cellKey(x, z)] = IntArray(1024) { 5 }
        // The chunk in the corner is missing.
        all.getValue(cellKey(-2, -2))[(-63 and 31) + (-63 and 31) * 32] = 0
        val route = GhastPilot.lanes(OVERWORLD, all, bounds, null, 8, 0.0, 0.0)
        assert(route.size > 0)
        for (i in 0 until route.size) assert(route.x(i) in -1000.0..1000.0 && route.z(i) in -1000.0..1000.0) { "${route.x(i)}, ${route.z(i)}" }
    }

    @Test
    fun everythingSavedLeavesNothingToFly() {
        val all = HashMap<Long, IntArray>()
        for (x in -3..3) for (z in -3..3) all[cellKey(x, z)] = IntArray(1024) { 5 }
        assertEquals(0, GhastPilot.lanes(OVERWORLD, all, bounds, null, 8, 0.0, 0.0).size)
    }
}
