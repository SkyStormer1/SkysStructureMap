package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.gui.SettingsScreen
import com.skystormer.skysstructuremap.gui.SettingsScreen.distances
import com.skystormer.skysstructuremap.gui.SettingsScreen.placeOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What the settings screen makes of what is set. */
class SettingsTest {

    @Test
    fun theDiscoverySliderEndsAtTheWholeRange() {
        val places = distances(160)
        assertEquals(listOf(0, 4, 8), places.take(3))
        assertEquals(Config.DISCOVER_ALL, places.last())
        for (blocks in listOf(0, 4, 32, 156)) assertEquals(blocks, places[placeOf(blocks, places)])
        assertEquals(Config.DISCOVER_ALL, places[placeOf(Config.DISCOVER_ALL, places)])
    }

    @Test
    fun aDistancePastTheServersRangeIsTheWholeRange() {
        val places = distances(32)
        assertEquals(places.lastIndex, placeOf(32, places))
        assertEquals(places.lastIndex, placeOf(500, places))
    }

    @Test
    fun aPrivateShareCommandIsOneWord() {
        for (text in listOf("tell", "/msg", " w ", "minecraft:tell")) assertNull(SettingsScreen.wrongCommand(text), text)
        for (text in listOf("", " ", "/", "tell me", "a".repeat(25))) assertNotNull(SettingsScreen.wrongCommand(text), text)
        assertEquals("msg", SettingsScreen.plainCommand(" /msg "))
    }
}
