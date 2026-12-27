package com.skystormer.skysstructuremap

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** Worlds behind one address kept apart the way Xaero's map tells them, and what each world's files are called. */
class WorldsTest {

    private val main = "mw\$default"
    private val box = Box(96, 67, -160, 103, 73, -152)

    private fun hut(id: String, world: String?) = Structure(id, StructureType.WITCH_HUT, OVERWORLD, box, 1L, world = world)

    /** An add-on's structure goes by the game's blocks: read here, not by whichever test ran first. */
    @BeforeEach
    fun game() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
    }

    @BeforeEach
    fun open() {
        leave()
        Worlds.open(mapOf(OVERWORLD to main))
    }

    private fun settle(vararg ids: Pair<String, String>) = Worlds.take(WorldReading(mapOf(*ids), settled = true, byHand = false), OVERWORLD)

    @AfterEach
    fun leave() {
        StructureStore.all.map { it.id }.forEach(StructureStore::drop)
        Worlds.leave()
    }

    @Test
    fun xaerosOnlyWorldIsTheMainOne() {
        assertFalse(settle(OVERWORLD to main, NETHER to ""), "nothing changed")
        assertTrue(Worlds.settled)
        assertNull(Worlds.of(OVERWORLD))
        assertEquals(OVERWORLD, Worlds.key(OVERWORLD))
    }

    @Test
    fun nothingIsSettledUntilXaeroIs() {
        Worlds.take(null, OVERWORLD)
        assertFalse(Worlds.settled, "no map yet")
        Worlds.take(WorldReading(mapOf(OVERWORLD to "mw0,1,0"), settled = false, byHand = false), OVERWORLD)
        assertFalse(Worlds.settled)
        assertNull(Worlds.of(OVERWORLD), "an id from before it settled may be the last world's")
        // Not 200: what it says to the player then needs the game.
        repeat(190) { Worlds.take(WorldReading(emptyMap(), settled = false, byHand = true), OVERWORLD) }
        assertFalse(Worlds.settled, "picked by hand: it waits")
    }

    @Test
    fun withoutAMapItGoesOnAfterAWhile() {
        repeat(199) { Worlds.take(null, OVERWORLD) }
        assertFalse(Worlds.settled)
        Worlds.take(null, OVERWORLD)
        assertTrue(Worlds.settled)
        assertNull(Worlds.of(OVERWORLD))
    }

    @Test
    fun anotherWorldPickedWhileThereIsNoticedOnce() {
        settle(OVERWORLD to main)
        assertTrue(settle(OVERWORLD to "mw3,1,-2"))
        assertEquals("mw3,1,-2", Worlds.of(OVERWORLD))
        assertFalse(settle(OVERWORLD to "mw3,1,-2"))
        assertFalse(settle(OVERWORLD to "mw3,1,-2", NETHER to "mw9,1,9"), "another dimension's is not where you are")
        assertTrue(settle(OVERWORLD to main), "and back")
    }

    /** Sent on by the server: the dimension is loaded anew, and it takes a moment to know which world it is of. */
    @Test
    fun anotherWorldIsNoticedAcrossTheMomentItIsNotKnown() {
        settle(OVERWORLD to main)
        Worlds.unsettle()
        assertFalse(Worlds.take(WorldReading(mapOf(OVERWORLD to main), settled = false, byHand = false), OVERWORLD))
        assertTrue(settle(OVERWORLD to "mw3,1,-2"))
        Worlds.unsettle()
        assertFalse(settle(OVERWORLD to "mw3,1,-2"), "the same one, loaded anew")
    }

    @Test
    fun eachWorldShowsOnlyItsOwn() {
        StructureStore.put(hut("main", null))
        StructureStore.put(hut("lobby", "mw3,1,-2"))
        settle(OVERWORLD to main)
        assertEquals(listOf("main"), StructureStore.inDimension(OVERWORLD).map { it.id })
        assertEquals(listOf("main"), StructureStore.inThisWorld.map { it.id })
        settle(OVERWORLD to "mw3,1,-2")
        assertEquals(listOf("lobby"), StructureStore.inDimension(OVERWORLD).map { it.id })
        assertSame(StructureStore.inThisWorld, StructureStore.inThisWorld, "the same list while nothing changed")
        assertEquals(listOf("lobby"), StructureStore.inThisWorld.map { it.id })
        // Changed in place in the list kept by world.
        StructureStore.put(hut("lobby", "mw3,1,-2").copy(completed = true))
        assertTrue(StructureStore.inDimension(OVERWORLD).single().completed)
    }

    @Test
    fun twoAtOneSpotInTwoWorldsAreTwo() {
        assertFalse(StructureStore.sameSaved(hut("a", null), hut("b", "mw3,1,-2")))
        assertFalse(StructureStore.sameSaved(hut("a", "mw1,1,1"), hut("b", "mw3,1,-2")))
    }

    @Test
    fun deletedInOneWorldIsNotDeletedInAnother() {
        StructureStore.put(hut("gone", "mw3,1,-2"))
        StructureStore.remove("gone")
        assertEquals("mw3,1,-2", StructureStore.deleted.last().world)
        assertNull(StructureStore.deleted.lastOrNull { it.world == null })
    }

    @Test
    fun theWorldIsSavedAndTheMainOneSaysNothing() {
        val text = StructureStore.write(StructureStore.Contents(listOf(hut("main", null), hut("lobby", "mw3,1,-2"))))
        assertEquals(1, Regex("\"world\"").findAll(text).count(), "a file with one world is as it always was")
        assertEquals(listOf(null, "mw3,1,-2"), StructureStore.parse(text)!!.structures.map { it.world })
    }

    @Test
    fun addOnsSeeTheMainWorldWhereverYouAre() {
        StructureStore.put(hut("main", null))
        StructureStore.put(hut("lobby", "mw3,1,-2"))
        settle(OVERWORLD to "mw3,1,-2")
        val api = com.skystormer.skysstructuremap.api.StructureMapApi
        assertEquals(listOf("main"), api.structures().map { it.id })
        assertEquals(listOf("main"), api.structuresIn(OVERWORLD).map { it.id })
    }

    @Test
    fun theFirstWorldYouAreInIsTheMainOneWhateverItsId() {
        // Saved before worlds were told apart, on a map that Xaero calls something else.
        Worlds.open(emptyMap())
        StructureStore.put(hut("old", null))
        assertFalse(settle(OVERWORLD to "mw0,1,0", NETHER to "cm\$1"))
        assertEquals(listOf("old"), StructureStore.inDimension(OVERWORLD).map { it.id }, "nothing leaves the map on updating")
        assertEquals(mapOf(OVERWORLD to "mw0,1,0"), Worlds.mains, "only where you are: the Nether's is not known by looking")
        assertNull(Worlds.of(NETHER))
        assertTrue(settle(OVERWORLD to "mw7,1,0"))
        assertEquals(emptyList<Structure>(), StructureStore.inDimension(OVERWORLD))
    }

    @Test
    fun theMainWorldIsRemembered() {
        val mains = mapOf(OVERWORLD to "mw0,1,0", NETHER to main)
        assertEquals(mains, StructureStore.parse(StructureStore.write(StructureStore.Contents(mains = mains)))!!.mains)
        assertEquals(emptyMap<String, String>(), StructureStore.parse("{\"structures\": [], \"main_worlds\": 5}")!!.mains)
    }

    @Test
    fun nothingIsSettledBeforeTheFileIsRead() {
        Worlds.leave()
        settle(OVERWORLD to main)
        assertFalse(Worlds.settled)
    }

    @Test
    fun anAddOnSharesTheWorldYouAreInAndNoOther(@TempDir folder: Path) {
        val api = com.skystormer.skysstructuremap.api.StructureMapApi
        assertNull(api.placeKey, "in no world")
        val file = folder.resolve("net.json")
        Files.writeString(file, StructureStore.write(StructureStore.Contents(listOf(hut("main", null), hut("lobby", "mw3,1,-2")), mains = mapOf(OVERWORLD to main))))
        Worlds.leave()
        StructureStore.openAt(file, "net")
        try {
            assertNull(api.placeKey, "not known yet which world")
            settle(OVERWORLD to main)
            val first = api.placeKey!!
            assertEquals("net", first, "the main world's is the key as it was")
            assertEquals(listOf("main"), api.structures(first)!!.map { it.id })
            assertSame(api.structures(first), api.structures(first))
            settle(OVERWORLD to "mw3,1,-2")
            val second = api.placeKey!!
            assertNotEquals(first, second)
            assertEquals(listOf("lobby"), api.structures(second)!!.map { it.id })
            assertNull(api.structures(first), "no longer there, which is not the same as empty")
            val given = api.structure("lobby")!!
            val friend = com.skystormer.skysstructuremap.api.ApiStructure("friend", "witch_hut", OVERWORLD, com.skystormer.skysstructuremap.api.ApiBox(900, 60, 900, 907, 66, 909), 5L)
            assertFalse(api.put(first, friend), "nothing goes into a world you left")
            assertTrue(api.put(second, friend))
            assertEquals("mw3,1,-2", StructureStore.byId("friend")!!.world)
            val taken = com.skystormer.skysstructuremap.api.ApiStructure("main", "witch_hut", OVERWORLD, friend.box, 5L)
            assertFalse(api.put(second, taken), "that id is one of the main world's")
            assertEquals(box, StructureStore.byId("main")!!.box)
            assertFalse(api.put(second, com.skystormer.skysstructuremap.api.ApiStructure("n", "fortress", NETHER, given.box, 5L)), "its Nether's world is not known here")
        } finally {
            StructureStore.close()
        }
        assertNull(api.structures("net"))
    }

    // File names

    @Test
    fun aWorldIsNamedByItsFolder() {
        assertEquals("singleplayer-Castle", WorldFiles.ofSave("Castle"))
        assertNotEquals(WorldFiles.ofSave("New World"), WorldFiles.ofSave("New_World"))
        assertNotEquals(WorldFiles.ofSave("New World"), WorldFiles.ofSave("New World (1)"))
        assertNotEquals(WorldFiles.ofSave("世界"), WorldFiles.ofSave("生存"))
        assertNotEquals("singleplayer-Castle.borders", WorldFiles.ofSave("Castle.borders"), "those are Castle's")
        assertEquals("singleplayer-Test.21", WorldFiles.ofSave("Test.21"))
        assertEquals("play.example.net", WorldFiles.ofServer("play.example.net"))
    }

    private fun files(folder: Path) = Files.list(folder).use { all -> all.map { it.name }.toList() }.sorted()

    @Test
    fun aRenamedWorldKeepsItsStructures(@TempDir folder: Path) {
        Files.writeString(folder.resolve("singleplayer-Castle.json"), "mine")
        Files.writeString(folder.resolve("singleplayer-Castle.borders.json"), "borders")
        Files.writeString(folder.resolve("singleplayer-Castle.sync.json"), "an add-on's")
        Files.writeString(folder.resolve("singleplayer-Castles.json"), "another's")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("New World"), "singleplayer-Castle", listOf("New World", "Castles"))
        val key = WorldFiles.ofSave("New World")
        assertEquals(listOf("singleplayer-Castles.json", "$key.borders.json", "$key.sync.json", "$key.json").sorted(), files(folder))
        assertEquals("mine", Files.readString(folder.resolve("$key.json")))
    }

    @Test
    fun aBorderWithoutStructuresYetComesAlong(@TempDir folder: Path) {
        Files.writeString(folder.resolve("singleplayer-Castle.borders.json"), "borders")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("New World"), "singleplayer-Castle", listOf("New World"))
        assertEquals(listOf("${WorldFiles.ofSave("New World")}.borders.json"), files(folder))
    }

    @Test
    fun aWorldWhoseNameGoesOnAfterADotKeepsItsFile(@TempDir folder: Path) {
        // Both as they were named by the list, their folders called something else.
        Files.writeString(folder.resolve("singleplayer-Test.json"), "mine")
        Files.writeString(folder.resolve("singleplayer-Test.21.json"), "another's")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("New World"), "singleplayer-Test", listOf("New World", "Another"))
        assertEquals(listOf("singleplayer-Test.21.json", "${WorldFiles.ofSave("New World")}.json").sorted(), files(folder))
    }

    @Test
    fun aWorldNamedAsTheEndOfAFileKeepsItsOwn(@TempDir folder: Path) {
        Files.writeString(folder.resolve("singleplayer-Test.json"), "mine")
        Files.writeString(folder.resolve("singleplayer-Test.bin.json"), "that of the world called Test.bin")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("NewOne"), "singleplayer-Test", listOf("NewOne", "Another"))
        assertEquals(listOf("singleplayer-NewOne.json", "singleplayer-Test.bin.json"), files(folder))
    }

    @Test
    fun aFileOfAnotherWorldIsNeverTaken(@TempDir folder: Path) {
        Files.writeString(folder.resolve("singleplayer-New_World.json"), "the first's")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("New World (1)"), "singleplayer-New_World", listOf("New World", "New World (1)"))
        assertEquals(listOf("singleplayer-New_World.json"), files(folder))
        // The one in the folder of that name has it.
        WorldFiles.takeOver(folder, WorldFiles.ofSave("New World"), "singleplayer-New_World", listOf("New World", "New World (1)"))
        assertEquals(listOf("${WorldFiles.ofSave("New World")}.json"), files(folder))
        // Nor what is kept beside one.
        Files.writeString(folder.resolve("singleplayer-Castle.borders.json"), "Castle's borders")
        WorldFiles.takeOver(folder, WorldFiles.ofSave("Castle.borders"), "singleplayer-Castle.borders", listOf("Castle", "Castle.borders"))
        assertEquals("Castle's borders", Files.readString(folder.resolve("singleplayer-Castle.borders.json")))
        Files.delete(folder.resolve("singleplayer-Castle.borders.json"))
        // Nor is one it has already written over.
        Files.writeString(folder.resolve("singleplayer-Mine.json"), "mine")
        WorldFiles.takeOver(folder, "singleplayer-Mine", "singleplayer-New_World", listOf("Mine"))
        assertEquals("mine", Files.readString(folder.resolve("singleplayer-Mine.json")))
    }
}
