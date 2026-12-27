package com.skystormer.skysstructuremap

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.storage.LevelResource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.name

/** A structure you have discovered (or been sent), saved. */
data class Structure(
    val id: String,
    val type: StructureType,
    val dimension: String,
    val box: Box,
    /** When it was discovered, in milliseconds since 1970. */
    val discovered: Long,
    /** Shipwrecks: which of the game's shipwreck templates it is. */
    val variant: String? = null,
    /** Its box outline drawn on the map even while outlines are off for everything. */
    val outlined: Boolean = false,
    /**
     * Boxes inside it that matter on their own: for a fortress, its pieces, which mobs spawn in.
     * Kept once found, so they stay after the structure is torn down.
     */
    val pieces: List<Piece> = emptyList(),
    /** Marked as done (looted, cleared, whatever you count as done): a tick is drawn beside its icon. */
    val completed: Boolean = false,
    /**
     * Its box and pieces are known whole, not worked out from what was seen: never grown, relabelled
     * or joined with a neighbour (two fortresses can stand on top of each other), see
     * [StructureStore.sameSaved]. Set by add-ons only.
     */
    val exact: Boolean = false,
    /**
     * Ancient cities: the box of its centre piece, once seen; mineshafts: of its start room. Each
     * has one, and two can stand close enough that their boxes touch (mineshafts cross into each
     * other), so this is what tells them apart ([twoCentres]).
     */
    val centre: Box? = null,
    /** The chunk it starts in, x to z, when what was seen tells ([Placement]). */
    val start: Pair<Int, Int>? = null,
    /** Which of the server's worlds it is in, for one with several behind its address ([Worlds]); null for the main one. */
    val world: String? = null,
    /** What the file says of it that this version does not know (saved by a newer one): written back as it was. */
    val unknown: Map<String, JsonElement> = emptyMap(),
) {
    val name: String get() = type.displayName

    /** Where a waypoint goes: on top of a surface building, in the middle of anything else. */
    val waypointY: Int
        get() = waypointY(type, box)
}

/**
 * A named box inside a structure: a fortress piece, named by the game's id for it (`nebcr` for a
 * crossroads, see [FortressPieces]). Saved before pieces were told apart: `crossroads`.
 */
data class Piece(val kind: String, val box: Box)

/** Where a waypoint to a [type] with this [box] goes. */
fun waypointY(type: StructureType, box: Box): Int = if (Specs.of(type).waypointAtTop) box.maxY + 1 else box.centreY

/**
 * The structures discovered on the server or single-player world you are in: one file per server
 * in `config/skysstructuremap/`, named after its address, holding every dimension's. Loaded on
 * joining, saved when something changes.
 */
object StructureStore {

    /** Set last of all when a world is opened: who sees it sees that world's lists. */
    @Volatile
    private var file: Path? = null

    var worldName: String? = null
        private set

    /** Read by the render thread every frame, so replaced whole rather than changed in place. */
    @Volatile
    var all: List<Structure> = emptyList()
        private set

    /**
     * Structures you deleted, kept so they stay deleted: one recognised again where a deleted one
     * was is ignored, however often you come back.
     */
    @Volatile
    var deleted: List<Structure> = emptyList()
        private set

    /** Changed since it was last written. Set again by the writer when that fails, to be tried once more. */
    @Volatile
    private var dirty = false

    /** When it was last written, as [System.nanoTime]. */
    private var savedAt = 0L

    /** Whether the player has been told that this world's file cannot be saved. */
    @Volatile
    private var toldNotSaved = false

    /** What could not be saved of worlds left since, by file: tried again ([saveLeft]), and going back into one takes it from here. */
    private val left = java.util.concurrent.ConcurrentHashMap<Path, Contents>()

    /** When [left] was last tried, as [System.nanoTime], and how long to the next: this is asked every tick, and a file can be 20 MB. */
    private var leftTriedAt = System.nanoTime()
    private const val LEFT_EVERY = 5_000_000_000L

    /**
     * Entries in the file this version could not read (a kind from a newer version, a hand edit
     * gone wrong): written back exactly as they were on every save, so nothing is ever dropped
     * from the file unless you delete it.
     */
    private var unread = Contents()

    /**
     * Set when the file was there but could not be read at all: it is copied to `backups/` and
     * never written over this session, so a damaged file loses nothing more.
     */
    @Volatile
    var locked = false
        private set

    val isOpen: Boolean get() = file != null

    /** What this world's files are named after (a server's address, or `singleplayer-` and the world's folder), or null outside a world. */
    val fileKey: String? get() = file?.fileName?.toString()?.removeSuffix(".json")

    /** The folder the structures files are in, or null outside a world. */
    val folder: Path? get() = file?.parent

    /**
     * Joined a world whose file is still being read ([open]). Nothing is matched against what is
     * saved meanwhile ([Tracker] waits), or a structure already saved would be saved again.
     */
    @Volatile
    var loading = false
        private set

    /** Raised on each [open] and [close], so a file read for a world since left is let go of. */
    private var opened = 0

