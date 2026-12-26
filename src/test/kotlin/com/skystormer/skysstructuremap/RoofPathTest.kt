package com.skystormer.skysstructuremap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.math.floor

/** The way across the Nether's roof ([RoofPath]) keeps a block clear of every hole, whichever side of 0 it is on. */
class RoofPathTest {

    @BeforeEach
    fun fresh() = RoofPath.reset()

    /** Rides from [x], [z] to [toX], [toZ] a fifth of a block at a time, over a roof with [holes]; a horse, 0.7 to each side, never has one under it. */
    private fun ride(holes: Set<Pair<Int, Int>>, x: Double, z: Double, toX: Double, toZ: Double) {
        var atX = x
        var atZ = z
        for (tick in 0 until 2000) {
            if (Math.hypot(toX - atX, toZ - atZ) < 1) return
            val (aimX, aimZ) = checkNotNull(RoofPath.steer({ bx, bz -> (bx to bz) !in holes }, atX, atZ, toX, toZ, tick)) { "no way from $atX $atZ" }
            val far = Math.hypot(aimX - atX, aimZ - atZ).coerceAtLeast(1e-6)
            atX += (aimX - atX) / far * minOf(0.2, far)
            atZ += (aimZ - atZ) / far * minOf(0.2, far)
            for (dx in listOf(-0.9, 0.0, 0.9)) for (dz in listOf(-0.9, 0.0, 0.9)) {
                val under = floor(atX + dx).toInt() to floor(atZ + dz).toInt()
                assertTrue(under !in holes, "over a hole at $under from $atX, $atZ")
            }
        }
        error("never got there")
    }

    @Test
    fun aHoleIsPassedWithRoomOnEitherSideOfZero() {
        for ((sx, sz) in listOf(1 to 1, -1 to 1, 1 to -1, -1 to -1)) {
            val holes = (0..3).flatMap { a -> (-2..6).map { b -> sx * (20 + a) to sz * (10 + b) } }.toSet()
            RoofPath.reset()
            ride(holes, sx * 5.5, sz * 11.3, sx * 40.5, sz * 11.3)
        }
    }

    @Test
    fun withNoWayItIsNotLookedForEveryTick() {
        var asked = 0
        val wall = { x: Int, _: Int -> asked++; x !in 5..6 }
        assertNull(RoofPath.steer(wall, 0.5, 0.5, 30.5, 0.5, 100))
        val once = asked
        for (tick in 101..108) assertNull(RoofPath.steer(wall, 0.5, 0.5, 30.5, 0.5, tick))
        assertEquals(once, asked)
        assertNull(RoofPath.steer(wall, 0.5, 0.5, 30.5, 0.5, 111))
        assertTrue(asked > once)
        assertNotNull(RoofPath.steer({ _, _ -> true }, 0.5, 0.5, 30.5, 0.5, 125))
    }
}
