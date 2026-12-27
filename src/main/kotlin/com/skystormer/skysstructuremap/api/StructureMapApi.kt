package com.skystormer.skysstructuremap.api

import com.skystormer.skysstructuremap.Addons
import com.skystormer.skysstructuremap.Box
import com.skystormer.skysstructuremap.Config
import com.skystormer.skysstructuremap.Menus
import com.skystormer.skysstructuremap.Piece
import com.skystormer.skysstructuremap.Structure
import com.skystormer.skysstructuremap.StructureShare
import com.skystormer.skysstructuremap.StructureStore
import com.skystormer.skysstructuremap.StructureType
import com.skystormer.skysstructuremap.Tracker
import com.skystormer.skysstructuremap.Worlds
import java.nio.file.Path

/**
 * Sky's Structure Map's add-on API: all another mod should call. Everything else in this mod may
 * change from one version to the next; this does not. Within an API [version], nothing here is
 * taken away or changed: only added to, and [version] goes up when something is added.
 *
 * Its values are its own, never the mod's insides: kinds by their id (`village`, `end_city`, the
 * ids [kinds] lists), boxes as [ApiBox], structures as [ApiStructure].
 *
 * An add-on that works without this mod checks first, and only then touches anything here:
 * `FabricLoader.getInstance().isModLoaded("skysstructuremap")`, then that this class is there
 * (`Class.forName("com.skystormer.skysstructuremap.api.StructureMapApi")`: versions before the API
 * have none) and that [version] is at least the one it needs.
 *
 * Calls are made on the game's (client) thread unless said otherwise.
 */
object StructureMapApi {

    /** This API's version: 2, which added [placeKey] and what takes one. Read it, never copy it into your mod as a constant. */
    @JvmStatic
    val version: Int get() = 2

    // The world

    /**
     * The world you are in, as this mod names its files (a server's address, or `singleplayer-`
     * and the world's folder), once its structures have been read; null outside a world or while
     * they are still being read, or when the file could not be read: nothing found is then known, which is
     * not the same as nothing having been found. Any thread.
     */
    @JvmStatic
    val worldKey: String? get() = if (StructureStore.isOpen && !StructureStore.loading && !StructureStore.locked) StructureStore.fileKey else null

    /** The folder this mod keeps each world's files in, for an add-on to keep its own beside them; null outside a world. */
    @JvmStatic
    val worldFolder: Path? get() = StructureStore.folder

    /**
     * The very world you are in: [worldKey], with a mark added in any but the server's main one, as several can
     * stand behind one address. Null until it is known which that is. In the main world it covers every dimension;
     * in another only the one you are in, as each dimension's world is told by itself. Pass it to the calls that take
     * one: they do nothing once you are somewhere else, so one world's structures never go in with another's. Any
     * thread. Since version 2.
     */
    @JvmStatic
    val placeKey: String?
        get() {
            val key = worldKey ?: return null
            val here = Worlds.here?.takeIf { Worlds.settled } ?: return null
            return Worlds.of(here)?.let { "$key~%08x".format(it.hashCode()) } ?: key
        }

    /** Of [place] ([placeKey]): the dimension it is of and its world, or null when you are not there (any more). */
    private fun placeOf(place: String): Pair<String, String?>? {
        val here = Worlds.here ?: return null
        val world = Worlds.of(here)
        return (here to world).takeIf { placeKey == place }
    }

    // Settings

    /** Whether this mod shows anything on the maps at all (its own switch for everything). Any thread. */
    @JvmStatic
    val showing: Boolean get() = Config.show

    /** Every kind of structure this mod knows, in the order its legend lists them. Any thread. */
    @JvmStatic
    fun kinds(): List<ApiKind> = KINDS

    /** The kind with [id], or null if this version does not know it. Any thread. */
    @JvmStatic
    fun kind(id: String): ApiKind? = KINDS_BY_ID[id]

    /** Whether the player sends [kind] to friends (the settings' Sharing tab). False for a kind not known. Any thread. */
    @JvmStatic
    fun isSent(kind: String): Boolean = StructureType.byId(kind)?.let(Config::isSent) ?: false

    /** Whether the player takes [kind] from friends (the settings' Sharing tab). False for a kind not known. Any thread. */
    @JvmStatic
    fun isReceived(kind: String): Boolean = StructureType.byId(kind)?.let(Config::isReceived) ?: false

    /**
     * Says this add-on shares structures with other players: the settings then show a Sharing tab,
     * where the player picks which kinds are sent ([isSent]) and taken ([isReceived]).
     */
    @JvmStatic
    fun sharesStructures() {
        Addons.sharing = true
    }

    // The structures found

    // A server can have several worlds behind one address ([Worlds]). Version 1 knows only its main one, so an
    // add-on sharing structures never mixes two worlds, nor takes going to another for everything having been deleted.

    /** Every structure found in this server's main world (nearly every server has only the one), in every dimension. Any thread. */
    @JvmStatic
    fun structures(): List<ApiStructure> = StructureStore.inMainWorld.map(::toApi)

