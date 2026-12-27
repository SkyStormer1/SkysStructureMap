package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.api.StructureMapApi
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deleting a structure and undoing it. No world is open, so nothing is written to a file, and
 * nothing here asks what a structure is made of (that needs the game itself).
 */
class StoreTest {

    private val hut = Structure("hut-id", StructureType.WITCH_HUT, OVERWORLD, Box(96, 67, -160, 103, 73, -152), 1L)

    private fun mineshaft(id: String, box: Box, exact: Boolean = false, room: Box? = null, completed: Boolean = false) =
        Structure(id, StructureType.MINESHAFT, OVERWORLD, box, 5L, exact = exact, centre = room, completed = completed)

    @Test
    fun mineshaftsKnownWholeAreNeverChangedByJoining() {
        val whole = mineshaft("whole", Box(0, -40, 0, 120, -10, 130), exact = true, room = Box(50, -30, 50, 57, -26, 57))
        val other = mineshaft("other", Box(100, -40, 20, 220, -10, 150), exact = true, room = Box(160, -30, 80, 167, -26, 87))
        val inside = mineshaft("inside", Box(10, -35, 10, 40, -30, 40))
        val marked = mineshaft("marked", Box(60, -35, 60, 90, -30, 90), completed = true)
        val (kept, into) = StructureStore.joinedMineshafts(listOf(whole, other, inside, marked), null, null)
        assertEquals(whole.copy(completed = true), kept.single { it.id == "whole" }, "one known whole keeps its box, taking only the piece's completed mark")
        assertEquals(other, kept.single { it.id == "other" }, "and two known whole are never joined")
        assertEquals("whole", into["inside"], "a piece inside it goes into it")
        assertEquals("whole", into["marked"], "and one marked completed too")
    }

    @Test
    fun `a structure known whole is known as one when read, not kept as something a newer version saved`() {
        val back = StructureStore.parse(StructureStore.write(StructureStore.Contents(listOf(west))))!!.structures.single()
        assertTrue(back.exact)
        assertTrue(back.unknown.isEmpty())
    }

    @Test
    fun mineshaftsWithRoomsOfTheirOwnAreTwoThoughOneIsKnownWhole() {
        val whole = mineshaft("whole", Box(0, -40, 0, 120, -10, 130), exact = true, room = Box(50, -30, 50, 57, -26, 57))
        val seen = mineshaft("seen", Box(100, -40, 20, 220, -10, 150), room = Box(160, -30, 80, 167, -26, 87))
        assertEquals(0, StructureStore.joinDuplicates(listOf(whole, seen)).second)
        assertEquals(1, StructureStore.joinDuplicates(listOf(whole, seen.copy(centre = whole.centre))).second, "of the same room they are one")
    }

    @Test
    fun whatANewerVersionSavedIsKeptWhenTwoAreJoined() {
        val looted = mapOf("looted" to com.google.gson.JsonPrimitive(true))
        val seen = fortress("seen", west.box, west.pieces.map { it.box }, exact = false, discovered = 0L).copy(unknown = looted)
        val (kept, joined) = StructureStore.joinDuplicates(listOf(seen, west))
        assertEquals(1, joined)
        assertTrue(kept.single().exact)
        assertEquals(looted, kept.single().unknown)
    }

    @Test
    fun aStructureIsLookedUpFromAnyThreadWhileOthersAreAdded() {
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val before = StructureStore.all
        val asking = Thread {
            try {
                while (!done.get()) for (i in 0 until 300) StructureStore.byId("many-$i")?.let { assertEquals("many-$i", it.id) }
            } catch (e: Throwable) {
                failed.set(e)
            }
        }.apply { start() }
        try {
            for (i in 0 until 300) StructureStore.put(hut.copy(id = "many-$i"))
        } finally {
            done.set(true)
            asking.join()
            for (i in 0 until 300) StructureStore.drop("many-$i")
        }
        assertNull(failed.get())
        assertEquals(before, StructureStore.all)
    }

    private fun fortress(id: String, box: Box, pieces: List<Box>, exact: Boolean, discovered: Long = 1L, completed: Boolean = false) =
        Structure(id, StructureType.FORTRESS, NETHER, box, discovered, pieces = pieces.map { Piece("nebs", it) }, exact = exact, completed = completed)

    // Two fortresses whose boxes overlap with pieces that do not.
    private val west = fortress("west", Box(3, 48, -23, 157, 73, 202), listOf(Box(40, 60, 0, 44, 69, 18)), exact = true)
    private val east = fortress("east", Box(56, 49, 50, 221, 67, 211), listOf(Box(100, 49, 100, 104, 58, 118)), exact = true)

