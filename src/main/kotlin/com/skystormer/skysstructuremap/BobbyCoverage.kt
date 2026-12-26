package com.skystormer.skysstructuremap

import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.joml.Matrix4f
import java.io.RandomAccessFile
import java.lang.reflect.Field
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * A debug layer on Xaero's world map and minimap showing which chunks the Bobby mod has saved of
 * this server: those it has are tinted, so a part of your map without the tint is somewhere a
 * Bobby scan ([BobbyScan]) cannot look. Pointing at a chunk on the world map says when Bobby saved it.
 *
 * Only offered when Bobby is installed, and even then nothing of Bobby's is called: only the
 * first 8 KB of each of its region files is read, the table saying which chunks are in it and
 * when each was saved. It is read again every couple of seconds, only for files that changed.
 *
 * Bobby writes a chunk only once it unloads, when you have moved away, so the chunks loaded this
 * session are tinted too: Bobby will have them. Without that the tint trailed a render distance
 * behind you.
 */
object BobbyCoverage {

    val available: Boolean by lazy { FabricLoader.getInstance().isModLoaded("bobby") }

    val shown: Boolean get() = available && Config.bobbyCoverage

    /** Turns the layer on or off, and says what came of it. */
    fun toggle() {
        if (!available) return Menus.tell("Bobby is not installed")
        Config.bobbyCoverage = !Config.bobbyCoverage
        Config.save()
        if (!Config.bobbyCoverage) return Menus.tell("Bobby's saved chunks hidden on the world map")
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return Menus.tell("Bobby's saved chunks will be tinted on the world map")
        BobbyCache.locate(minecraft, level).fold(
            { Menus.tell("Bobby's saved chunks are tinted on the world map; anywhere without the tint, Bobby has nothing saved") },
            { Menus.tell("Bobby's saved chunks will be tinted on the world map, but: ${it.message}") },
        )
        lastRead = 0
    }

    /** What was read last: each dimension's saved chunks. Replaced whole, never changed. */
    private class Snapshot(
        /** Save times in seconds (0 = not saved), 1024 per region, by region ([key]). */
        val times: Map<String, Map<Long, IntArray>>,
        /** Rectangles covering the saved chunks of each region ([key]), as chunk x, z, width, depth, four ints each. */
        val rectangles: Map<String, Map<Long, IntArray>>,
    )

    @Volatile
    private var snapshot = Snapshot(emptyMap(), emptyMap())

    @Volatile
    private var reading = false
    private var lastRead = 0L

    /** Each file's table as last read, with the time and size it had then, so unchanged ones are not read again. */
    private class Table(val modified: Long, val size: Long, val times: IntArray)

    /** Touched by [reader] alone, so nothing waits for it: reading thousands of files held up leaving the server. */
    private val tables = HashMap<Path, Table>()

    /** Raised on leaving, so what was being read then is not taken for the next server's. */
    @Volatile
    private var round = 0

    /** The chunks loaded this session, by dimension: Bobby saves each when it unloads. Main thread only. */
    private val loaded = HashMap<String, HashSet<Long>>()

    fun clear() {
        round++
        snapshot = Snapshot(emptyMap(), emptyMap())
        if (available) reader.execute {
            tables.clear()
            lastFrom = null
        }
        loaded.clear()
        session = emptyMap()
        lastRead = 0
    }

    /** A chunk the server sent. Main thread. */
    fun chunkLoaded(dimension: String, chunkX: Int, chunkZ: Int) {
        if (available) loaded.getOrPut(dimension) { HashSet() }.add(cellKey(chunkX, chunkZ))
    }