    /** The structures found in the main world's [dimension] (`minecraft:overworld`, say). */
    @JvmStatic
    fun structuresIn(dimension: String): List<ApiStructure> = StructureStore.inDimension(dimension, world = null).map(::toApi)

    /**
     * Every structure found in [place] ([placeKey]), or null when you are not there (any more): never an empty list for
     * one that only could not be told. The same list while nothing changed. Any thread. Since version 2.
     */
    @JvmStatic
    fun structures(place: String): List<ApiStructure>? {
        val (here, world) = placeOf(place) ?: return null
        val from = if (world == null) StructureStore.inMainWorld else StructureStore.inDimension(here, world)
        val list = converted?.takeIf { it.first === from }?.second ?: from.map(::toApi).also { converted = from to it }
        // Left meanwhile: the list may be the emptied one.
        return list.takeIf { placeKey == place }
    }

    @Volatile private var converted: Pair<List<Structure>, List<ApiStructure>>? = null

    /** The structures found in [dimension] of [place]; none when you are not there (any more). Since version 2. */
    @JvmStatic
    fun structuresIn(place: String, dimension: String): List<ApiStructure> {
        val (here, world) = placeOf(place) ?: return emptyList()
        return if (world != null && dimension != here) emptyList() else StructureStore.inDimension(dimension, world).map(::toApi)
    }

    /** The structure with [id], or null. */
    @JvmStatic
    fun structure(id: String): ApiStructure? = StructureStore.byId(id)?.let(::toApi)

    /**
     * Puts [structure] on the map as found, or replaces the one with its id. Saved within half a
     * minute. Answers false, and does nothing, for a kind this version does not know, a box no
     * structure could have, a dimension that is not an id, an empty id, outside a world, or while the
     * structures file could not be read and nothing can be saved. One the
     * player deleted is put on the map all the same, and [isDeleted] still says so: ask that first to leave those alone.
     * One known whole ([Structure.exact]) keeps its box and pieces: only its completed tick changes.
     */
    @JvmStatic
    fun put(structure: ApiStructure): Boolean = put(structure, world = null)

    /** [put] in [place] ([placeKey]): also false when you are not there (any more), for a dimension it does not cover, or for the id of one in another place. Since version 2. */
    @JvmStatic
    fun put(place: String, structure: ApiStructure): Boolean {
        val (here, world) = placeOf(place) ?: return false
        if (world != null && structure.dimension != here) return false
        StructureStore.byId(structure.id)?.let { if (it.world != world) return false }
        return put(structure, world)
    }

    private fun put(structure: ApiStructure, world: String?): Boolean {
        if (!StructureStore.isOpen || StructureStore.locked) return false
        val given = fromApi(structure) ?: return false
        if (!given.box.isPossible() || !StructureShare.isDimension(given.dimension) || given.id.isBlank() || given.id == Menus.DELETED) return false
        val old = StructureStore.byId(given.id)
        // What this API does not pass on stays as it was: its world, and the player's own switch for its outline.
        val s = when {
            old == null -> given.copy(world = world)
            old.exact -> old.copy(completed = given.completed)
            else -> given.copy(world = old.world, outlined = old.outlined, unknown = old.unknown)
        }
        StructureStore.put(s)
        if (s.world != Worlds.of(s.dimension)) return true
        // It may already be in view but not visited: it is the saved one now, as a paste does.
        Tracker.detections.filter { it.storedId == null && it.type == s.type && it.dimension == s.dimension && it.box?.overlaps(s.box) == true }
            .forEach { it.storedId = s.id }
        return true
    }

    /**
     * Takes the structure with [id] off the map, without counting it as deleted by the player:
     * seen again, it is found as any other. For one an add-on put there and takes back.
     */
    @JvmStatic
    fun remove(id: String) {
        StructureStore.drop(id)
        Tracker.detections.filter { it.storedId == id }.forEach { it.storedId = null }
    }

    /** Whether the player deleted a structure of [kind] in [dimension] at [box] (deleted ones are not added back when seen). */
    @JvmStatic
    fun isDeleted(kind: String, dimension: String, box: ApiBox): Boolean =
        isDeleted(kind, dimension, box, null)

    /** [isDeleted] in [place] ([placeKey]). Since version 2. */
    @JvmStatic
    fun isDeleted(place: String, kind: String, dimension: String, box: ApiBox): Boolean {
        val (here, world) = placeOf(place) ?: return false
        if (world != null && dimension != here) return false
        return isDeleted(kind, dimension, box, world)
    }

    // A box no structure could have is none that was deleted, nor the same as any: so far across that its size overflows, it passed for near everything.
    private fun isDeleted(kind: String, dimension: String, box: ApiBox, world: String?): Boolean {
        val type = StructureType.byId(kind) ?: return false
        return box.toBox().let { it.isPossible() && StructureStore.isDeleted(type, dimension, it, world) }
    }