    @Test
    fun twoFortressesKnownWholeAreNeverJoined() {
        val (kept, joined) = StructureStore.joinDuplicates(listOf(west, east))
        assertEquals(0, joined)
        assertEquals(2, kept.size)
    }

    @Test
    fun aCopySeenOfAnExactFortressGivesWayToIt() {
        val seen = fortress("seen", Box(95, 49, 95, 110, 60, 120), listOf(Box(99, 49, 99, 103, 58, 117)), exact = false, discovered = 0L, completed = true)
        val (kept, joined) = StructureStore.joinDuplicates(listOf(west, east, seen))
        assertEquals(1, joined)
        val e = kept.single { it.box == east.box }
        assertEquals(east.pieces, e.pieces, "the pieces known whole stand")
        assertTrue(e.exact && e.completed, "and the copy's tick is kept")
        assertEquals(0L, e.discovered, "with the earlier discovery")
    }

    @Test
    fun aGroupSeenIsTiedToTheFortressItsPiecesAreIn() {
        val seenPieces = listOf(Piece("nebs", Box(100, 49, 100, 104, 58, 118)))
        assertEquals("east", StructureStore.savedFor(Box(80, 48, 80, 120, 70, 130), seenPieces, listOf(west, east))?.id)
        val elsewhere = listOf(Piece("nebs", Box(150, 49, 180, 154, 58, 198)))
        assertNull(StructureStore.savedFor(Box(140, 48, 170, 160, 70, 200), elsewhere, listOf(west, east)),
            "near both by distance, but in neither: a fortress of its own")
    }

    @Test
    fun aCitySeenIsTiedToTheOneItOverlaps() {
        val north = Structure("north", StructureType.ANCIENT_CITY, OVERWORLD, Box(0, -52, 0, 200, -22, 200), 1L, exact = true)
        val south = Structure("south", StructureType.ANCIENT_CITY, OVERWORLD, Box(0, -52, 230, 200, -22, 430), 1L, exact = true)
        assertEquals("south", StructureStore.savedFor(Box(50, -50, 300, 150, -30, 400), emptyList(), listOf(north, south))?.id)
        assertEquals(0, StructureStore.joinDuplicates(listOf(north, south)).second, "two cities known whole stay two")
    }

    @Test
    fun undoBringsTheLastDeleteBack() {
        StructureStore.put(hut)
        StructureStore.remove(hut.id)
        assertTrue(StructureStore.all.none { it.id == hut.id }, "it should be gone")
        assertEquals(hut.id, StructureStore.deleted.lastOrNull()?.id, "and on the deleted list")

        val back = StructureStore.undoDelete()
        assertEquals(hut.id, back?.id)
        assertTrue(StructureStore.all.any { it.id == hut.id }, "it should be back on the map")
        assertTrue(StructureStore.deleted.none { it.id == hut.id }, "and off the deleted list")
    }

    @Test
    fun anEntryThatCannotBeReadIsKeptAsItWas() {
        val text = """{"version": 1, "structures": [
            {"id": "hut-id", "type": "witch_hut", "dimension": "minecraft:overworld", "box": [96, 67, -160, 103, 73, -152], "discovered": 1},
            {"id": "new-kind", "type": "a_kind_from_a_newer_version", "dimension": "minecraft:overworld", "box": [0, 0, 0, 1, 1, 1], "discovered": 2}
        ], "deleted": [{"id": "odd", "box": "not a box"}]}"""
        val contents = StructureStore.parse(text)!!
        assertEquals(listOf("hut-id"), contents.structures.map { it.id })
        assertEquals(1, contents.unreadStructures.size)
        assertEquals(1, contents.unreadDeleted.size)
        // Saved again: both are still in the file, exactly as they were.
        val again = StructureStore.parse(StructureStore.write(contents))!!
        assertEquals(contents.unreadStructures, again.unreadStructures)
        assertEquals(contents.unreadDeleted, again.unreadDeleted)
        assertEquals(contents.structures, again.structures)
    }

    @Test
    fun aFileThatCannotBeReadIsNotTakenForAnEmptyOne() {
        assertNull(StructureStore.parse("{\"structures\": [ {\"id\": "), "half a file")
        assertNull(StructureStore.parse("{\"structures\": 5}"), "a list that is not one")
        assertEquals(0, StructureStore.parse("{\"structures\": [], \"deleted\": null}")!!.structures.size)
    }

    @Test
    fun aFileThatCannotBeReadIsLeftAsItIs(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        val broken = "{\"structures\": [ {\"id\": \"hut-id\", "
        Files.writeString(file, broken)
        StructureStore.openAt(file, "server")
        try {
            assertTrue(StructureStore.locked)
            assertNull(StructureMapApi.worldKey, "an add-on must not take this for a world with nothing found")
            // Found, deleted and saved as ever: none of it may reach the file.
            StructureStore.put(hut)
            StructureStore.saveIfChanged()
            StructureStore.remove(hut.id)
        } finally {
            StructureStore.close()
        }
        assertEquals(broken, Files.readString(file))
        val copies = Files.list(folder.resolve("backups")).use { it.toList() }
        assertEquals(listOf(broken), copies.map(Files::readString), "and its copy holds the same")
        assertFalse(StructureStore.locked, "the next world is not locked")
    }