    private val reader = Executors.newSingleThreadExecutor { Thread(it, "Sky's Structure Map Bobby coverage").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    /** [loaded] as last handed to [reader], by dimension, kept while no chunk was added. */
    private var session: Map<String, LongArray> = emptyMap()

    /** What [read] last worked from: each file's table, and how many chunks were loaded. Reader thread. */
    private var lastFrom: Any? = null

    /**
     * Each tick: reads Bobby's tables again every couple of seconds. Main thread; finding Bobby's
     * files and reading them is done on [reader], and the map is only made again when one changed.
     */
    fun tick(minecraft: Minecraft) {
        if (!(shown || (available && GhastPilot.wantsBobby)) || reading) return
        val now = System.currentTimeMillis()
        if (now - lastRead < REFRESH_MILLIS) return
        lastRead = now
        val level = minecraft.level ?: return
        if (session.size != loaded.size || session.any { (dimension, chunks) -> chunks.size != loaded[dimension]?.size }) {
            session = loaded.mapValues { it.value.toLongArray() }
        }
        val session = session
        val round = round
        reading = true
        reader.execute {
            try {
                if (round != this.round) return@execute
                val found = BobbyCache.locate(minecraft, level).getOrNull()
                val made = if (found == null) {
                    lastFrom = null
                    Snapshot(emptyMap(), emptyMap())
                } else {
                    read(found, session) { round == this.round }
                }
                // Handed over on the main thread, where [clear] is: never after it.
                minecraft.execute {
                    if (round == this.round) {
                        made?.let { snapshot = it }
                        readAt = System.currentTimeMillis()
                    }
                }
            } catch (e: Exception) {
                Log.warn("Could not read Bobby's saved chunks for the map: {}", e.toString())
            } finally {
                reading = false
            }
        }
    }

    /** The map of Bobby's saved chunks; null when nothing changed since the last ([lastFrom]), or it is no longer [wanted]. */
    private fun read(found: BobbyCache.Found, session: Map<String, LongArray>, wanted: () -> Boolean): Snapshot? {
        val times = HashMap<String, Map<Long, IntArray>>()
        val rectangles = HashMap<String, Map<Long, IntArray>>()
        // A table is read again only when its file changed ([table]), so the same tables mean nothing did.
        val read = found.regions.mapValues { (_, files) ->
            files.mapNotNull { file ->
                if (!wanted()) return null
                table(file)?.let { file to it }
            }
        }
        tables.keys.retainAll(found.regions.values.flatten().toSet())
        val from = listOf(read.mapValues { (_, files) -> files.map { it.second } }, session.mapValues { it.value.size })
        if (from == lastFrom) return null
        lastFrom = from
        val before = snapshot
        for (dimension in found.regions.keys + session.keys) {
            val regions = HashMap<Long, IntArray>()
            for ((file, table) in read[dimension].orEmpty()) {
                val (regionX, regionZ) = BobbyCache.regionOf(file)
                // More than one file for a region when Bobby told several worlds apart: the newest save wins.
                val merged = regions.getOrPut(cellKey(regionX, regionZ)) { IntArray(CHUNKS) }
                for (i in 0 until CHUNKS) if (table.times[i] > merged[i]) merged[i] = table.times[i]
            }
            for (chunk in session[dimension] ?: LongArray(0)) {
                val chunkX = (chunk shr 32).toInt()
                val chunkZ = chunk.toInt()
                val merged = regions.getOrPut(cellKey(chunkX shr 5, chunkZ shr 5)) { IntArray(CHUNKS) }
                val i = (chunkX and 31) + (chunkZ and 31) * 32
                if (merged[i] == 0) merged[i] = LOADED
            }
            times[dimension] = regions
            // Only the regions that changed are covered with rectangles again.
            val was = before.times[dimension].orEmpty()
            val had = before.rectangles[dimension].orEmpty()
            rectangles[dimension] = regions.mapValues { (key, at) ->
                had[key]?.takeIf { was[key]?.contentEquals(at) == true } ?: rectanglesOf(mapOf(key to at))
            }
        }
        return Snapshot(times, rectangles)
    }

    /** A file's table of chunks, read again only when the file changed; null when it cannot be read. */
    private fun table(file: Path): Table? = try {
        val modified = Files.getLastModifiedTime(file).toMillis()
        val size = Files.size(file)
        tables[file]?.takeIf { it.modified == modified && it.size == size } ?: run {
            val header = ByteArray(HEADER)
            val read = RandomAccessFile(file.toFile(), "r").use { if (it.length() < HEADER) 0 else { it.readFully(header); HEADER } }
            val times = IntArray(CHUNKS)
            if (read == HEADER) {
                val buffer = ByteBuffer.wrap(header)
                for (i in 0 until CHUNKS) {
                    // A chunk is there when its place in the file is; its time can be 0 if Bobby never set it.
                    if (buffer.getInt(i * 4) != 0) times[i] = buffer.getInt(SECTOR + i * 4).coerceAtLeast(1)
                }
            }
            Table(modified, size, times).also { tables[file] = it }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * The saved chunks of each region as few rectangles as is easy: runs along each row, and a run
     * carried down while the next row has the same one. A region Bobby has whole is one rectangle.
     */
    internal fun rectanglesOf(regions: Map<Long, IntArray>): IntArray {
        val out = ArrayList<Int>()
        for ((key, times) in regions) {
            val baseX = (key shr 32).toInt() * 32
            val baseZ = key.toInt() * 32
            // Runs still open, by their start and end x, with the row they started in.
            var open = HashMap<Long, Int>()
            for (z in 0..32) {
                val next = HashMap<Long, Int>()
                if (z < 32) {
                    var x = 0
                    while (x < 32) {
                        if (times[x + z * 32] == 0) { x++; continue }
                        val start = x
                        while (x < 32 && times[x + z * 32] != 0) x++
                        val run = cellKey(start, x)
                        next[run] = open.remove(run) ?: z
                    }
                }
                for ((run, top) in open) {
                    val start = (run shr 32).toInt()
                    out.add(baseX + start); out.add(baseZ + top); out.add(run.toInt() - start); out.add(z - top)
                }
                open = next
            }
        }
        return out.toIntArray()
    }

    /** Draws the tint on Xaero's world map, under the structures; called from its drawing hook. */
    fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area) {
        if (shown) draw(dimension, buffer, matrix, originX, originZ, area)
    }

    private var minimapFailed = false

    /** Set when the minimap's world-map path drew this frame, so its other path does not draw again. */
    private var drawnFromWorldMap = false

    /**
     * Draws the tint on Xaero's minimap, from either of its two ways of drawing (see the minimap
     * mixins); [fromWorldMap] says which. Only what is within [MINIMAP_REACH] of the middle.
     */
    @JvmStatic
    fun drawMinimap(dimension: String?, matrix: Matrix4f, originX: Int, originZ: Int, buffer: VertexConsumer, fromWorldMap: Boolean) {
        if (fromWorldMap) drawnFromWorldMap = true
        if (!shown || dimension == null) return
        try {
            draw(dimension, buffer, matrix, originX, originZ,
                Area(originX - MINIMAP_REACH, originZ - MINIMAP_REACH, originX + MINIMAP_REACH, originZ + MINIMAP_REACH))
        } catch (e: Throwable) {
            if (!minimapFailed) {
                minimapFailed = true
                Log.error("Could not draw Bobby's saved chunks on the minimap (logged once)", e)
            }
        }
    }

    /**
     * Whether the minimap's own way of drawing (cave mode) should draw the tint this frame: not when
     * the world-map way already did. Asked first so the buffer is only taken when it is needed.
     */
    @JvmStatic
    fun minimapStillToDraw(): Boolean {
        val drawn = drawnFromWorldMap
        drawnFromWorldMap = false
        return shown && !drawn
    }

    /** The rectangles in [area], tinted. Regions out of it are passed over whole. */
    private fun draw(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area) {
        val regions = snapshot.rectangles[dimension] ?: return
        for ((key, rectangles) in regions) {
            val left = (key shr 32).toInt() * REGION
            val top = key.toInt() * REGION
            if (left > area.maxX || top > area.maxZ || left + REGION <= area.minX || top + REGION <= area.minZ) continue
            for (i in rectangles.indices step 4) {
                val x1 = (rectangles[i] * 16 - originX).toFloat()
                val z1 = (rectangles[i + 1] * 16 - originZ).toFloat()
                val x2 = x1 + rectangles[i + 2] * 16
                val z2 = z1 + rectangles[i + 3] * 16
                buffer.addVertex(matrix, x1, z1, 0f).setColor(RED, GREEN, BLUE, ALPHA)
                buffer.addVertex(matrix, x1, z2, 0f).setColor(RED, GREEN, BLUE, ALPHA)
                buffer.addVertex(matrix, x2, z2, 0f).setColor(RED, GREEN, BLUE, ALPHA)
                buffer.addVertex(matrix, x2, z1, 0f).setColor(RED, GREEN, BLUE, ALPHA)
            }
        }
    }

    /**
     * Bobby's chunks of [dimension] as last read, by region ([key]): 1024 entries each, 0 where it
     * has nothing. Null before the first read. Never changed once handed out.
     */
    fun saved(dimension: String): Map<Long, IntArray>? = snapshot.times[dimension]

    /** When Bobby's files were last read, in milliseconds. */
    @Volatile
    var readAt = 0L
        private set

    /** Reads Bobby's files again on the next tick, not in a couple of seconds. */
    fun readSoon() {
        lastRead = 0
    }

    /** What Bobby has of the chunk at these block coordinates: when it saved it, or that it has not. */
    fun describe(dimension: String, blockX: Int, blockZ: Int): String {
        val chunkX = blockX shr 4
        val chunkZ = blockZ shr 4
        val regions = snapshot.times[dimension] ?: return "Bobby: nothing read for this dimension yet"
        val time = regions[cellKey(chunkX shr 5, chunkZ shr 5)]?.get((chunkX and 31) + (chunkZ and 31) * 32) ?: 0
        return when {
            time == 0 -> "Bobby: chunk $chunkX, $chunkZ not saved"
            time == LOADED -> "Bobby: chunk $chunkX, $chunkZ loaded now; Bobby saves it when you move away"
            time == 1 -> "Bobby: chunk $chunkX, $chunkZ saved (no date)"
            else -> "Bobby: chunk $chunkX, $chunkZ saved ${DATE.format(Instant.ofEpochSecond(time.toLong()))}"
        }
    }

    /** Adds the line saying what Bobby has under the mouse to Xaero's world map screen. */
    fun addTo(screen: Screen) {
        if (available) net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen).add(Label(screen))
    }

    /** The line at the top of the map; takes up no room, so it never gets a click. */
    private class Label(private val screen: Screen) : AbstractWidget(0, 0, 0, 0, Component.empty()) {

        override fun extractWidgetRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
            if (shown) HookErrors.guard("what Bobby saved under the mouse") { draw(graphics) }
        }

        private fun draw(graphics: GuiGraphicsExtractor) {
            val dimension = Markers.mapDimension() ?: return
            val (blockX, blockZ) = mouseBlock(screen) ?: return
            val font = Minecraft.getInstance().font
            val text = describe(dimension, blockX, blockZ)
            val width = font.width(text)
            val left = screen.width / 2 - width / 2
            graphics.fill(left - 3, 3, left + width + 3, 5 + font.lineHeight + 1, 0xA0000000.toInt())
            graphics.text(font, text, left, 5, 0xFF000000.toInt() or COLOUR, false)
        }

        override fun isMouseOver(mouseX: Double, mouseY: Double): Boolean = false

        override fun updateWidgetNarration(output: NarrationElementOutput) {}
    }