    /**
     * Whether [a] and [b] are one structure, as this mod tells: the same kind and dimension, boxes
     * that are one, and nothing (crossroads, centres, start rooms) saying they are two. Any thread.
     */
    @JvmStatic
    fun isSame(a: ApiStructure, b: ApiStructure): Boolean {
        if (!a.box.toBox().isPossible() || !b.box.toBox().isPossible()) return false
        // One saved here is matched as it is saved, those known whole and all; the other is then taken to be of the same world.
        fun saved(s: ApiStructure) = StructureStore.byId(s.id)?.takeIf { it.type.id == s.kind && it.dimension == s.dimension }
        val savedA = saved(a)
        val savedB = saved(b)
        if (savedA != null && savedA.id == savedB?.id) return true
        val x = savedA ?: fromApi(a)?.copy(world = savedB?.world) ?: return false
        val y = savedB ?: fromApi(b)?.copy(world = savedA?.world) ?: return false
        return x.box.isPossible() && y.box.isPossible() && StructureStore.sameSaved(x, y)
    }

    // Hiding

    /** Asked, for each structure about to be drawn, whether it is left off the maps for now. Any thread, often: keep it quick. */
    fun interface Hider {
        fun hides(id: String, kind: String): Boolean
    }

    /** Adds [hider]: the structures it says are hidden are left off the maps (and stay saved). Any thread. */
    @JvmStatic
    fun addHider(hider: Hider) {
        Addons.addStructureHider { hider.hides(it.id, it.type.id) }
    }

    /** Call when what a [Hider] hides may have changed: what is drawn is worked out again. Any thread. */
    @JvmStatic
    fun hidingChanged() = Addons.hidingChanged()

    private val KINDS: List<ApiKind> = StructureType.entries.map { ApiKind(it.id, it.displayName, it.plural, it.dimension) }
    private val KINDS_BY_ID: Map<String, ApiKind> = KINDS.associateBy { it.id }

    private fun toApi(s: Structure) = ApiStructure(
        id = s.id, kind = s.type.id, dimension = s.dimension, box = s.box.toApi(), discovered = s.discovered,
        variant = s.variant, completed = s.completed, pieces = s.pieces.map { ApiPiece(it.kind, it.box.toApi()) },
        centre = s.centre?.toApi(), startChunk = s.start,
    )

    private fun fromApi(s: ApiStructure): Structure? {
        val type = StructureType.byId(s.kind) ?: return null
        return Structure(
            s.id, type, s.dimension, s.box.toBox(), s.discovered, s.variant,
            pieces = s.pieces.map { Piece(it.kind, it.box.toBox()) }.filter { it.box.isPossible() }, completed = s.completed,
            centre = s.centre?.toBox()?.takeIf { it.isPossible() }, start = s.startChunk,
        )
    }

    private fun Box.toApi() = ApiBox(minX, minY, minZ, maxX, maxY, maxZ)
    private fun ApiBox.toBox() = Box(minX, minY, minZ, maxX, maxY, maxZ)
}

/** A kind of structure: its [id] (as the API names kinds), its [name] and [plural] as shown, and the [dimension] it is found in. */
class ApiKind(val id: String, val name: String, val plural: String, val dimension: String) {
    override fun toString() = id
}

/** A box of blocks, corners included. */
data class ApiBox(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int)

/** A piece of a structure (a fortress's room or bridge), of a [kind] this mod names. */
data class ApiPiece(val kind: String, val box: ApiBox)

/**
 * A structure as the API passes it. [id] is this mod's own for it (any text for a new one: a
 * random UUID, say); [kind] is a kind's id; [discovered] is when, in ms since 1970; [pieces],
 * [centre] (an ancient city's centre or a mineshaft's start room) and [startChunk] (the chunk the
 * game started it in) help tell two close together apart, and may be left empty.
 *
 * Plain on purpose: later versions add to it only with a new constructor, keeping this one.
 */
class ApiStructure(
    val id: String,
    val kind: String,
    val dimension: String,
    val box: ApiBox,
    val discovered: Long,
    val variant: String? = null,
    val completed: Boolean = false,
    val pieces: List<ApiPiece> = emptyList(),
    val centre: ApiBox? = null,
    val startChunk: Pair<Int, Int>? = null,
) {
    /** The same structure with [completed] as given. */
    fun withCompleted(completed: Boolean) = ApiStructure(id, kind, dimension, box, discovered, variant, completed, pieces, centre, startChunk)

    override fun equals(other: Any?) = other is ApiStructure && id == other.id && kind == other.kind && dimension == other.dimension &&
        box == other.box && discovered == other.discovered && variant == other.variant && completed == other.completed &&
        pieces == other.pieces && centre == other.centre && startChunk == other.startChunk

    override fun hashCode() = id.hashCode() * 31 + box.hashCode()

    override fun toString() = "$kind $id in $dimension at $box"
}