    @Test
    fun aFileHeldForAMomentIsReadOnceItIsLetGo(@TempDir folder: Path) {
        // A folder of that name cannot be read as a file; then the file is there.
        val file = folder.resolve("server.json")
        Files.createDirectory(file)
        val letGo = Thread { Thread.sleep(150); Files.delete(file); Files.writeString(file, StructureStore.write(StructureStore.Contents(listOf(hut)))) }
        letGo.start()
        assertEquals(listOf(hut), StructureStore.readPatiently(file, tries = 100, wait = 20)!!.structures)
        letGo.join()
        Files.delete(file)
        Files.createDirectory(file)
        assertNull(StructureStore.readPatiently(file, tries = 3, wait = 1), "but not for ever")
        assertNull(StructureStore.readPatiently(file, tries = 1000, wait = 1000) { false }, "nor once you have left")
    }

    @Test
    fun whatCouldNotBeSavedOnLeavingIsKeptAndSavedLater(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        StructureStore.openAt(file, "server")
        StructureStore.put(hut)
        StructureStore.close()
        // A folder where the new contents are written first: every save fails until it is gone.
        val block = Files.createDirectory(folder.resolve("server.json.tmp"))
        fun saved() = StructureStore.parse(Files.readString(file))!!.structures.single().completed
        StructureStore.openAt(file, "server")
        StructureStore.put(hut.copy(completed = true))
        StructureStore.close()
        assertFalse(saved())
        StructureStore.openAt(folder.resolve("other.json"), "other")
        assertEquals(0, StructureStore.all.size, "it stays with its own world")
        StructureStore.close()
        StructureStore.openAt(file, "server")
        assertTrue(StructureStore.all.single().completed, "not the older one in the file")
        StructureStore.close()
        Files.delete(block)
        StructureStore.stop()
        assertTrue(saved(), "saved as the game closes")
    }

    @Test
    fun aGoodFileIsOpenedSavedAndReadAgain(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        StructureStore.openAt(file, "server")
        StructureStore.put(hut)
        assertEquals("server", StructureMapApi.worldKey)
        StructureStore.close()
        StructureStore.openAt(file, "server")
        assertEquals(listOf(hut), StructureStore.all)
        StructureStore.close()
    }

    @Test
    fun whatANewerVersionSavedIsWrittenBack(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        val text = """{"version": 7, "main_worlds": {"minecraft:overworld": "mw1"}, "colours": {"a": [1, 2]}, "structures": [
            {"id": "hut-id", "type": "witch_hut", "dimension": "minecraft:overworld", "box": [96, 67, -160, 103, 73, -152], "discovered": 1, "looted": {"by": "me"}}]}"""
        Files.writeString(file, text)
        StructureStore.openAt(file, "server")
        StructureStore.put(StructureStore.byId("hut-id")!!.copy(completed = true))
        StructureStore.close()
        val saved = com.google.gson.JsonParser.parseString(Files.readString(file)).asJsonObject
        assertEquals(7, saved.get("version").asInt)
        assertEquals("""{"a":[1,2]}""", saved.get("colours").toString())
        val hut = saved.getAsJsonArray("structures").single().asJsonObject
        assertEquals("""{"by":"me"}""", hut.get("looted").toString())
        assertTrue(hut.get("completed").asBoolean)
        val copy = Files.list(folder.resolve("backups")).use { it.toList() }.single()
        assertEquals(text, Files.readString(copy), "and it is kept as it was first")
    }

    @Test
    fun exploringDoesNotWriteTheFileEachTime(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        StructureStore.openAt(file, "server")
        StructureStore.put(hut)
        StructureStore.saveIfChanged()
        Saves.flush()
        assertFalse(Files.exists(file), "a moment after the last time")
        StructureStore.close()
        assertEquals(listOf(hut), StructureStore.parse(Files.readString(file))!!.structures, "but always on leaving")
        // Nothing changed: nothing written.
        Files.writeString(file, Files.readString(file) + "  ")
        StructureStore.openAt(file, "server")
        StructureStore.close()
        assertTrue(Files.readString(file).endsWith("  "))
    }

