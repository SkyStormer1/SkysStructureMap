package com.skystormer.skysstructuremap

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import java.nio.file.Files
import kotlin.math.hypot

/**
 * Round borders, set by hand for each server and dimension, for the ghast autopilot ([GhastPilot]):
 * a server's plugin often keeps players inside a circle the game itself knows nothing of, while the
 * game's own square border is far too big to sweep. Kept in `config/skysstructuremap/<server>.borders.json`.
 */
object RoundBorders {

    /** A circle of [radius] blocks round [x], [z]. */
    open class Border(val x: Double, val z: Double, val radius: Double) {
        /** Whether the middle of chunk [chunkX], [chunkZ] is past the border, with [margin] blocks to spare. */
        fun outside(chunkX: Int, chunkZ: Int, margin: Double = 0.0): Boolean =
            hypot(chunkX * 16 + 8 - x, chunkZ * 16 + 8 - z) > radius + margin
    }

    private var key: String? = null
    private var borders: Map<String, Border> = emptyMap()

    /** [dimension]'s round border on this server, if one is set: by hand, or else one an add-on knows of. */
    fun of(dimension: String?): Border? =
        dimension?.let { byHand(it) ?: Addons.extensions.firstNotNullOfOrNull { extension -> HookErrors.ask("An add-on's round border", null) { extension.roundBorder(it) } } }

    private fun byHand(dimension: String): Border? = borders[Worlds.key(dimension)]

    /** What to say while it is not known which world this is, and so which of the borders set for [dimension] counts; null once it is, or with none set for it. */
    fun notKnownYet(dimension: String?): String? =
        NOT_KNOWN.takeIf { !Worlds.settled && borders.keys.any { it == dimension || it.startsWith("$dimension@") } }

    /** Reads the borders of the server just joined. */
    fun open(minecraft: Minecraft) {
        key = StructureStore.worldOf(minecraft)?.second
        borders = read()
    }

    fun close() {
        key = null
        borders = emptyMap()
    }

    /** What is set for [dimension]. */
    fun describe(dimension: String): String = of(dimension)?.let {
        "The round border of $dimension is ${it.radius.toInt()} blocks round ${it.x.toInt()}, ${it.z.toInt()}" + whereYouAre(dimension, it)
    } ?: "No round border is set for $dimension; the ghast autopilot keeps to the game's own border. " +
        "Set one with /${StructureShare.COMMAND} ghast border <radius> [<x> <z>]"

    /** Sets [dimension]'s border to [radius] blocks round [x], [z]. Says what came of it. */
    fun set(dimension: String, x: Double, z: Double, radius: Double): String {
        if (!Worlds.settled) return NOT_KNOWN
        val border = Border(x, z, radius)
        borders = borders + (Worlds.key(dimension) to border)
        val saved = save()
        return "The round border of $dimension is now ${radius.toInt()} blocks round ${x.toInt()}, ${z.toInt()}" + whereYouAre(dimension, border) + saved
    }

    /** How far inside (or outside) [border] you stand, when you are in [dimension]; empty otherwise. */
    private fun whereYouAre(dimension: String, border: Border): String {
        val minecraft = Minecraft.getInstance()
        val player = minecraft.player ?: return ""
        val level = minecraft.level ?: return ""
        if (dimensionId(level) != dimension) return ""
        val inside = (border.radius - hypot(player.x - border.x, player.z - border.z)).toInt()
        return if (inside >= 0) "; you are $inside blocks inside it" else "; you are ${-inside} blocks OUTSIDE it, so check the centre and radius"
    }

    /** Takes [dimension]'s border away. Says what came of it. */
    fun clear(dimension: String): String {
        if (!Worlds.settled) return NOT_KNOWN
        if (byHand(dimension) == null) return "No round border is set by hand for $dimension"
        borders = borders - Worlds.key(dimension)
        val saved = save()
        return "The round border of $dimension is taken away" + (if (of(dimension) == null) "; the ghast autopilot keeps to the game's own border" else "") + saved
    }

    /** Kept by the world too: before that is known it would be another's border. */
    private const val NOT_KNOWN = "Still finding out which world this is: try again in a moment"

    private val GSON = GsonBuilder().setPrettyPrinting().create()

    /** The world whose file could be neither read nor copied aside: it is not written over this session. */
    private var locked: String? = null

    private fun read(): Map<String, Border> {
        locked = null
        val file = FabricLoader.getInstance().configDir.resolve("skysstructuremap").resolve("${key ?: return emptyMap()}.borders.json")
        if (!Files.exists(file)) return emptyMap()
        return try {
            val json = Files.newBufferedReader(file).use { JsonParser.parseReader(it) }.asJsonObject
            json.entrySet().associate { (dimension, value) ->
                val o = value.asJsonObject
                dimension to Border(o.get("x").asDouble, o.get("z").asDouble, o.get("radius").asDouble)
            }
        } catch (e: Exception) {
            Log.error("Could not read $file; no round borders are set", e)
            // Setting one saves over it, if a copy of it could be kept.
            if (SafeFiles.keepAside(file) == null) locked = key
            emptyMap()
        }
    }

    /** Answers what to add to what is said of the change: nothing once it is saved. */
    private fun save(): String {
        val name = key ?: return NOT_SAVED
        if (name == locked) return NOT_SAVED.also { Log.warn("The round borders of {} are not saved: the file there could not be read", name) }
        val json = JsonObject()
        borders.toSortedMap().forEach { (dimension, b) ->
            json.add(dimension, JsonObject().also { o ->
                o.addProperty("x", b.x)
                o.addProperty("z", b.z)
                o.addProperty("radius", b.radius)
            })
        }
        return try {
            SafeFiles.writeString(FabricLoader.getInstance().configDir.resolve("skysstructuremap").resolve("$name.borders.json"), GSON.toJson(json))
            ""
        } catch (e: Exception) {
            Log.error("Could not save the round borders", e)
            NOT_SAVED
        }
    }

    private const val NOT_SAVED = ". It could not be saved, so it lasts only until you leave: do it again then; the log says more"
}
