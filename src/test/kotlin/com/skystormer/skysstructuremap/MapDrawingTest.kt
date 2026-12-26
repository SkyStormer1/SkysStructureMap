package com.skystormer.skysstructuremap

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What keeps drawing on the maps cheap, and an error in it from ending the game. */
class MapDrawingTest {

    @AfterEach
    fun clear() = HookErrors.clear()

    @Test
    fun whatFailsIsOffUntilTheNextWorldAndTheRestGoesOn() {
        var ran = 0
        fun draw(what: String, fails: Boolean) = HookErrors.guard(what, "nothing") {
            ran++
            if (fails) throw NoSuchMethodError("a changed Xaero")
            "drawn"
        }
        assertEquals("nothing", draw("one", true))
        assertEquals("nothing", draw("one", false), "off now, however it would go")
        assertEquals(1, ran)
        assertEquals("drawn", draw("other", false))
        HookErrors.clear()
        assertEquals("drawn", draw("one", false))
        // Something done each tick is tried again each time.
        repeat(3) { HookErrors.step("ticking") { ran++; error("on purpose") } }
        assertEquals(6, ran)
    }

    @Test
    fun anAreaTakesInAllOfItEitherSideOfZero() {
        for (x in listOf(-1000.5, -0.5, 0.0, 0.5, 777.7)) {
            val area = Area.around(x, -x, 100.0, 50.0)
            assertTrue(area.minX <= x - 100 && area.maxX >= x + 100 && area.minZ <= -x - 50 && area.maxZ >= -x + 50, "$area round $x")
            assertTrue(area.holds(Box.of(Math.floor(x - 100).toInt(), 0, Math.floor(-x).toInt())))
            assertFalse(area.holds(Box.of(Math.floor(x).toInt() + 300, 0, Math.floor(-x).toInt())))
        }
    }
}