    @Test
    fun aSaveThatFailsIsTriedAgain(@TempDir folder: Path) {
        // A folder with something in it stands where the file should go, until it is taken away.
        val file = folder.resolve("server.json")
        StructureStore.openAt(file, "server")
        Files.createDirectories(file.resolve("in the way"))
        StructureStore.put(hut)
        StructureStore.saveIfChanged(now = true)
        Saves.flush()
        Files.delete(file.resolve("in the way"))
        Files.delete(file)
        StructureStore.close()
        assertEquals(listOf(hut), StructureStore.parse(Files.readString(file))!!.structures)
    }

    @Test
    fun aDeleteIsNotUndoneOnAnotherServer(@TempDir folder: Path) {
        StructureStore.openAt(folder.resolve("one.json"), "one")
        StructureStore.put(hut)
        StructureStore.remove(hut.id)
        StructureStore.close()
        StructureStore.openAt(folder.resolve("two.json"), "two")
        assertNull(StructureStore.undoDelete())
        assertEquals(0, StructureStore.all.size)
        StructureStore.close()
    }

    @Test
    fun onlyTheNewestCopiesAreKept(@TempDir folder: Path) {
        val file = folder.resolve("server.json")
        val backups = Files.createDirectories(folder.resolve("backups"))
        for (day in 10..25) {
            Files.writeString(backups.resolve("server_2026-01-${day}_10-00-00_before-bobby-scan.json"), "$day")
            Files.writeString(backups.resolve("server_2026-01-${day}_10-00-00_unreadable.json"), "$day")
            Files.writeString(backups.resolve("server.net_2026-01-${day}_10-00-00_before-bobby-scan.json"), "$day")
        }
        StructureStore.openAt(file, "server")
        StructureStore.put(hut)
        StructureStore.backup("before-bobby-scan")
        StructureStore.close()
        val left = Files.list(backups).use { it.toList() }.map { it.fileName.toString() }
        assertEquals((17..25).map { "server_2026-01-${it}_10-00-00_before-bobby-scan.json" }, left.filter { it.startsWith("server_2026-01") && "scan" in it }.sorted())
        assertEquals(16, left.count { "unreadable" in it }, "one that could not be read is never thrown away")
        assertEquals(16, left.count { it.startsWith("server.net_") }, "nor another server's")
    }

    @Test
    fun aFileThatCouldNotBeReadIsKeptBeside(@TempDir folder: Path) {
        val file = folder.resolve("settings.json")
        Files.writeString(file, "{ half")
        val kept = SafeFiles.keepAside(file)!!
        assertEquals(kept, SafeFiles.keepAside(file), "the same contents are kept once")
        Files.writeString(file, "{ other half")
        Thread.sleep(5) // the copies are named for when
        val other = SafeFiles.keepAside(file)!!
        assertEquals("{ half", Files.readString(kept))
        assertEquals("{ other half", Files.readString(other))
        assertEquals(3, Files.list(folder).use { it.count() })
        assertNull(SafeFiles.keepAside(folder.resolve("gone.json")), "nothing kept: the file must not be written over")
    }

    /** Windows does not let a file be put in the place of one that is held open: a virus scanner's moment is waited out. */
    @Test
    fun aFileHeldOpenForAMomentIsStillSaved(@TempDir folder: Path) {
        val file = folder.resolve("settings.json")
        Files.writeString(file, "old")
        val held = java.io.RandomAccessFile(file.toFile(), "r")
        if ("win" in System.getProperty("os.name").lowercase()) {
            assertThrows(java.io.IOException::class.java) { SafeFiles.writeString(file, "too soon", tries = 1) }
            assertEquals("old", Files.readString(file))
        }
        val letGo = Thread { Thread.sleep(60); held.close() }.also { it.start() }
        SafeFiles.writeString(file, "new")
        letGo.join()
        assertEquals("new", Files.readString(file))
    }

    @Test
    fun anEntryWithAnImpossibleBoxIsKeptButNotUsed() {
        val text = """{"structures": [{"id": "x", "type": "mineshaft", "dimension": "minecraft:overworld", "box": [-30000000, 0, -30000000, 2120000000, 10, 2120000000], "discovered": 1}]}"""
        val contents = StructureStore.parse(text)!!
        assertEquals(0, contents.structures.size)
        assertEquals(1, contents.unreadStructures.size)
    }

    @Test
    fun aBoxSavedInsideOutIsTurnedRound() {
        val text = """{"structures": [{"id": "x", "type": "mineshaft", "dimension": "minecraft:overworld", "box": [-1597, 16, 3462, -1592, 17, 3343], "discovered": 1}]}"""
        assertEquals(Box(-1597, 16, 3343, -1592, 17, 3462), StructureStore.parse(text)!!.structures.single().box)
    }

    @Test
    fun thereIsNothingToUndoTwice() {
        StructureStore.put(hut)
        StructureStore.remove(hut.id)
        StructureStore.undoDelete()
        assertNull(StructureStore.undoDelete(), "only the last delete comes back")
    }
}