    fun open(minecraft: Minecraft) {
        val world = worldOf(minecraft)
        if (world == null) {
            Log.warn("Joined a world with no server address or single-player folder; nothing will be saved")
            return close()
        }
        val (name, key) = world
        val folder = FabricLoader.getInstance().configDir.resolve("skysstructuremap")
        val ready = takeOverOldName(minecraft, folder, key)
        val path = folder.resolve("$key.json")
        // Read and checked for duplicates off the game's thread: 70 to 120 ms for 25,000 structures.
        val run = ++opened
        loading = true
        val reading = Saves.read { (if (ready) unsaved(path) ?: readPatiently(path) { run == opened } else null)?.let { it to joinDuplicates(it.structures) } }
        Thread({
            val read = try { reading.get() } catch (e: Exception) {
                Log.error("Could not take in $path", e)
                null
            }
            minecraft.execute {
                if (run != opened) return@execute
                loading = false
                openWith(path, name, read?.first, read?.second)
            }
        }, "Sky's Structure Map open").apply { isDaemon = true }.start()
    }

    /** Opens the structures file at [path] for the world called [name], here and now: outside the game, for a test. */
    fun openAt(path: Path, name: String) {
        val loaded = Saves.read { unsaved(path) }.get() ?: read(path)
        openWith(path, name, loaded, loaded?.let { joinDuplicates(it.structures) })
    }

    /** Takes in the file at [path], as [loaded] (null: it could not be read), its structures with duplicates [joined]. */
    private fun openWith(path: Path, name: String, loaded: Contents?, joined: Pair<List<Structure>, Int>?) {
        worldName = name
        if (loaded == null) {
            // Before anything can save: what is held now is nothing, and must never be written over it.
            locked = true
            all = emptyList()
            deleted = emptyList()
            unread = Contents()
            Worlds.open(emptyMap())
            file = path
            toldNotSaved = false
            val copy = try { backup("unreadable", saved = false) } catch (e: Exception) {
                Log.error("Could not copy $path", e)
                null
            }
            Menus.tell("Sky's Structure Map could not read your saved structures for $name" +
                (copy?.let { " (copied to backups/${it.fileName})" } ?: "") +
                ". Nothing will be saved for this world until the file is fixed; see the log.")
            return
        }
        all = loaded.structures
        deleted = loaded.deleted
        unread = Contents(unreadStructures = loaded.unreadStructures, unreadDeleted = loaded.unreadDeleted, version = loaded.version, unknown = loaded.unknown)
        Worlds.open(loaded.mains)
        file = path
        // Taken from what could not be saved before: still to be.
        dirty = left.remove(path) != null
        toldNotSaved = false
        savedAt = System.nanoTime()
        if (loaded.version > VERSION) {
            Log.warn("{} was saved by a newer version of this mod; what this one does not know is kept as it is", path)
            try { backup("newer-version", saved = false) } catch (e: Exception) { Log.warn("Could not back it up: {}", e.toString()) }
        }
        mergeDuplicates(joined ?: joinDuplicates(all))
        // Mineshafts saved in pieces before they could be joined, joined now, the file kept as it was first.
        if (joinedMineshafts(all, null, null).second.isNotEmpty()) {
            try { backup("before-joining-mineshafts", saved = false) } catch (e: Exception) { Log.warn("Could not back up before joining mineshafts: {}", e.toString()) }
            joinMineshafts()
        }
        Log.info("Loaded {} structure(s) for {} from {}", all.size, name, file)
    }

    fun close() {
        opened++
        loading = false
        saveIfChanged(now = true)
        Saves.flush()
        // Could not be written: once more, before what was found is let go of.
        if (dirty && file != null && !locked) {
            saveNow()
            Saves.flush()
            // Nor now: kept, and tried again until it can be.
            if (dirty) left[file!!] = now()
        }
        dirty = false
        file = null
        worldName = null
        lastDeleted = null
        all = emptyList()
        deleted = emptyList()
        unread = Contents()
        locked = false
    }

    /** The game is closing: the last chance to save, so a file another program holds for a moment is waited for a little. */
    fun stop() {
        close()
        for (i in 1..STOP_TRIES) {
            // Waited for: the thread that writes does not keep the game from closing.
            try { saveLeft()?.get() } catch (e: Exception) { Log.error("Could not save what was left", e) }
            if (left.isEmpty()) return
            if (i < STOP_TRIES) Thread.sleep(STOP_WAIT)
        }
        Log.warn("Could not save {}; what changed there since the last save is lost", left.keys.joinToString { it.fileName.toString() })
    }

    /** Tries again, on [Saves]' thread, to save what could not be of worlds left since. */
    private fun saveLeft(): java.util.concurrent.Future<*>? {
        leftTriedAt = System.nanoTime()
        return if (left.isEmpty()) null else Saves.read { left.keys.toList().forEach(::unsaved) }
    }

    /** What is still not saved of the world at [path], left before, tried once more here; null when its file has everything. On [Saves]' thread. */
    private fun unsaved(path: Path): Contents? {
        val contents = left[path] ?: return null
        return try {
            SafeFiles.writeString(path, write(contents))
            left.remove(path, contents)
            Log.info("Saved what was found in a world left before: {}", path.fileName)
            null
        } catch (e: Exception) {
            contents
        }
    }

    /** Tries as the game closes ([stop]), and the milliseconds between them. */
    private const val STOP_TRIES = 5
    private const val STOP_WAIT = 200L

    /** Any thread. */
    fun byId(id: String): Structure? = synchronized(idsLock) {
        val now = all
        ids(now)[id]?.let(now::get)
    }

    /**
     * Where each id is in [all], for the list [idsFrom]: [put] and [byId] are asked each time a box
     * nearby is seen better, and looking through 25,000 ids each time added up. Only under [idsLock]: add-ons ask from any thread.
     */
    private val idsLock = Any()
    private var ids = HashMap<String, Int>()
    private var idsFrom: List<Structure>? = null

