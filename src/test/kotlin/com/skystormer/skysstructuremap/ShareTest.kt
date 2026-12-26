package com.skystormer.skysstructuremap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShareTest {

    private val temple = Structure("id", StructureType.DESERT_TEMPLE, OVERWORLD, Box(1000, 49, 2000, 1020, 73, 2017), 0L)

    @Test
    fun lineIsPlainAndCarriesTypeDimensionAndBox() {
        val line = StructureShare.line(temple.name, temple.dimension, temple.box, 74)
        assertTrue(line.startsWith("Desert Temple: 1010 "), line)
        assertTrue(line.endsWith("(Overworld) · box 1000 49 2000 to 1020 73 2017"), line)
        assertTrue(line.length <= StructureShare.MAX_CHAT)
        val (said, shared) = StructureShare.readLine("<Steve> $line")!!
        assertEquals(StructureType.DESERT_TEMPLE, shared.type)
        assertEquals(OVERWORLD, shared.dimension)
        assertEquals(temple.box, shared.box)
        assertTrue(said.startsWith("<Steve> Desert Temple: 1010"), said)
    }

    @Test
    fun whisperedAndOtherDimensionsAreRead() {
        val (_, shared) = StructureShare.readLine("Alex whispers to you: End City: 10 80 -20 (End) · box 0 60 -30 to 20 100 -10")!!
        assertEquals(StructureType.END_CITY, shared.type)
        assertEquals(END, shared.dimension)
    }

    @Test
    fun pastedTextFromDiscordIsReadLineByLine() {
        val text = """
            Alex — Today at 9:21 PM
            End City: 10 80 -20 (End) · box 0 60 -30 to 20 100 -10
            look at this one Desert Temple: 1010 74 2008 (Overworld) · box 1000 49 2000 to 1020 73 2017 (edited)
            Village: 1 2 3 (Overworld) · box what
            ordinary words, no structure here
        """.trimIndent()
        val (found, unread) = StructureShare.readAll(text)
        assertEquals(listOf(StructureType.END_CITY, StructureType.DESERT_TEMPLE), found.map { it.type })
        assertEquals(END, found[0].dimension)
        assertEquals(Box(1000, 49, 2000, 1020, 73, 2017), found[1].box)
        assertEquals(1, unread)
        // Two on one line, and Windows line ends.
        val two = StructureShare.readAll("End City: 10 80 -20 (End) · box 0 60 -30 to 20 100 -10 and Igloo: 5 64 5 (Overworld) · box 0 60 0 to 10 70 10\r\n")
        assertEquals(listOf(StructureType.END_CITY, StructureType.IGLOO), two.first.map { it.type })
        assertEquals(0, two.second)
        // An old coded line.
        val code = StructureShare.encode(StructureShare.Shared(StructureType.DESERT_TEMPLE, OVERWORLD, temple.box, null))
        assertEquals(temple.box, StructureShare.readAll("Desert Temple: 1010 74 2008 (Overworld) · SSM1:$code").first.single().box)
        // A line read as before, from chat.
        assertEquals("<Alex> End City: 10 80 -20 (End)", StructureShare.readLine("<Alex> End City: 10 80 -20 (End) · box 0 60 -30 to 20 100 -10")!!.first)
    }

    @Test
    fun codeForTheButtonCarriesItAll() {
        val shared = StructureShare.Shared(StructureType.DESERT_TEMPLE, OVERWORLD, temple.box, "desert_pyramid")
        val back = StructureShare.decode(StructureShare.encode(shared))!!
        assertEquals(temple.box, back.box)
        assertEquals("desert_pyramid", back.variant)
    }

    @Test
    fun oldCodedLinesAreStillFound() {
        val code = StructureShare.encode(StructureShare.Shared(StructureType.DESERT_TEMPLE, OVERWORLD, temple.box, null))
        assertEquals(code, StructureShare.codeIn("<Steve> Desert Temple: 1010 74 2008 (Overworld) · SSM1:$code"))
    }

    @Test
    fun ordinaryChatIsLeftAlone() {
        assertNull(StructureShare.readLine("<Steve> Desert Temple: 1010 74 2008 (Overworld)"))
        assertNull(StructureShare.readLine("<Steve> meet me at 10 64 20 (Overworld) · box 1 2 3 to 4 5 6"))
        assertNull(StructureShare.codeIn("<Steve> Desert Temple: 1010 74 2008 (Overworld)"))
        assertNull(StructureShare.decode("not a code"))
    }
}
