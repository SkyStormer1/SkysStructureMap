package com.skystormer.skysstructuremap

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Structures as they are recognised around you ([Tracker]): a chunk at a time, worked out on copies
 * in the background. What comes out must be what a scan of the same blocks all at once gives.
 */
class LiveRecogniseTest {

    companion object {
        @BeforeAll
        @JvmStatic
        fun setUp() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }

        /** The cells of a layout file: x, y, z and its letter. */
        private fun cells(resource: String): List<Pair<Triple<Int, Int, Int>, Char>> {
            val out = ArrayList<Pair<Triple<Int, Int, Int>, Char>>()
            var y = -1
            var z = 0
            for (line in LiveRecogniseTest::class.java.getResourceAsStream("/assets/skysstructuremap/$resource")!!.bufferedReader().readLines()) {
                if (line.startsWith("#")) continue
                if (line.isEmpty()) { y++; z = 0; continue }
                line.forEachIndexed { x, c -> out.add(Triple(x, y, z) to c) }
                z++
            }
            return out
        }
    }

    /** The world, of which only [loaded] chunks have come. */
    private class World(val blocks: Map<Long, BlockState>, val rest: Block = Blocks.AIR, val biome: String? = null) : BlockSource {
        val loaded = HashSet<Pair<Int, Int>>()
        override fun hasChunk(chunkX: Int, chunkZ: Int) = (chunkX to chunkZ) in loaded
        override fun getBlockState(pos: BlockPos): BlockState = blocks[pos.asLong()] ?: rest.defaultBlockState()
        override fun biome(pos: BlockPos) = biome
    }

    /** What a copy over [box] holds of [world]: reading past it is a fault, as the game's own copy has nothing there. */
    private class Copied(val world: World, val box: Box) : BlockSource {
        override fun hasChunk(chunkX: Int, chunkZ: Int): Boolean {
            if (!world.hasChunk(chunkX, chunkZ)) return false
            if (chunkX in (box.minX shr 4)..(box.maxX shr 4) && chunkZ in (box.minZ shr 4)..(box.maxZ shr 4)) return true
            return false.also { past.add("chunk $chunkX,$chunkZ outside $box") }
        }
        override fun getBlockState(pos: BlockPos): BlockState {
            if (pos.y shr 4 !in (box.minY shr 4)..(box.maxY shr 4)) past.add("y ${pos.y} outside $box")
            return world.getBlockState(pos)
        }
        override fun biome(pos: BlockPos) = world.biome(pos)
        val past = ArrayList<String>()
    }

    private var now = 100_000L
    private var looks = 0
    private val copies = ArrayList<Copied>()
    private val real = Tracker.manager

    private fun begin(world: World) {
        Tracker.clear()
        Tracker.manager = RecogniseManager({ it.run() }, { it.run() }, main = { it() }, clock = { now }, copying = { box ->
            looks++
            object : RecogniseManager.Copying {
                override fun more(until: Long) = Copied(world, box).also(copies::add)
            }
        })
    }

    @BeforeEach
    fun open(@TempDir folder: Path) {
        StructureStore.openAt(folder.resolve("test.json"), "test")
        Worlds.open(emptyMap())
    }

    @AfterEach
    fun close() {
        Tracker.clear()
        Tracker.manager = real
        StructureStore.close()
        Worlds.leave()
    }

    /** One chunk of [world] comes in, as it does in the game; only [type]'s blocks are looked for. */
    private fun load(world: World, type: StructureType, chunk: Pair<Int, Int>) {
        world.loaded.add(chunk)
        val spec = Specs.of(type)
        val found = world.blocks.filter { (key, state) ->
            BlockPos.getX(key) shr 4 == chunk.first && BlockPos.getZ(key) shr 4 == chunk.second && spec.matches(state) &&
                BlockPos.getY(key) in spec.minY..spec.maxY
        }.map { (key, state) ->
            ChunkScanner.SignatureBlock(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), state.block,
                spec.biomeAllowed(world.biome ?: spec.biomes?.first() ?: "plains"))
        }.filter { it.inBiome || spec.biomeAsWhole }
        if (found.isNotEmpty()) Tracker.addBlocks(type, type.dimension, found)
    }

    /** Half a second of the game, ten ticks. */
    private fun halfASecond(world: World) {
        for (d in Tracker.detections.toList()) if (d.changed) Tracker.update(d, world)
        repeat(10) {
            Tracker.manager.tick(0, 0)
            now += 50
        }
    }

    private fun chunksOf(world: World) = world.blocks.keys.map { (BlockPos.getX(it) shr 4) to (BlockPos.getZ(it) shr 4) }.distinct()

    /** [world] a chunk each half second, then ten seconds for what is still being worked out. */
    private fun live(world: World, type: StructureType, chunks: List<Pair<Int, Int>> = chunksOf(world)): Detection {
        begin(world)
        for (chunk in chunks) {
            load(world, type, chunk)
            halfASecond(world)
        }
        repeat(20) { halfASecond(world) }
        assertEquals(emptyList<String>(), copies.flatMap { it.past }.distinct(), "nothing read past what was copied")
        return Tracker.detections.maxBy { it.count }
    }

    /** The same all at once, as a scan of Bobby's cache does. */
    private fun atOnce(world: World, type: StructureType): Box? {
        val d = Detection(1, type, type.dimension)
        val spec = Specs.of(type)
        for ((key, state) in world.blocks) {
            if (spec.matches(state) && BlockPos.getY(key) in spec.minY..spec.maxY) d.add(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), state.block)
        }
        world.loaded.addAll(chunksOf(world))
        Tracker.recognise(d, world, now = true)
        return d.box
    }

    private fun layout(resource: String, blocks: Map<Char, Block>, x: Int, y: Int, z: Int): HashMap<Long, BlockState> {
        val out = HashMap<Long, BlockState>()
        for ((at, c) in cells(resource)) blocks[c]?.let { out[BlockPos.asLong(x + at.first, y + at.second, z + at.third)] = it.defaultBlockState() }
        return out
    }

    private val monument = mapOf('p' to Blocks.PRISMARINE, 'b' to Blocks.PRISMARINE_BRICKS, 'd' to Blocks.DARK_PRISMARINE, 'l' to Blocks.SEA_LANTERN)

    private fun design(fit: TemplateFit, name: String, x: Int, y: Int, z: Int): HashMap<Long, BlockState> {
        val out = HashMap<Long, BlockState>()
        for ((pos, family) in fit.templates.single { it.name == name }.blocks) {
            val id = if (fit === ShipwreckFit) "oak_$family" else family
            val block = BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(id)).orElseGet {
                BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(family))
            }
            out[BlockPos.asLong(x + pos.x, y + pos.y, z + pos.z)] = block.defaultBlockState()
        }
        return out
    }

    /** A monument may start in chunk 0, 0 of a square of 32: its box reaches 29 past its corner. */
    private fun aMonument() = World(layout("monument_layout.txt", monument, -29, 39, -29), Blocks.WATER)

    @Test
    fun aMonumentWhoseLastChunksCameAtOnceAfterATryIsRecognised() {
        val world = aMonument()
        begin(world)
        val chunks = chunksOf(world).sortedBy { it.first }
        // Under half of it: tried, and no monument yet. The rest a moment later, and nothing after.
        chunks.take(chunks.size / 3).forEach { load(world, StructureType.MONUMENT, it) }
        halfASecond(world)
        assertNull(Tracker.detections.single().box)
        chunks.drop(chunks.size / 3).forEach { load(world, StructureType.MONUMENT, it) }
        repeat(10) { halfASecond(world) }
        assertEquals(Box(-29, 39, -29, 28, 61, 28), Tracker.detections.single().box)
    }

    @Test
    fun aGroupIsWorkedOutAgainOnlyForSomethingNew() {
        val world = World(design(ShipwreckFit, "with_mast", 160, 50, 160), Blocks.WATER, "ocean")
        live(world, StructureType.SHIPWRECK)
        val before = looks
        repeat(100) { halfASecond(world) }
        assertEquals(before, looks)
    }

    @Test
    fun builtKindsComeOutAsAScanFindsThem() {
        val cobble = mapOf('s' to Blocks.COBBLESTONE)
        for ((type, world) in listOf(
            StructureType.MONUMENT to aMonument(),
            StructureType.JUNGLE_TEMPLE to World(layout("jungle_temple_layout.txt", cobble, 0, 64, 0)),
            StructureType.DESERT_TEMPLE to World(layout("desert_temple_layout.txt", mapOf('s' to Blocks.CUT_SANDSTONE), 0, 64, 0)),
            StructureType.WITCH_HUT to World(layout("witch_hut_layout.txt", mapOf('s' to Blocks.SPRUCE_PLANKS), 0, 63, 0)),
        )) {
            val box = atOnce(world, type)
            assertNotNull(box, "$type")
            assertEquals(box, live(World(world.blocks, world.rest), type).box, "$type")
        }
    }

    @Test
    fun aMineshaftComesOutAsAScanFindsIt() {
        val world = World(mineshaft(), Blocks.STONE)
        val box = atOnce(world, StructureType.MINESHAFT)
        assertNotNull(box)
        val d = live(World(world.blocks, world.rest), StructureType.MINESHAFT)
        assertEquals(box, d.box)
        assertEquals(Box(2, 20, 2, 9, 24, 9), d.centre)
        assertTrue(!d.furnished.isEmpty, "its furnished supports come along, for the part of it saved")
    }

    /** A start room 2 into chunk 0, 0, cut out of stone, with corridors east and south from it. */
    private fun mineshaft(): Map<Long, BlockState> {
        val out = HashMap<Long, BlockState>()
        fun set(x: Int, y: Int, z: Int, block: Block) { out[BlockPos.asLong(x, y, z)] = block.defaultBlockState() }
        for (x in 2..9) for (z in 2..9) for (y in 21..24) set(x, y, z, Blocks.AIR)
        for (along in 10..60) for (across in 4..6) for (y in 21..23) {
            set(along, y, across, Blocks.AIR)
            set(across, y, along, Blocks.AIR)
        }
        for (along in 12..57 step 5) {
            for (across in listOf(4, 6)) for (y in 21..22) {
                set(along, y, across, Blocks.OAK_FENCE)
                set(across, y, along, Blocks.OAK_FENCE)
            }
            for (across in 4..6) {
                set(along, 23, across, Blocks.OAK_PLANKS)
                set(across, 23, along, Blocks.OAK_PLANKS)
            }
            set(along, 21, 5, Blocks.RAIL)
        }
        return out
    }

    @Test
    fun aBeachedWreckIsWidenedPastItsBiomeAroundYouToo() {
        // Most of it stands past the beach, where its blocks are not kept, and a player's planks on
        // the beach outvote the few that are: only with the rest read back from the world does it line up.
        val all = design(ShipwreckFit, "with_mast", 160, 64, 160)
        val edge = all.keys.minOf { BlockPos.getZ(it) } + 8
        val kept = all.filterKeys { BlockPos.getZ(it) < edge }
        for (i in 0 until kept.size / 2) all[BlockPos.asLong(170 + i % 6, 70 + i / 36, 153 + i / 6 % 6)] = Blocks.BIRCH_PLANKS.defaultBlockState()
        val world = World(all, Blocks.AIR)
        begin(world)
        world.loaded.addAll(chunksOf(world))
        val spec = Specs.of(StructureType.SHIPWRECK)
        fun seen(d: (ChunkScanner.SignatureBlock) -> Unit) = all.forEach { (key, state) ->
            if (BlockPos.getZ(key) < edge && spec.matches(state)) d(ChunkScanner.SignatureBlock(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), state.block))
        }
        val scan = Detection(1, StructureType.SHIPWRECK, OVERWORLD)
        seen { scan.add(it.x, it.y, it.z, it.block) }
        Tracker.recognise(scan, world, now = true)
        assertNotNull(scan.box, "a scan finds it")
        val found = ArrayList<ChunkScanner.SignatureBlock>()
        seen(found::add)
        Tracker.addBlocks(StructureType.SHIPWRECK, OVERWORLD, found)
        repeat(4) { halfASecond(world) }
        assertEquals(scan.box, Tracker.detections.single().box)
    }

    @Test
    fun aWholeWreckSavedAsHalfBecomesWhole() {
        val blocks = design(ShipwreckFit, "rightsideup_full", 160, 50, 160)
        val world = World(blocks, Blocks.WATER, "ocean")
        val whole = ShipwreckFit.templates.single { it.name == "rightsideup_full" }
        begin(world)
        val first = chunksOf(world).groupBy { it.second }.toSortedMap().values.toList()
        first[0].forEach { load(world, StructureType.SHIPWRECK, it) }
        repeat(4) { halfASecond(world) }
        val d = Tracker.detections.single()
        assertTrue("half" in checkNotNull(d.variant), "${d.variant}")
        assertEquals(Tracker.Taken.NEW, Tracker.takeIn(d))
        val half = StructureStore.all.single()
        first.drop(1).flatten().forEach { load(world, StructureType.SHIPWRECK, it) }
        repeat(6) { halfASecond(world) }
        val saved = StructureStore.all.single()
        assertEquals(half.id, saved.id)
        assertEquals("rightsideup_full", saved.variant)
        assertEquals(whole.sizeZ, saved.box.sizeZ)
    }

    @Test
    fun everyWreckSavedAsSoonAsItIsSeenEndsAsWhatItIs() {
        for (name in ShipwreckFit.names) {
            val whole = World(design(ShipwreckFit, name, 160, 50, 160), Blocks.WATER, "ocean")
            val box = atOnce(whole, StructureType.SHIPWRECK)
            val world = World(whole.blocks, whole.rest, whole.biome)
            begin(world)
            for (chunk in chunksOf(world).sortedBy { it.second }) {
                load(world, StructureType.SHIPWRECK, chunk)
                repeat(5) { halfASecond(world) }
                Tracker.detections.filter { it.box != null && it.storedId == null }.forEach(Tracker::takeIn)
            }
            repeat(6) { halfASecond(world) }
            val saved = StructureStore.all.single()
            assertEquals("half" in name, "half" in saved.variant!!, "$name saved as ${saved.variant}")
            assertEquals(box, saved.box, name)
            StructureStore.drop(saved.id)
        }
    }

    @Test
    fun dungeonsSavedTwiceAreJoinedWhereverTheyStand() {
        // Kept by where they stand: the squares' edges, 0 among them, must part none that overlap.
        val random = java.util.Random(3)
        val saved = (0 until 400).map { i ->
            val x = random.nextInt(400) - 200
            val z = random.nextInt(400) - 200
            Structure("$i", StructureType.DUNGEON, OVERWORLD, Box(x, 10, z, x + 8, 15, z + 8), i.toLong())
        }
        val plain = ArrayList<Structure>()
        for (s in saved) if (plain.none { StructureStore.sameSaved(it, s) }) plain.add(s)
        val (kept, joined) = StructureStore.joinDuplicates(saved)
        assertEquals(plain.map { it.id }, kept.map { it.id })
        assertEquals(400 - plain.size, joined)
    }

    @Test
    fun whatAScanFoundIsSavedAPartAtATime() {
        val found = (0 until 20).map { i -> Detection(i, StructureType.END_GATEWAY, END).also { it.box = Box(i * 500, 60, 0, i * 500 + 2, 64, 2) } }
        val counted = HashMap<Tracker.Taken, Int>()
        val taking = BobbyScan.Taking(found) { _, taken -> counted.merge(taken, 1, Int::plus) }
        var ticks = 1
        while (!taking.more(System.nanoTime())) ticks++
        assertEquals(20, ticks, "one at a time when there is no time at all")
        assertEquals(mapOf(Tracker.Taken.NEW to 20), counted)
        assertEquals(20, StructureStore.all.size)
        BobbyScan.saveFound(found.map { d -> Detection(d.id, d.type, d.dimension).also { it.box = d.box } }) { _, taken -> counted.merge(taken, 1, Int::plus) }
        assertEquals(20, counted[Tracker.Taken.KNOWN])
        assertEquals(20, StructureStore.all.size)
    }

    @Test
    fun aSavedWreckIsNotMatchedAgain() {
        val world = World(design(ShipwreckFit, "with_mast", 160, 50, 160), Blocks.WATER, "ocean")
        val d = live(world, StructureType.SHIPWRECK)
        Tracker.takeIn(d)
        val before = looks
        Tracker.addBlocks(StructureType.SHIPWRECK, OVERWORLD, listOf(ChunkScanner.SignatureBlock(162, 70, 162, Blocks.OAK_PLANKS)))
        repeat(10) { halfASecond(world) }
        assertEquals(before, looks)
    }

    @Test
    fun oneFirstPlacedInAWrongChunkIsNotJudgedByItAfter() {
        val world = World(layout("witch_hut_layout.txt", mapOf('s' to Blocks.SPRUCE_PLANKS), 0, 63, 0))
        begin(world)
        chunksOf(world).forEach { load(world, StructureType.WITCH_HUT, it) }
        // No hut starts in the last 8 chunks of a square of 32.
        Tracker.detections.single().start = 30 to 30
        repeat(4) { halfASecond(world) }
        assertNotNull(Tracker.detections.single().box)
        assertEquals(0 to 0, Tracker.detections.single().start)
    }

    @Test
    fun aWideVillageGroupIsCutOnlyOnceNothingFitted() {
        val world = World(emptyMap(), Blocks.AIR, "plains")
        begin(world)
        val paths = (0..600 step 8).map { ChunkScanner.SignatureBlock(it, 70, 0, Blocks.DIRT_PATH) }
        Tracker.addBlocks(StructureType.VILLAGE, OVERWORLD, paths)
        val d = Tracker.detections.single()
        Tracker.update(d, world)
        assertEquals(1, Tracker.detections.size, "still being matched")
        repeat(10) { halfASecond(world) }
        assertTrue(Tracker.detections.size > 1, "then cut")
        assertEquals(paths.size, Tracker.detections.sumOf { it.count })
    }

    @Test
    fun groupsFarBehindAreLetGoOf() {
        val world = World(emptyMap())
        begin(world)
        fun obsidian(x: Int) = Tracker.addBlocks(StructureType.RUINED_PORTAL, OVERWORLD, listOf(ChunkScanner.SignatureBlock(x, 20, 0, Blocks.OBSIDIAN)))
        for (i in 0 until 50) obsidian(i * 100)
        Tracker.detections[3].box = Box(300, 0, 0, 310, 10, 10)
        Tracker.detections[4].let { it.box = Box(400, 0, 0, 410, 10, 10); it.storedId = "saved" }
        Tracker.letGoOfFar { x, _ -> x >= 4000 shr 4 }
        assertEquals(listOf(300) + (40 until 50).map { it * 100 }, Tracker.detections.map { it.bounds!!.minX })
        // And their blocks are taken in as new when they are seen again.
        obsidian(0)
        assertEquals(12, Tracker.detections.size)
    }
}
