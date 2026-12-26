package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.xaero.XaeroWorld
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel

/**
 * What the map mod says of the worlds of the server you are on: its id for each dimension's world,
 * whether it has settled on the one you are in, and whether the player picks it by hand.
 */
class WorldReading(val ids: Map<String, String>, val settled: Boolean, val byHand: Boolean)

/**
 * Which world of a server you are in, dimension by dimension, as the map mod tells them apart
 * ([XaeroWorld]). One address can front several worlds, a lobby and a survival world, say, whose
 * dimensions have the same names. Each structure is saved with its world ([Structure.world]) and
 * shown only on that world's map, so the structures always go with the map they are drawn on.
 *
 * The main world is null: the first one you were in, in each dimension, since worlds were told
 * apart ([mains], kept in the structures file). Everything saved before is taken to be in it, so an
 * update never takes a structure off your map, whatever id the map mod has for your only world.
 */
object Worlds {

    /** Ticks to wait for the map mod to settle, before going by the last world known. */
    private const val NO_MAP_TICKS = 200
    private const val UNSETTLED_TICKS = 600

    /** The world of each dimension that is not the main one. Replaced whole: read from any thread. */
    @Volatile
    var ids: Map<String, String> = emptyMap()
        private set

    /** Whether the world you are in is known. Nothing found is looked at or saved before it is. */
    @Volatile
    var settled = false
        private set

    /** The map mod's id of each dimension's main world; null while the structures file is not read yet. */
    @Volatile
    var mains: Map<String, String>? = null
        private set

    /** The map mod's id for each dimension, main or not. */
    private var read: Map<String, String> = emptyMap()

    /** The dimension you are in, once its world is known ([settled]). */
    @Volatile
    var here: String? = null
        private set

    /** The world each dimension was in when you were last in it and that was known. */
    private val last = HashMap<String, String?>()

    private var level: ClientLevel? = null
    private var waited = 0

    /** The structures file has been read: [mains] is what it says. */
    fun open(mains: Map<String, String>) {
        this.mains = mains
    }

    /** [dimension]'s world, null for the main one. */
    fun of(dimension: String): String? = ids[dimension]

    /** [dimension] with its world, to keep something for each by; the dimension alone in the main world. */
    fun key(dimension: String): String = of(dimension)?.let { "$dimension@$it" } ?: dimension

    /**
     * Each tick, before anything found is looked at. Answers whether the world of the dimension you
     * are in is another now than when last known: picked on the map, or the server sent you on to it.
     */
    fun tick(minecraft: Minecraft): Boolean {
        val now = minecraft.level ?: return false
        val changedLevel = now !== level
        if (changedLevel) {
            level = now
            unsettle()
        }
        // A world on this computer has a file of its own.
        if (minecraft.hasSingleplayerServer()) {
            here = dimensionId(now)
            settled = true
            return false
        }
        return take(XaeroWorld.read(now), dimensionId(now))
    }

    /** Loaded anew: which world it is of has to be told again. */
    internal fun unsettle() {
        settled = false
        waited = 0
    }

    /** [tick] apart from the game: takes in [reading] for the dimension you are in, [here]. */
    fun take(reading: WorldReading?, here: String): Boolean {
        // What is saved comes first: it says which world is the main one.
        val known = mains ?: return false
        if (reading != null && (reading.settled || settled)) {
            read = read + reading.ids
            val id = read[here]
            if (reading.settled && id != null && here !in known) {
                mains = known + (here to id)
                StructureStore.worldsChanged()
            }
            val next = others(read, mains.orEmpty())
            if (next != ids) ids = next
        }
        this.here = here
        if (!settled) settled = reading?.settled == true || waitedEnough(reading)
        if (!settled) return false
        val changed = here in last && last[here] != of(here)
        last[here] = of(here)
        return changed
    }

    private fun waitedEnough(reading: WorldReading?): Boolean {
        waited++
        if (reading?.byHand == true) {
            if (waited == NO_MAP_TICKS) Menus.tell("Pick this world's map on Xaero's world map: structures are saved with it, and none are until then")
            return false
        }
        if (waited < if (reading == null) NO_MAP_TICKS else UNSETTLED_TICKS) return false
        Log.warn("Xaero's World Map has not settled on a world; structures go by the last one known")
        return true
    }

    /** On leaving, and on joining again without having left. */
    fun leave() {
        ids = emptyMap()
        read = emptyMap()
        mains = null
        here = null
        settled = false
        level = null
        waited = 0
        last.clear()
    }

    /** Of the worlds [read], those that are not their dimension's main one. A dimension with none known to be is in it. */
    fun others(read: Map<String, String>, mains: Map<String, String>): Map<String, String> =
        read.filter { (dimension, id) -> mains[dimension].let { it != null && it != id } }
}