    private fun ids(now: List<Structure>): HashMap<String, Int> {
        if (idsFrom !== now) {
            // The first of an id wins, as a search from the start would find.
            ids = HashMap<String, Int>(now.size * 2).also { map -> now.forEachIndexed { i, s -> map.putIfAbsent(s.id, i) } }
            idsFrom = now
        }
        return ids
    }

    /** [all] by dimension and world, remade when [all] is replaced: asked every frame and every tick, too often to filter each time. */
    private class ByDimension(val from: List<Structure>, val lists: Map<Place, List<Structure>>)

    /** A dimension of one of the server's worlds. */
    private data class Place(val dimension: String, val world: String?)

    private val Structure.place get() = Place(dimension, world)

    @Volatile private var byDimension = ByDimension(emptyList(), emptyMap())

    /** Those in [dimension] of [world]: of the one you are in, unless told. */
    fun inDimension(dimension: String, world: String? = Worlds.of(dimension)): List<Structure> {
        val now = all
        val known = byDimension.takeIf { it.from === now } ?: ByDimension(now, now.groupBy { it.place }).also { byDimension = it }
        return known.lists[Place(dimension, world)].orEmpty()
    }

    private class Here(val from: List<Structure>, val worlds: Map<String, String>, val list: List<Structure>)

    @Volatile private var here = Here(emptyList(), emptyMap(), emptyList())

    /** [all] without those of the server's other worlds: the same list while nothing changed. */
    val inThisWorld: List<Structure>
        get() {
            val now = all
            val worlds = Worlds.ids
            here.takeIf { it.from === now && it.worlds === worlds }?.let { return it.list }
            val list = if (now.all { it.world == worlds[it.dimension] }) now else now.filter { it.world == worlds[it.dimension] }
            here = Here(now, worlds, list)
            return list
        }

    @Volatile private var main = Here(emptyList(), emptyMap(), emptyList())

    /** [all] of the server's main world only, wherever you are: the same list while nothing changed. */
    val inMainWorld: List<Structure>
        get() {
            val now = all
            main.takeIf { it.from === now }?.let { return it.list }
            val list = if (now.all { it.world == null }) now else now.filter { it.world == null }
            main = Here(now, emptyMap(), list)
            return list
        }

    /**
     * Adds [structure], or replaces the one with its id. Saved within half a minute ([saveIfChanged]). The lists are
     * new ones (the render thread reads the old), but the id index and the by-dimension lists are
     * brought along rather than made again from all 25,000.
     */
    fun put(structure: Structure) = synchronized(idsLock) {
        val now = all
        val ids = ids(now)
        val index = ids[structure.id]
        val old = index?.let(now::get)
        val next = ArrayList<Structure>(now.size + 1).apply { addAll(now) }
        if (index == null) {
            ids[structure.id] = next.size
            next.add(structure)
        } else {
            next[index] = structure
        }
        idsFrom = next
        val known = byDimension
        if (known.from === now && (old == null || old.place == structure.place)) {
            val list = known.lists[structure.place].orEmpty()
            val at = if (old == null) -1 else list.indexOfFirst { it === old }
            val changed = ArrayList<Structure>(list.size + 1).apply { addAll(list) }
            if (at < 0) changed.add(structure) else changed[at] = structure
            byDimension = ByDimension(next, known.lists + (structure.place to changed))
        }
        all = next
        dirty = true
    }

    /** The last one deleted, kept so a delete by accident can be undone (this session only). */
    private var lastDeleted: Structure? = null

    /** Deletes a structure for good: it goes on [deleted], so it is not added back when seen again. */
    fun remove(id: String) {
        byId(id)?.let { gone ->
            deleted = deleted + gone
            lastDeleted = gone
        }
        all = all.filter { it.id != id }
        saveNow()
    }

    /**
     * Takes a structure off the map without putting it on [deleted]: one an add-on put there and has
     * since taken back (a friend's, say). Seen again, it is found as any other.
     */
    fun drop(id: String) {
        if (all.none { it.id == id }) return
        all = all.filter { it.id != id }
        dirty = true
    }

    /**
     * Puts the last deleted structure back on the map, off the deleted list, as it was. Answers
     * what came back, or null when there is nothing to undo.
     */
    fun undoDelete(): Structure? {
        val back = lastDeleted ?: return null
        lastDeleted = null
        // By its own id: this is the very structure deleted, not merely one where it stood.
        deleted = deleted.filterNot { it.id == back.id }
        put(back)
        saveNow()
        return back
    }

    /** A dimension's main world is known now, to be saved with the rest. */
    fun worldsChanged() {
        dirty = true
    }

    /**
     * Called every few seconds: writes the file if anything changed, but no more than every
     * [SAVE_EVERY], unless [now]. Exploring changes something all the time, and a server played for
     * a while has a file of megabytes: written every five seconds it came to gigabytes an hour. What a crash
     * loses is found again when you are back there.
     */
    fun saveIfChanged(now: Boolean = false) {
        if (System.nanoTime() - leftTriedAt >= LEFT_EVERY) saveLeft()
        if (dirty && (now || System.nanoTime() - savedAt >= SAVE_EVERY)) saveNow()
    }

    private const val SAVE_EVERY = 30_000_000_000L

