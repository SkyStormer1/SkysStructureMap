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

    @Test
    fun everythingSavedLeavesNothingToFly() {
        val all = HashMap<Long, IntArray>()
        for (x in -3..3) for (z in -3..3) all[cellKey(x, z)] = IntArray(1024) { 5 }
        assertEquals(0, GhastPilot.lanes(OVERWORLD, all, bounds, null, 8, 0.0, 0.0).size)
    }
}