    private var mouseFields: Pair<Field, Field>? = null
    private var mouseFieldsFailed = false

    /** The block under the mouse, as Xaero worked it out; null if this Xaero keeps it elsewhere. */
    private fun mouseBlock(screen: Screen): Pair<Int, Int>? {
        if (mouseFieldsFailed) return null
        return try {
            val (x, z) = mouseFields ?: run {
                fun field(name: String) = screen.javaClass.getDeclaredField(name).also { it.isAccessible = true }
                (field("mouseBlockPosX") to field("mouseBlockPosZ")).also { mouseFields = it }
            }
            x.getInt(screen) to z.getInt(screen)
        } catch (e: Exception) {
            mouseFieldsFailed = true
            Log.warn("Cannot tell which block the mouse is over on this Xaero's World Map: {}", e.toString())
            null
        }
    }


    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

    /** A light cyan, faint enough to see the map through. */
    private const val COLOUR = 0x40D0FF
    private const val RED = ((COLOUR shr 16) and 0xFF) / 255f
    private const val GREEN = ((COLOUR shr 8) and 0xFF) / 255f
    private const val BLUE = (COLOUR and 0xFF) / 255f
    private const val ALPHA = 0.28f

    /** In the tables, a chunk loaded this session that is not in Bobby's files yet. */
    private const val LOADED = -1

    /** How far out from the middle of the minimap the tint is drawn, in blocks: past any minimap's edge. */
    private const val MINIMAP_REACH = 4096

    private const val REFRESH_MILLIS = 2000L
    private const val SECTOR = 4096
    private const val HEADER = 2 * SECTOR
    private const val CHUNKS = 1024
    /** A region's side, in blocks. */
    private const val REGION = 512
}