    /**
     * Writes the file as it is now, on [Saves]' thread: the lists are replaced on each change, never
     * changed in place, so the ones taken here stay as they are while being written.
     */
    private fun saveNow() {
        dirty = false
        savedAt = System.nanoTime()
        val path = file ?: return
        if (locked) return
        val contents = now()
        Saves.later(path.toString(), failed = { notSaved(path) }) { SafeFiles.writeString(path, write(contents)) }
    }

    /** Everything as it is now, to be written. */
    private fun now() = Contents(all, deleted, unread.unreadStructures, unread.unreadDeleted, Worlds.mains.orEmpty(), unread.version, unread.unknown)

    /** The file at [path] could not be written: tried again at the next save, and said once. On [Saves]' thread. */
    private fun notSaved(path: Path) {
        if (file != path) return
        dirty = true
        if (toldNotSaved) return
        toldNotSaved = true
        Minecraft.getInstance()?.execute {
            Menus.tell("Sky's Structure Map could not save your structures (see the log); it keeps trying. Is the disk full, or the file open somewhere?")
        }
    }

    /** What a structures file holds: what was read, and the entries that could not be, as they were. */
    class Contents(
        val structures: List<Structure> = emptyList(),
        val deleted: List<Structure> = emptyList(),
        val unreadStructures: List<JsonElement> = emptyList(),
        val unreadDeleted: List<JsonElement> = emptyList(),
        /** Which of the server's worlds is the main one, by dimension ([Worlds.mains]). */
        val mains: Map<String, String> = emptyMap(),
        /** The version of the file's format, a newer one's kept as it is. */
        val version: Int = VERSION,
        /** What else the file holds, by name, that this version does not know: written back as it was. */
        val unknown: Map<String, JsonElement> = emptyMap(),
    )

    private const val VERSION = 1

    /**
     * A structures file's text, with the entries that could not be read put back unchanged: each
     * structure on a line of its own, to be read and edited by hand, yet less than half as big as with a
     * line for each number.
     */
    fun write(contents: Contents): String = buildString {
        append("{\n\"version\": ").append(maxOf(contents.version, VERSION))
        for ((name, value) in contents.unknown) append(",\n").append(JsonPrimitive(name)).append(": ").append(value)
        if (contents.mains.isNotEmpty()) {
            append(",\n\"main_worlds\": ").append(JsonObject().also { o -> contents.mains.toSortedMap().forEach(o::addProperty) })
        }
        fun list(name: String, structures: List<Structure>, unread: List<JsonElement>) {
            append(",\n\"").append(name).append("\": [")
            var first = true
            for (entry in structures.asSequence().map(::toJson) + unread) {
                append(if (first) "\n" else ",\n").append(entry)
                first = false
            }
            append("\n]")
        }
        list("structures", contents.structures, contents.unreadStructures)
        if (contents.deleted.isNotEmpty() || contents.unreadDeleted.isNotEmpty()) list("deleted", contents.deleted, contents.unreadDeleted)
        append("\n}\n")
    }

    /**
     * A structures file's contents; null when it cannot be read at all. An entry that cannot be
     * read is kept as it was ([Contents.unreadStructures]), never dropped.
     */
    fun parse(text: String): Contents? {
        val json = try {
            JsonParser.parseString(text).asJsonObject
        } catch (e: Exception) {
            Log.error("Could not read the structures file", e)
            return null
        }
        fun list(name: String): Pair<List<Structure>, List<JsonElement>>? {
            val element = json.get(name)?.takeUnless { it.isJsonNull } ?: return emptyList<Structure>() to emptyList()
            if (!element.isJsonArray) return null
            val read = ArrayList<Structure>()
            val kept = ArrayList<JsonElement>()
            for (entry in element.asJsonArray) {
                try {
                    read.add(fromJson(entry.asJsonObject))
                } catch (e: Exception) {
                    Log.warn("Keeping an entry in \"{}\" that could not be read, as it was: {}", name, e.toString())
                    kept.add(entry)
                }
            }
            return read to kept
        }
        val structures = list("structures") ?: return null
        val deleted = list("deleted") ?: return null
        val mains = json.get("main_worlds")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet().orEmpty()
            .filter { it.value.isJsonPrimitive }.associate { it.key to it.value.asString }
        val version = json.get("version")?.let { runCatching { it.asInt }.getOrNull() } ?: VERSION
        val unknown = json.entrySet().filter { it.key !in KNOWN }.associate { it.key to it.value }
        return Contents(structures.first, deleted.first, structures.second, deleted.second, mains, version, unknown)
    }

    /**
     * Copies this world's structures file, as saved right now, into `backups/` beside it, named
     * after the world, the time and [label]; answers the copy. Done before a scan of Bobby's cache
     * adds to it, and (as it was read, [saved] false) before loading joins mineshafts saved in
     * pieces. Put back by hand: with the game closed, copy it over `<world>.json`.
     */
    fun backup(label: String, saved: Boolean = true): Path {
        val path = file ?: error("Not in a world")
        if (saved) {
            saveNow()
            Saves.flush()
        }
        if (!Files.exists(path)) error("Could not save $path")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))
        val name = path.fileName.toString().removeSuffix(".json")
        val target = path.resolveSibling("backups").resolve("${name}_${stamp}_${WorldFiles.safe(label)}.json")
        Files.createDirectories(target.parent)
        Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING)
        Log.info("Backed up {} structure(s) to {}", all.size, target)
        if (label in THINNED) thin(target.parent, name, WorldFiles.safe(label))
        return target
    }

    /** Lets go of all but the newest [BACKUPS_KEPT] copies of [name]'s file made for [label]: each is as big as the file. */
    private fun thin(folder: Path, name: String, label: String) {
        try {
            val copy = Regex(Regex.escape(name) + """_\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d_""" + Regex.escape(label) + """\.json""")
            val copies = Files.list(folder).use { all -> all.filter { copy.matches(it.name) }.toList() }.sortedByDescending { it.name }
            for (old in copies.drop(BACKUPS_KEPT)) Files.delete(old)
        } catch (e: Exception) {
            Log.warn("Could not thin out the backups: {}", e.toString())
        }
    }

    /** The copies made as a matter of course; one of a file that could not be read is never thrown away. */
    private val THINNED = setOf("before-bobby-scan", "before-joining-mineshafts")
    private const val BACKUPS_KEPT = 10

    /** The world you are in, as a person would name it and as its files are named: the server address as typed in the server list, or the single-player world's folder. */
    fun worldOf(minecraft: Minecraft): Pair<String, String>? {
        minecraft.currentServer?.ip?.let { address ->
            val name = address.trim().lowercase()
            return name to WorldFiles.ofServer(name)
        }
        val server = minecraft.singleplayerServer ?: return null
        return server.worldData.levelName to WorldFiles.ofSave(saveFolder(server).name)
    }

    private fun saveFolder(server: MinecraftServer): Path = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()

    /**
     * Single player's files were named after the world's name in the list, which two can share: see [WorldFiles.takeOver].
     * False when that failed (something else has the file open): the new one is missing then though there are structures, which
     * is not a world without any. Tried again on joining again.
     */
    private fun takeOverOldName(minecraft: Minecraft, folder: Path, key: String): Boolean {
        val server = minecraft.singleplayerServer ?: return true
        if (minecraft.currentServer != null) return true
        return try {
            val saves = Files.list(saveFolder(server).parent).use { all -> all.filter(Files::isDirectory).map { it.name }.toList() }
            WorldFiles.takeOver(folder, key, WorldFiles.ofSaveBefore(server.worldData.levelName), saves)
            true
        } catch (e: Exception) {
            Log.error("Could not take over this world's structures from the file named after it", e)
            false
        }
    }

    /**
     * Joins structures saved twice: before sightings were matched by the distance two can be
     * apart, one seen half on one visit and half on the next could be saved as two. The earliest
     * discovery is kept, with both boxes and all pieces.
     */
    private fun mergeDuplicates(result: Pair<List<Structure>, Int>) {
        val (kept, joined) = result
        if (joined > 0) {
            Log.info("Joined {} structure(s) that had been saved twice", joined)
            all = kept
            dirty = true
        }
    }

    /** [mergeDuplicates] without the file: the structures left, and how many were joined into others. */
    fun joinDuplicates(structures: List<Structure>): Pair<List<Structure>, Int> {
        val kept = ArrayList<Structure>()
        // Only one of the same kind in the same dimension can be the same: each is looked for among
        // those (where each sits in [kept]) rather than among all kept so far.
        // Dungeons, the most by far, are one only when they overlap: just among those standing near.
        val alike = HashMap<Triple<StructureType, String, Long>, ArrayList<Int>>()
        fun places(s: Structure): List<ArrayList<Int>> {
            val b = s.box
            val cells = if (s.type != StructureType.DUNGEON) listOf(0L)
            else ((b.minX shr CELL)..(b.maxX shr CELL)).flatMap { x -> ((b.minZ shr CELL)..(b.maxZ shr CELL)).map { z -> cellOf(x, z) } }
            return cells.map { alike.getOrPut(Triple(s.type, s.dimension, it)) { ArrayList() } }
        }
        var joined = 0
        for (s in structures.sortedBy { it.discovered }) {
            val same = places(s)
            val index = same.mapNotNull { near -> near.firstOrNull { sameSaved(kept[it], s) } }.minOrNull() ?: -1
            if (index < 0) {
                same.forEach { it.add(kept.size) }
                kept.add(s)
                continue
            }
            val k = kept[index]
            // Of either copy, whichever box is kept; what a newer version saved with them too.
            val flags = { t: Structure -> t.copy(outlined = k.outlined || s.outlined, completed = k.completed || s.completed,
                discovered = minOf(k.discovered, s.discovered), unknown = s.unknown + k.unknown) }
            kept[index] = when {
                // The box and pieces known whole stand; only the flags of the other copy are kept.
                k.exact -> flags(k)
                s.exact -> flags(s.copy(id = k.id))
                // An exact box (a monument, a wreck) stays as it was; the rest grow to cover both.
                else -> flags(k.copy(
                    box = if (Specs.of(s.type).reach == null) k.box else k.box.union(s.box),
                    centre = k.centre ?: s.centre,
                    pieces = k.pieces + s.pieces.filter { p -> k.pieces.none { it.box == p.box } },
                ))
            }
            joined++
        }
        return kept to joined
    }

    /**
     * Joins the saved mineshafts that are pieces of one ([joinedMineshafts]), in [dimension] (every
     * one when null) and only those with no room of their own that overlap [near] (every one when
     * null). Answers which ids went into which, for groups tied to those saved to follow.
     */
    fun joinMineshafts(dimension: String? = null, near: Box? = null): Map<String, String> {
        val (kept, into) = joinedMineshafts(all, dimension, near)
        if (into.isNotEmpty()) {
            all = kept
            dirty = true
            Log.info("Joined {} mineshaft(s) seen in pieces into the mineshafts they are", into.size)
        }
        return into
    }

    /**
     * [structures] with each mineshaft whose start room was never seen joined into the one it is a
     * piece of: the one whose room reaches over [JOIN_SHARE] of it or more (the game lays every piece
     * within that reach), else one also room-less within [JOIN_GAP] of it; while the two together are
     * no bigger than a mineshaft's box can be: as wide and high as a room's reach ([MineshaftPieces.reachOf]),
     * and no wider than [JOIN_ACROSS] without a room (in testing the widest was 198 and
     * the highest 45). Neither is cut to fit: what is seen of either stays marked. Never two that each
     * have a room. One known whole ([Structure.exact]) keeps its box: a piece mostly inside it
     * ([JOIN_INSIDE]) goes into it, bringing only its completed and outline marks. One mineshaft split in two is worse than
     * two joined: in testing, this took those saved in two or more
     * pieces from 139 to 41, and marked more of their corridors. Answers the structures left and which
     * ids went into which.
     */
    fun joinedMineshafts(structures: List<Structure>, dimension: String?, near: Box?): Pair<List<Structure>, Map<String, String>> {
        val list = structures.toMutableList<Structure?>()
        fun hasRoom(s: Structure) = s.centre?.let { !MineshaftPieces.isStretch(it) } == true
        fun volume(b: Box) = b.sizeX.toLong() * b.sizeY * b.sizeZ
        fun shared(a: Box, b: Box): Long {
            val x = minOf(a.maxX, b.maxX) - maxOf(a.minX, b.minX) + 1
            val y = minOf(a.maxY, b.maxY) - maxOf(a.minY, b.minY) + 1
            val z = minOf(a.maxZ, b.maxZ) - maxOf(a.minZ, b.minZ) + 1
            return if (x <= 0 || y <= 0 || z <= 0) 0 else x.toLong() * y * z
        }
        fun fits(b: Box, across: Int) = maxOf(b.sizeX, b.sizeZ) <= across && b.sizeY <= MineshaftPieces.MOST_HIGH
        val shafts = list.indices.filter { i -> list[i]!!.let { it.type == StructureType.MINESHAFT && (dimension == null || it.dimension == dimension) } }
        val into = LinkedHashMap<String, String>()
        val reachOut = JOIN_GAP + MineshaftPieces.REACH
        var changed = true
        while (changed) {
            changed = false
            // Where each stands, by cells of the grid, its box grown as far as it can join from.
            val cells = HashMap<Long, MutableList<Int>>()
            for (i in shafts) {
                val b = list[i]?.box?.grow(reachOut) ?: continue
                for (cx in (b.minX shr CELL)..(b.maxX shr CELL)) for (cz in (b.minZ shr CELL)..(b.maxZ shr CELL)) {
                    cells.getOrPut(cellOf(cx, cz)) { ArrayList() }.add(i)
                }
            }
            val guests = shafts.filter { i -> list[i]?.let { !it.exact && !hasRoom(it) && (near == null || it.box.overlaps(near)) } == true }
                .sortedBy { volume(list[it]!!.box) }
            for (g in guests) {
                val guest = list[g] ?: continue
                val b = guest.box
                val around = HashSet<Int>()
                for (cx in (b.minX shr CELL)..(b.maxX shr CELL)) for (cz in (b.minZ shr CELL)..(b.maxZ shr CELL)) cells[cellOf(cx, cz)]?.let(around::addAll)
                var host = -1
                var rank = 0
                var score = Double.NEGATIVE_INFINITY
                var joined: Box? = null
                for (h in around) {
                    val other = list[h] ?: continue
                    if (h == g || other.place != guest.place) continue
                    if (other.exact) {
                        val share = shared(b, other.box).toDouble() / volume(b)
                        if (share < JOIN_INSIDE || (rank == 3 && share <= score)) continue
                        host = h
                        rank = 3
                        score = share
                        joined = other.box
                    } else if (hasRoom(other)) {
                        val reach = MineshaftPieces.reachOf(other.centre!!)
                        val share = shared(b, reach).toDouble() / volume(b)
                        val both = other.box.union(b)
                        if (share < JOIN_SHARE || !fits(both, reach.sizeX) || rank > 2 || (rank == 2 && share <= score)) continue
                        host = h
                        rank = 2
                        score = share
                        joined = both
                    } else {
                        val gap = other.box.gap(b)
                        val both = other.box.union(b)
                        if (gap > JOIN_GAP || !fits(both, JOIN_ACROSS) || rank > 1 || (rank == 1 && -gap <= score)) continue
                        host = h
                        rank = 1
                        score = -gap.toDouble()
                        joined = both
                    }
                }
                if (host < 0) continue
                val kept = list[host]!!
                // One known whole keeps its box and all but the piece's completed and outline marks.
                list[host] = if (kept.exact) kept.copy(completed = kept.completed || guest.completed, outlined = kept.outlined || guest.outlined)
                else kept.copy(box = joined!!, completed = kept.completed || guest.completed, outlined = kept.outlined || guest.outlined,
                    discovered = minOf(kept.discovered, guest.discovered))
                list[g] = null
                into[guest.id] = kept.id
                changed = true
            }
        }
        // One joined into another that was then joined on goes to the last.
        for (id in into.keys.toList()) {
            var to = into.getValue(id)
            while (to in into) to = into.getValue(to)
            into[id] = to
        }
        return list.filterNotNull() to into
    }

    private fun cellOf(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

    private const val JOIN_GAP = 64
    private const val JOIN_SHARE = 0.3
    private const val JOIN_INSIDE = 0.5
    private const val JOIN_ACROSS = MineshaftPieces.MOST_WIDE
    private const val CELL = 7

    /**
     * Whether two saved structures are one saved twice. By their boxes ([Specs.sameStructure]) when
     * neither is [Structure.exact]; two exact ones are always two (fortresses can overlap); an exact one and one seen are one only when their
     * pieces overlap. Never two with centres of their own ([twoCentres]).
     */
    fun sameSaved(a: Structure, b: Structure): Boolean {
        if (a.type != b.type || a.dimension != b.dimension || a.world != b.world) return false
        if (a.exact && b.exact) return false
        if (twoCentres(a.centre, b.centre)) return false
        if (a.exact || b.exact) return piecesOverlap(a, b)
        return Specs.sameStructure(a.type, a.box, b.box) && !twoFortresses(a, b) && !twoMineshafts(a, b)
    }

    /**
     * How many of the [pieces] of a group seen at [box] overlap [saved]'s own. A kind without
     * pieces (an ancient city) counts as its box: 1 when the boxes overlap.
     */
    fun shared(saved: Structure, box: Box, pieces: List<Piece>): Int =
        if (pieces.isEmpty() || saved.pieces.isEmpty()) (if (saved.box.overlaps(box)) 1 else 0)
        else pieces.count { p -> saved.pieces.any { it.box.overlaps(p.box) } }

    /**
     * Whether a group seen at [box] with [pieces] may be [saved]. One known whole ([Structure.exact]) only when it shares some ([shared]): two fortresses can stand
     * side by side or on top of each other, and a group of bricks seen across both must not be
     * taken for either by distance alone.
     */
    fun mayBe(saved: Structure, box: Box, pieces: List<Piece>): Boolean = !saved.exact || shared(saved, box, pieces) > 0

    /** Of the structures saved [near] a group seen at [box] with [pieces], the one it is ([mayBe]): the one sharing most with it. */
    fun savedFor(box: Box, pieces: List<Piece>, near: List<Structure>): Structure? =
        near.filter { mayBe(it, box, pieces) }.maxByOrNull { shared(it, box, pieces) }

    /** Any piece of one overlapping any piece of the other; a structure without pieces counts as its box. */
    private fun piecesOverlap(a: Structure, b: Structure): Boolean {
        val pa = a.pieces.map { it.box }.ifEmpty { listOf(a.box) }
        val pb = b.pieces.map { it.box }.ifEmpty { listOf(b.box) }
        return pa.any { x -> pb.any { x.overlaps(it) } }
    }

    /**
     * Whether two saved fortresses are certainly two: together they would hold more crossroads
     * than one fortress has ([FortressPieces.MOST_CROSSROADS]). Fortresses close together or on
     * top of each other are within each other's span, so nearness alone would join them.
     */
    fun twoFortresses(a: Structure, b: Structure): Boolean {
        if (a.type != StructureType.FORTRESS) return false
        return FortressPieces.tooManyCrossroads(a.pieces, b.pieces)
    }

    /**
     * Whether two saved mineshafts may be two: unless both were saved from the same start room.
     * They cross and touch each other, and every load joined the ones within 24 blocks: 191 on one
     * load, one grown to 484 by 423 blocks.
     */
    fun twoMineshafts(a: Structure, b: Structure): Boolean =
        a.type == StructureType.MINESHAFT && (a.centre == null || a.centre != b.centre)

    /** Whether two ancient cities or mineshafts are certainly two: each has a centre seen, and they are not the same one. */
    fun twoCentres(a: Box?, b: Box?): Boolean = a != null && b != null && !a.overlaps(b)

    /**
     * The saved structure already starting in the square [type]'s start at [start] would share
     * ([Placement.square]), from another chunk: the game starts only one there, so both cannot be.
     */
    fun startTaken(type: StructureType, dimension: String, start: Pair<Int, Int>): Structure? {
        val square = Placement.square(type, start.first, start.second) ?: return null
        // One saved before starts were kept has its start worked out from its box, where it can be.
        return inDimension(dimension).firstOrNull { s ->
            if (s.type != type) return@firstOrNull false
            val its = s.start ?: Placement.startFromBox(s.type, s.box) ?: return@firstOrNull false
            its != start && Placement.square(s.type, its.first, its.second) == square
        }
    }

    /** Whether [type] at [box] in [dimension] is one you deleted. */
    fun isDeleted(type: StructureType, dimension: String, box: Box, world: String? = Worlds.of(dimension)): Boolean =
        deleted.any { it.type == type && it.dimension == dimension && it.world == world && Specs.sameStructure(type, it.box, box) }

    /**
     * Forgets the structures deleted within [reach] of a spot, so they can be found again. Answers
     * how many. This is what "look again" does: a delete otherwise stands for good, and a group
     * found where one was deleted is thrown away without a word.
     */
    fun forgetDeletedNear(dimension: String, x: Int, z: Int, reach: Double): Int {
        val world = Worlds.of(dimension)
        val near = deleted.filter { it.dimension == dimension && it.world == world && it.box.horizontalDistance(x.toDouble(), z.toDouble()) <= reach }
        deleted = deleted - near.toSet()
        if (near.isNotEmpty()) saveNow()
        return near.size
    }

    /** Takes [type] at [box] off the deleted list, when you add it back yourself (from a share). */
    fun undelete(type: StructureType, dimension: String, box: Box) {
        val world = Worlds.of(dimension)
        deleted = deleted.filterNot { it.type == type && it.dimension == dimension && it.world == world && Specs.sameStructure(type, it.box, box) }
    }

    /**
     * [read], tried again for a while where something else has the file open (a virus scanner, a backup): it is over in
     * a moment, and given up on, nothing found in this world would be saved until you join again. Off the game's thread,
     * and no longer than [wanted]: you may have left.
     */
    fun readPatiently(path: Path, tries: Int = 40, wait: Long = 500L, wanted: () -> Boolean = { true }): Contents? {
        // Seen there once, it is not a world without one when it is gone for a moment: it is being replaced, say.
        var there = false
        for (i in 1 until tries) {
            try {
                if (Files.exists(path)) there = true else if (!there) return Contents()
                return parse(Files.readString(path))
            } catch (e: java.nio.charset.CharacterCodingException) {
                break
            } catch (e: java.io.IOException) {
                if (i == 1) Log.warn("Could not read {} yet, trying again for a while: {}", path, e.toString())
                if (!wanted()) return null
                Thread.sleep(wait)
            }
        }
        return if (there && !Files.exists(path)) null else read(path)
    }

    /** The file at [path] ([parse]); empty when there is none yet, null when it cannot be read. */
    private fun read(path: Path): Contents? {
        if (!Files.exists(path)) return Contents()
        return try {
            parse(Files.readString(path))
        } catch (e: Exception) {
            Log.error("Could not read $path", e)
            null
        }
    }

    private fun toJson(structure: Structure) = JsonObject().apply {
        addProperty("id", structure.id)
        addProperty("type", structure.type.id)
        addProperty("dimension", structure.dimension)
        val b = structure.box
        add("box", JsonArray().also { a -> listOf(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ).forEach(a::add) })
        addProperty("discovered", structure.discovered)
        structure.world?.let { addProperty("world", it) }
        structure.variant?.let { addProperty("variant", it) }
        if (structure.outlined) addProperty("outlined", true)
        if (structure.completed) addProperty("completed", true)
        if (structure.exact) addProperty("exact", true)
        structure.centre?.let { c -> add("centre", JsonArray().also { a -> listOf(c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ).forEach(a::add) }) }
        structure.start?.let { (x, z) -> add("start", JsonArray().also { a -> a.add(x); a.add(z) }) }
        if (structure.pieces.isNotEmpty()) add("pieces", JsonArray().also { a ->
            structure.pieces.forEach { p ->
                a.add(JsonObject().apply {
                    addProperty("kind", p.kind)
                    val pb = p.box
                    add("box", JsonArray().also { c -> listOf(pb.minX, pb.minY, pb.minZ, pb.maxX, pb.maxY, pb.maxZ).forEach(c::add) })
                })
            }
        })
        for ((name, value) in structure.unknown) add(name, value)
    }

    private fun fromJson(json: JsonObject): Structure {
        val box = json.getAsJsonArray("box").map { it.asInt }
        require(box.size == 6) { "box needs 6 numbers" }
        return Structure(
            id = json.get("id").asString,
            type = StructureType.byId(json.get("type").asString) ?: error("unknown type ${json.get("type")}"),
            dimension = json.get("dimension").asString,
            box = Box.between(box[0], box[1], box[2], box[3], box[4], box[5]).also { require(it.isPossible()) { "no structure has the box $it" } },
            world = json.get("world")?.asString,
            discovered = json.get("discovered")?.asLong ?: 0L,
            variant = json.get("variant")?.asString,
            outlined = json.get("outlined")?.asBoolean ?: false,
            completed = json.get("completed")?.asBoolean ?: false,
            exact = json.get("exact")?.asBoolean ?: false,
            // Only a help in telling cities apart: one that cannot be read is left out, not the city.
            centre = runCatching { json.getAsJsonArray("centre")?.map { it.asInt }?.takeIf { it.size == 6 } }.getOrNull()
                ?.let { Box(it[0], it[1], it[2], it[3], it[4], it[5]) }?.takeIf { it.isPossible() },
            start = runCatching { json.getAsJsonArray("start")?.map { it.asInt }?.takeIf { it.size == 2 } }.getOrNull()?.let { it[0] to it[1] },
            pieces = json.getAsJsonArray("pieces")?.mapNotNull { element ->
                val p = element.asJsonObject
                val pb = p.getAsJsonArray("box")?.map { it.asInt }?.takeIf { it.size == 6 } ?: return@mapNotNull null
                val at = Box(pb[0], pb[1], pb[2], pb[3], pb[4], pb[5]).takeIf { it.isPossible() } ?: return@mapNotNull null
                Piece(p.get("kind")?.asString ?: return@mapNotNull null, at)
            } ?: emptyList(),
            unknown = json.entrySet().filter { it.key !in KNOWN_OF_ONE }.associate { it.key to it.value },
        )
    }

    /** What this version knows of a file, and of a structure in it; the rest is kept as it is. */
    private val KNOWN = setOf("version", "main_worlds", "structures", "deleted")
    private val KNOWN_OF_ONE = setOf("id", "type", "dimension", "box", "discovered", "world", "variant", "outlined", "completed", "exact", "centre", "start", "pieces")
}
