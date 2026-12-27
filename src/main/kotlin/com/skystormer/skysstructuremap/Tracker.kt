package com.skystormer.skysstructuremap

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import com.skystormer.skysstructuremap.RecogniseManager.Step
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.block.Blocks
import java.util.UUID

/**
 * Turns the blocks [ChunkScanner] finds into structures: groups them, decides when a group is
 * recognised, and saves it as discovered once you come near it ([Detection.touches]).
 *
 * Everything here runs on the client's main thread (chunk loading, ticking and drawing the map
 * all do), so nothing needs locking. Working out what a group is, is the exception: it is done on
 * other threads, on copies, and the result handed back ([RecogniseManager]).
 */
object Tracker {

    private val groups = Groups()

    /**
     * The groups in the dimension you are in, a fortress group holding more than one fortress as
     * one for each ([Detection.parts]). Chunks are sent again on changing dimension, so this starts over.
     */
    val detections: List<Detection> get() = groups.detections.flatMap { it.parts.ifEmpty { listOf(it) } }

    private var dimension: String? = null
    private var ticks = 0L

    fun clear() {
        startOver()
        dimension = null
        level = null
    }

    /** Forgets every group, and everything kept about them by id elsewhere, which would otherwise pile up. */
    private fun startOver() {
        groups.clear()
        manager.clear()
        Markers.outlinedNearby.clear()
    }

    /**
     * A chunk of [level] came in. What was found in another level is let go of, though its dimension
     * be named the same: a server with several worlds can send you from one to the next that way.
     */
    fun entered(level: ClientLevel) {
        if (level === this.level) return
        if (this.level != null) {
            startOver()
            dimension = null
        }
        this.level = level
    }

    private var level: ClientLevel? = null

    fun addBlocks(type: StructureType, dimension: String, found: List<ChunkScanner.SignatureBlock>) {
        if (dimension != this.dimension) {
            startOver()
            this.dimension = dimension
        }
        groups.add(type, dimension, found, keepsBlocks(type))
    }

    /** Matched against the game's designs, which need to know each block. */
    fun keepsBlocks(type: StructureType): Boolean = fitterFor(type) != null

    fun tick(minecraft: Minecraft) {
        // Until what is saved has been read, nothing seen can be told from what is saved already.
        if (StructureStore.loading || !Worlds.settled) return
        val player = minecraft.player ?: return
        val level = minecraft.level ?: return
        val here = dimensionId(level)
        if (here != dimension) {
            if (detections.isNotEmpty()) Log.info("Changed dimension to {}; starting over on {} group(s)", here, detections.size)
            startOver()
            dimension = here
        }
        ticks++
        if (ticks % 10 == 0L) {
            val blocks = BlockSource.of(level)
            for (detection in groups.detections) {
                if (detection.awaited.any { (x, z) -> level.hasChunk(x, z) }) {
                    // The biome it needs may be there: asked again, though nothing more of it was seen.
                    detection.awaited = emptyList()
                    detection.lookedAt[Step.MATCH.ordinal] = -1
                    detection.changed = true
                }
                if (detection.changed) update(detection, blocks)
            }
        }
        manager.tick(player.blockX, player.blockZ)
        if (ticks % LET_GO_EVERY == 0L) letGoOfFar { x, z -> level.hasChunk(x, z) }
        if (ticks % 4 == 0L) {
            val hitbox = player.boundingBox
            for (detection in detections) {
                if (detection.box != null && detection.storedId == null && detection.touches(hitbox)) discover(detection)
            }
        }
    }

    /**
     * Lets go of the groups none of whose chunks are loaded any more ([loaded]) and that nothing is
     * waiting on: those that are no structure, and those saved. They come back when their chunks
     * do. Kept, a long flight left every pool of obsidian and every farm on the way behind, each
     * asked about for every new chunk. One recognised and not yet discovered stays, for the map.
     */
    internal fun letGoOfFar(loaded: (Int, Int) -> Boolean) {
        val gone = groups.letGo { detection ->
            detection.parts.ifEmpty { listOf(detection) }.all { it.box == null || it.storedId != null } &&
                detection.cells.values.none { loaded(it.minX shr 4, it.minZ shr 4) }
        }
        gone.forEach(manager::forget)
    }

    private const val LET_GO_EVERY = 200L

    /**
     * Looks at one group again: works out whether it is a structure and what its box is, then ties
     * it to what is already saved and keeps that up to date.
     */
    internal fun update(detection: Detection, level: BlockSource) {
        recognise(detection, level)
        splitOffNext(groups, detection)
        for (one in detection.parts.ifEmpty { listOf(detection) }) {
            val box = one.box ?: continue
            if (one.storedId == null) link(one, box)
            val stored = one.storedId?.let(StructureStore::byId) ?: continue
            keepUpToDate(one, stored, box)
        }
    }

    /** Works out what the groups around you are, off the main thread. Replaced in tests. */
    internal var manager = RecogniseManager(
        RecogniseManager.worker("matching"), RecogniseManager.worker("pieces"),
        main = { action -> Minecraft.getInstance().execute { action() } },
        clock = System::currentTimeMillis,
        copying = { box -> Minecraft.getInstance().level?.let { WorldSnapshot.Copy(it, box) } },
    )

    /**
     * Reads the game's designs and rules once, off the main thread, as the game starts: read when
     * first needed, they held up the first chunk, the first village and the first structure found.
     */
    fun warmUp() {
        RecogniseManager.worker("designs").execute {
            try {
                // What chunks are searched for first: the first chunk waits for that.
                StructureType.entries.forEach(Specs::of)
                for (type in StructureType.entries) fitterFor(type)?.reach
                VillageHouseFit.reach
                VillageFarmFit.reach
                IglooFit.dome.reach
                LAYOUTS.values.forEach { it.reach }
                Placement.allows(StructureType.VILLAGE, 0, 0)
            } catch (e: Throwable) {
                Log.error("Could not read the game's designs ahead", e)
            }
        }
    }

    /**
     * Works out whether a group is a structure, and what its box is ([Detection.box], null when it
     * is not one): in the background, handed back a moment later. [now]: here and now, for a group
     * whose blocks have all been read already (from Bobby's cache, which calls this from its own thread).
     */
    fun recognise(detection: Detection, level: BlockSource, now: Boolean = false) {
        detection.changed = false
        val fitter = fitterFor(detection.type)
        when {
            fitter != null -> if (now) matchDesign(detection, level, fitter) else askForDesign(detection, fitter)
            detection.type !in WORKED_OUT -> proveInWorld(detection, level)
            now -> {
                proveInWorld(detection, level)
                takeParts(detection)
            }
            else -> askForProof(detection)
        }
        checkStart(detection)
    }

    /**
     * Refuses one whose start chunk ([Detection.start]) is where the game starts none of its kind
     * ([Placement.allows]), or in a square that already holds one saved from another chunk
     * ([StructureStore.startTaken]). Kinds whose start cannot be told from what is seen are not asked.
     */
    private fun checkStart(detection: Detection) {
        if (detection.box == null) return
        // Told from the box each time: one that fitted wrong at first, refused, and then right was
        // judged by the first one's chunk for good.
        startFromBox(detection)?.let { detection.start = it }
        val start = detection.start ?: return
        val refusal = if (!Placement.allows(detection.type, start.first, start.second)) "its kind never starts in chunk ${start.first},${start.second}"
        else StructureStore.startTaken(detection.type, detection.dimension, start)?.takeIf { it.id != detection.storedId }
            ?.let { "the ${it.name} (box ${it.box}) is the one start in its square" }
        if (refusal != null) {
            Log.info("{} #{} at {}: not one, starting in chunk {},{}: {}", detection.type.id, detection.id, detection.box, start.first, start.second, refusal)
            detection.box = null
            if (Placement.startsFromBox(detection.type)) {
                detection.start = null
                // Not proved there after all: looked for afresh once more of it is seen.
                detection.proved = false
                detection.piece = null
            }
        }
    }

    /**
     * The chunk a design that fits says its structure starts in: a wreck's from how it was laid,
     * a village's from its town centre, trail ruins' from their tower, which the game lays from
     * their chunk's corner. Null when the design does not tell (a village's house).
     */
    private fun startOf(type: StructureType, match: TemplateFit.Match): Pair<Int, Int>? = when {
        type == StructureType.SHIPWRECK -> ShipwreckFit.startChunk(match)
        type == StructureType.IGLOO -> IglooFit.startChunk(match)
        type == StructureType.VILLAGE && TOWN_CENTRES in match.template.name || type == StructureType.TRAIL_RUINS ||
            type == StructureType.ABANDONED_CAMP ->
            Math.floorDiv(BlockPos.getX(match.origin), 16) to Math.floorDiv(BlockPos.getZ(match.origin), 16)
        else -> null
    }

    /** For the kinds whose box is laid out from their start chunk ([Placement.startFromBox]): that chunk, once proved. */
    private fun startFromBox(detection: Detection): Pair<Int, Int>? {
        val box = detection.box ?: return null
        val laidOut = detection.proved || detection.type !in setOf(StructureType.DESERT_TEMPLE, StructureType.JUNGLE_TEMPLE)
        return if (laidOut) Placement.startFromBox(detection.type, box) else null
    }

    /** Asks [manager] for [step] of [detection], unless it has been taken into another group by its turn, or by the time it is done. */
    private fun ask(detection: Detection, step: Step, begin: () -> RecogniseManager.Job?) = manager.ask(detection, step) {
        if (detection !in groups) return@ask null
        begin()?.let { job ->
            RecogniseManager.Job(job.area) { blocks ->
                val done = job.work(blocks)
                return@Job { if (detection in groups) done() }
            }
        }
    }

    /** For the kinds matched against the game's own designs: fits one, and takes the box from it, here and now. */
    private fun matchDesign(detection: Detection, level: BlockSource, fitter: TemplateFit) {
        if (detection.blocks.size < fitter.minBlocks) return
        if (!inItsBiomes(detection, level)) return logBiomes(detection)
        val started = System.nanoTime()
        val (match, report) = fitOnce(detection, level, fitter)
        settle(detection, match, report, (System.nanoTime() - started) / 1_000_000, level, detection.version)
    }

    /** [matchDesign] in the background, on copies, handed back when done. */
    private fun askForDesign(detection: Detection, fitter: TemplateFit) {
        if (detection.blocks.size < fitter.minBlocks || settledForGood(detection)) return
        val spec = Specs.of(detection.type)
        // Too little of it in its biomes, and no biome near it to ask for.
        if (spec.biomeAsWhole && detection.inBiome < spec.biomeBlocks && spec.biomeReach <= 0) return logBiomes(detection)
        ask(detection, Step.MATCH) {
            val copy = detection.copy()
            val bounds = copy.bounds ?: return@ask null
            RecogniseManager.Job(bounds.grow(reachOf(detection.type, fitter))) { blocks ->
                if (!inItsBiomes(copy, blocks)) {
                    val awaited = missingRound(copy, blocks)
                    return@Job {
                        logBiomes(detection)
                        detection.awaited = awaited
                    }
                }
                val started = System.nanoTime()
                val (match, report) = fitOnce(copy, blocks, fitter)
                val millis = (System.nanoTime() - started) / 1_000_000
                return@Job {
                    settle(detection, match, report, millis, null, copy.version)
                    checkStart(detection)
                    // Linked and saved with its new box at the next look.
                    detection.changed = true
                }
            }
        }
    }

    /**
     * Whether nothing more seen of [detection] could change it: a single design that fitted, saved,
     * keeps the box it was saved with ([keepUpToDate]). But for half a wreck, which may be a whole
     * one whose other chunk had not come yet.
     */
    private fun settledForGood(detection: Detection): Boolean {
        val id = detection.storedId ?: return false
        if (detection.box == null || detection.type in PROVED_THEN_SEEN) return false
        return !isHalf(StructureStore.byId(id)?.variant)
    }

    /** Whether a wreck's design is one of the halves the game lays by themselves. */
    private fun isHalf(variant: String?): Boolean = variant != null && "half" in variant

    /** Whether enough of [detection] stands in its biomes, for the kinds asked that as a whole ([Spec.biomeAsWhole]). */
    private fun inItsBiomes(detection: Detection, level: BlockSource): Boolean =
        Specs.of(detection.type).let { !it.biomeAsWhole || detection.inBiome >= it.biomeBlocks || biomeNear(detection, level, it) }

    private fun logBiomes(detection: Detection) {
        if (detection.blocks.size < LOG_FROM || detection.biomeLogged) return
        detection.biomeLogged = true
        Log.info("{} #{} at {}: only {} of {} blocks in its biomes, so not matched",
            detection.type.id, detection.id, detection.bounds, detection.inBiome, detection.count)
    }

    /**
     * Fits [detection]'s blocks against the designs: what fits, and why, for the log. Any thread;
     * reads only [detection]'s blocks, their kinds and bounds, and [level].
     */
    private fun fitOnce(detection: Detection, level: BlockSource, fitter: TemplateFit): Pair<TemplateFit.Match?, String> {
        var used: TemplateFit = fitter
        fun fitOf(group: Detection) = when (group.type) {
            // An outpost's cages, tents and log piles are the same wood as its tower; only the
            // tower stands well above its base, so only those blocks vote.
            StructureType.OUTPOST -> {
                val base = group.bounds?.minY ?: 0
                fitter.fit(group, level, votes = { key -> BlockPos.getY(key) >= base + OUTPOST_TOWER_FROM })
            }
            // The bell says where a town centre is on its own, and the few other blocks the game
            // puts there do the same once the bell has been taken, as players do. Failing those,
            // one of the village's houses, by its job block or its door.
            StructureType.VILLAGE -> fitter.fitAnchored(group, level, TOWN_CENTRE_ANCHORS, accept = { townCentreRefusal(it, level) })
                ?: VillageHouseFit.also { used = it }.fitAnchored(group, level, JOB_BLOCKS)
                ?: VillageHouseFit.fitAnchored(group, level, DOORS)
                ?: worn(group, level)?.also { used = VillageHouseFit }
            StructureType.RUINED_PORTAL ->
                if (RuinedPortalFit.worthTrying(group)) fitter.fit(group, level, accept = RuinedPortalFit.refusal(level)) else null
            StructureType.SHIPWRECK -> fitter.fit(group, level, accept = ShipwreckFit::refusal)
            StructureType.TRAIL_RUINS -> fitter.fit(group, level, accept = TrailRuinsFit::refusal)
            StructureType.IGLOO -> fitter.fit(group, level, accept = IglooFit::refusal)
                ?: IglooFit.dome.also { used = it }.fit(group, level, accept = IglooFit::refusal)
            StructureType.ABANDONED_CAMP -> fitter.fit(group, level, accept = CampFit::refusal)
            else -> fitter.fit(group, level)
        }
        // Failing that, its blocks outside its biomes too, for a design that then lines up nearly
        // block for block: the game asks the biome only where a structure starts, and a beached
        // wreck in testing stood in what its chunks call desert, 360 of 385 in place.
        fun fitOrWidened(group: Detection) = fitOf(group)
            ?: widened(group, level)?.let { wide -> fitOf(wide)?.takeIf { it.share >= OVERRIDE_SHARE } }
        // A group wider than one of its kind ever is that matched nothing: its biggest parts, each
        // of blocks that touch, by themselves. A wreck in testing had chained into
        // the wood of a mineshaft under the sea floor beside it, three times its own.
        val match = fitOrWidened(detection) ?: if (tooWide(detection)) {
            connectedParts(detection, fitter.minBlocks).firstNotNullOfOrNull(::fitOrWidened)
        } else null
        return match to used.lastReport
    }

    /**
     * Takes what [fitOnce] found into [detection]. Main thread, or Bobby's scan with its own groups,
     * which passes the [level] it read, to draw a village there and then rather than in the background.
     * [version] is what [detection] was when it was fitted.
     */
    private fun settle(detection: Detection, match: TemplateFit.Match?, report: String, millis: Long, level: BlockSource?, version: Int) {
        val before = detection.box
        if (match == null) detection.nothingFits = version
        if (match != null) {
            startOf(detection.type, match)?.let { detection.start = it }
            detection.variant = match.template.name
            detection.share = match.share
            detection.piece = match.box
            if (detection.type == StructureType.ANCIENT_CITY && match.template.name.startsWith(CITY_CENTRE)) detection.centre = match.box
            if (detection.type == StructureType.VILLAGE && TOWN_CENTRES in match.template.name) detection.centre = match.box
            // A village drawn from its pieces: at once in a scan of Bobby's cache (its own thread), in
            // the background around you, where it arrives a moment later.
            if (detection.type == StructureType.VILLAGE) {
                if (level != null) takeDrawn(detection, VillagePieces.draw(level, match) { townCentreRefusal(it, level) })
                else askForDrawing(detection, match)
            }
        }
        detection.box = boxFrom(detection, match)
        if (match?.box != before || (match == null && detection.blocks.size >= LOG_FROM)) {
            Log.info("{} #{} at {}: {} in {} ms ({})", detection.type.id, detection.id, detection.bounds,
                match?.let { "${it.template.name}, box ${detection.box}" } ?: "no template fits", millis, report)
        }
    }

    /**
     * How far round a group's blocks a fit may read: the biggest of its designs, the blocks of its
     * kind round it ([widened]), and for a village the street a house opens onto ([VillageStreets]).
     */
    private fun reachOf(type: StructureType, fitter: TemplateFit): Int = when (type) {
        StructureType.VILLAGE -> maxOf(fitter.reach, VillageHouseFit.reach, VillageFarmFit.reach) + STREET_REACH
        else -> fitter.reach
    } + WIDEN + 2

    /** Past a house's entrance, out and down to its street. */
    private const val STREET_REACH = 12

    /** Draws the village [first] is a piece of ([VillagePieces.draw]) in the background. */
    private fun askForDrawing(detection: Detection, first: TemplateFit.Match) = ask(detection, Step.DRAW) {
        RecogniseManager.Job(VillagePieces.reachFrom(first).grow(2)) { blocks ->
            val drawn = VillagePieces.draw(blocks, first) { townCentreRefusal(it, blocks) }
            return@Job {
                takeDrawn(detection, drawn)
                checkStart(detection)
                detection.changed = true
            }
        }
    }

    /** A village's box drawn from its pieces, and its town centre and start when that was among them. */
    private fun takeDrawn(detection: Detection, drawn: VillagePieces.Drawn) {
        detection.drawn = drawn.box
        drawn.centre?.let { centre ->
            detection.centre = centre.box
            startOf(detection.type, centre)?.let { detection.start = it }
        }
        if (detection.box != null) detection.box = drawn.box
    }

    /**
     * The box after a design has, or has not, fitted this time: the matched piece itself for the
     * kinds whose shape it fixes, and everything seen around that piece for the kinds that sprawl.
     * Those keep their box once proved, growing as more of them loads.
     */
    private fun boxFrom(detection: Detection, match: TemplateFit.Match?): Box? {
        if (match == null) {
            if (detection.type !in PROVED_THEN_SEEN || detection.variant == null) return detection.box
            if (detection.piece == null) return detection.bounds
            return detection.bounds?.let { around(detection, it) }
        }
        return when (detection.type) {
            StructureType.OUTPOST -> Recognise.outpostBox(match.box, match.rotation)
            in PROVED_THEN_SEEN -> detection.bounds?.let { around(detection, it) }
            else -> match.box
        }
    }

    /**
     * For the kinds the game builds in code rather than from a design: the blocks it is made of,
     * and then a piece of the game's own layout, which is what tells it from a player's build.
     * Changes nothing but [detection], and a group holding more than one structure is only shared
     * out ([Detection.shares]), so a copy of one can be worked out on any thread ([askForProof]).
     */
    private fun proveInWorld(detection: Detection, level: BlockSource) {
        val before = detection.box
        detection.box = Recognise.box(detection)
        if (detection.box != null && !detection.proved) {
            detection.proved = when (detection.type) {
                StructureType.DESERT_TEMPLE -> TemplePieces.desertCross(detection, level)?.also { detection.piece = TemplePieces.desertBox(it) } != null ||
                    layoutFit(detection, level)
                StructureType.JUNGLE_TEMPLE -> layoutFit(detection, level) || TemplePieces.jungleTrap(detection, level)
                StructureType.WITCH_HUT -> Specs.witchHutByItsRule(detection)?.also { detection.piece = it } != null || layoutFit(detection, level)
                StructureType.MONUMENT -> MonumentLayout.place(detection.box!!, level)?.also { detection.piece = it } != null
                StructureType.MINESHAFT -> MineshaftPieces.proved(detection, level)
                StructureType.DUNGEON -> Dungeons.room(detection, level)?.also { detection.piece = it } != null
                StructureType.BURIED_TREASURE -> BuriedTreasure.buried(detection.box!!, level)
                else -> true
            }
            if (!detection.proved) detection.box = null
        }
        // A dungeon's box is its room, found round the spawner when it was proved; a desert
        // pyramid's is measured from its floor cross or laid over its shape, as a witch hut's is, a
        // jungle temple's laid over its shape, and a monument's where its layout fits.
        if (detection.type in BOX_IS_PIECE && detection.box != null) detection.box = detection.piece
        if (detection.type == StructureType.JUNGLE_TEMPLE && detection.box != null) detection.piece?.let { detection.box = it }
        if (detection.type == StructureType.MINESHAFT && detection.box != null) {
            // Its start rooms and corridors, and the rooms its corridors leave where none was seen
            // ([MineshaftPieces.guessRooms]): with two or more rooms, the mineshafts they are
            // ([MineshaftPieces.split]); with one, its centre.
            val seen = MineshaftPieces.startRooms(detection, level)
            val corridors = MineshaftPieces.corridors(detection, level)
            val rooms = seen + MineshaftPieces.guessRooms(corridors, seen, { savedRoomsNear(detection) }, level)
            // Kept with one room or none too: its box is built of them ([MineshaftPieces.boxOf]).
            detection.pieces = rooms.map { Piece(MineshaftPieces.ROOM_KIND, it) } + corridors
            if (rooms.size == 1 && (detection.centre == null || MineshaftPieces.isStretch(detection.centre!!))) detection.centre = rooms[0]
            detection.box = mineshaftBox(detection, level)
            detection.shares = if (detection.box == null || detection.pieces.isEmpty()) emptyList() else sharesOf(detection, MineshaftPieces::split)
        }
        val bricks = detection.bounds
        if (detection.type == StructureType.FORTRESS && detection.box != null && bricks != null) {
            detection.pieces = FortressPieces.label(level, bricks)
            // Nether bricks that do not lay out fortress pieces are a build.
            detection.box = if (!FortressPieces.isFortress(detection.pieces)) null else FortressPieces.outerBox(bricks, detection.pieces)
            detection.shares = if (detection.box == null) emptyList() else sharesOf(detection, FortressPieces::split)
        }
        if (detection.box != null && before == null) {
            Log.info("Recognised {} #{} from {} blocks ({}), seen {}: box {}", detection.type.id, detection.id,
                detection.count, describeKinds(detection), detection.bounds, detection.box)
        }
    }

    /** [proveInWorld] in the background, on a copy of [detection], handed back when done. */
    private fun askForProof(detection: Detection) {
        if (detection.count < Specs.of(detection.type).least) return
        // Its box is the piece that proved it, whatever more is seen.
        if (detection.proved && detection.box != null && detection.piece != null) return
        ask(detection, if (detection.type == StructureType.FORTRESS) Step.PIECES else Step.MATCH) {
            val copy = detection.copy()
            val centre = copy.centre
            val area = areaOf(copy) ?: return@ask null
            RecogniseManager.Job(area) { blocks ->
                proveInWorld(copy, blocks)
                return@Job {
                    detection.box = copy.box
                    detection.proved = copy.proved
                    detection.piece = copy.piece
                    detection.pieces = copy.pieces
                    detection.shares = copy.shares
                    // Unless it took in a group with a centre meanwhile.
                    if (detection.centre == centre) detection.centre = copy.centre
                    detection.furnished.clear()
                    detection.furnished.addAll(copy.furnished)
                    detection.furnishChecked = copy.furnishChecked && copy.version == detection.version
                    takeParts(detection)
                    checkStart(detection)
                    // Linked and saved with its new box at the next look.
                    detection.changed = true
                }
            }
        }
    }

    /** All that [proveInWorld] may read of the world round a group: anything past it would be taken for missing. */
    private fun areaOf(detection: Detection): Box? {
        val seen = detection.bounds ?: return null
        return when (detection.type) {
            StructureType.MONUMENT -> seen.grow(Recognise.MONUMENT_SIZE + 16).copy(minY = Recognise.MONUMENT_MIN_Y, maxY = Recognise.MONUMENT_MAX_Y)
            StructureType.MINESHAFT -> seen.grow(MineshaftPieces.READS, down = MineshaftPieces.READS_UP, up = MineshaftPieces.READS_UP)
            else -> seen.grow(LAYOUTS[detection.type]?.reach ?: 2)
        }
    }

    /** Kinds whose proof takes too long for a frame ([askForProof]). */
    private val WORKED_OUT = setOf(
        StructureType.DESERT_TEMPLE, StructureType.JUNGLE_TEMPLE, StructureType.WITCH_HUT, StructureType.MONUMENT,
        StructureType.MINESHAFT, StructureType.FORTRESS,
    )

    /** The start rooms of the mineshafts saved near [detection]'s fences: no room is guessed beside one. */
    private fun savedRoomsNear(detection: Detection): List<Box> {
        val bounds = detection.bounds ?: return emptyList()
        val near = bounds.grow(MineshaftPieces.REACH)
        return StructureStore.inDimension(detection.dimension).mapNotNull { saved ->
            saved.centre?.takeIf { saved.type == StructureType.MINESHAFT && !MineshaftPieces.isStretch(it) && near.overlaps(it) }
        }
    }

    /**
     * A mineshaft's box: its room and corridors ([MineshaftPieces.boxOf]), as far as the game reaches
     * from its start room ([Detection.centre]); what is seen of its fences before its corridors are
     * read. Mineshafts cross into each other, so their fences chain into one group for as far as
     * they go: one was saved over a kilometre across. Without its room in sight, a group wider than
     * any one mineshaft is cut to a stretch that wide ([MineshaftPieces.stretch]).
     */
    private fun mineshaftBox(detection: Detection, level: BlockSource): Box? {
        val seen = detection.bounds ?: return null
        roomsReach(detection)?.let { reach ->
            if (detection.centre == null) detection.centre = detection.pieces.first { it.kind == MineshaftPieces.ROOM_KIND }.box
            return seen.clampedTo(reach)
        }
        if (detection.centre == null) {
            detection.centre = MineshaftPieces.startRoom(detection, level)
                ?: MineshaftPieces.stretch(seen, detection).takeIf { maxOf(seen.sizeX, seen.sizeZ) > 2 * MineshaftPieces.REACH }
        }
        val centre = detection.centre ?: return MineshaftPieces.noHigherThanOne(detection, MineshaftPieces.boxOf(detection.pieces, null) ?: seen)
        val reach = MineshaftPieces.reachOf(centre)
        val box = MineshaftPieces.boxOf(detection.pieces, reach) ?: seen.clampedTo(reach)
        return if (MineshaftPieces.isStretch(centre)) MineshaftPieces.noHigherThanOne(detection, box) else box
    }

    /**
     * For a structure whose box was worked out from its one centre piece (an ancient city's centre,
     * a mineshaft's start room): the blocks beyond it, which chained in from the next one, split
     * off into a group of their own to be matched by themselves ([Groups.splitOff]). Two cities
     * stand close enough that their blocks join, and mineshafts cross into each other; the group
     * would otherwise be saved as one, the others never. Only from a centre: a box worked out from
     * another of a city's buildings may not reach across the whole city.
     */
    fun splitOffNext(groups: Groups, detection: Detection): Detection? {
        val box = detection.box ?: return tileOff(groups, detection)
        val centre = detection.centre ?: return null
        return when (detection.type) {
            StructureType.ANCIENT_CITY -> groups.splitOff(detection, listOf(box.grow(CITY_MARGIN)), CITY_SPLIT_BLOCKS)
            // Beyond every one of its rooms' reach, not only beyond the box round them all: between
            // rooms far apart, the fences of a mineshaft whose room is not in sight are none of theirs.
            StructureType.MINESHAFT -> groups.splitOff(detection, roomReaches(detection) ?: listOf(MineshaftPieces.reachOf(centre)), MineshaftPieces.SUPPORTS * 4)
            else -> null
        }
    }

    /**
     * For a village group that matched nothing and reaches further than two villages ever do: its
     * blocks beyond one stretch as wide as one, from its westmost block, split off to be matched by
     * themselves (and split again), and it to be matched again. Paths, doors, beds and job blocks
     * round spawn in testing had chained into one village group 2,200 blocks across,
     * and its few doors tried never hit the four villages standing in it. Villages only: a village's
     * box is then drawn from its own pieces ([VillagePieces]), not the stretch; and a stretch of a
     * stronghold's stone bricks under the sea there matched a small ocean ruin's design.
     */
    private fun tileOff(groups: Groups, detection: Detection): Detection? {
        if (detection.type != StructureType.VILLAGE) return null
        val bounds = detection.bounds ?: return null
        val span = Specs.spanOf(detection.type)
        if (span <= 0 || maxOf(bounds.sizeX, bounds.sizeZ) <= 2 * span) return null
        // Only once all of it has been matched and nothing fitted: cut while that was still being
        // worked out, one village was found in both halves and saved twice.
        if (detection.nothingFits != detection.version) return null
        var west = Long.MAX_VALUE
        val iterator = detection.positions.iterator()
        while (iterator.hasNext()) iterator.nextLong().let { if (west == Long.MAX_VALUE || BlockPos.getX(it) < BlockPos.getX(west)) west = it }
        val x = BlockPos.getX(west)
        val z = BlockPos.getZ(west)
        val tile = Box(x, bounds.minY, z - span / 2, x + span - 1, bounds.maxY, z + span / 2)
        val rest = groups.splitOff(detection, listOf(tile), TILE_LEAST) ?: return null
        detection.changed = true
        detection.nextLook[Step.MATCH.ordinal] = 0L
        return rest
    }

    /** The fewest blocks worth splitting off a group too wide to match ([tileOff]). */
    private const val TILE_LEAST = 12

    private const val CITY_CENTRE = "city_center/"

    /** How far past a city's box its own blocks may still be, and how many blocks beyond that are another city. */
    private const val CITY_MARGIN = 16
    private const val CITY_SPLIT_BLOCKS = 500

    /**
     * As far as a mineshaft group's start rooms reach ([MineshaftPieces.reachOf]), when it holds two
     * or more ([Detection.pieces]); else null.
     */
    private fun roomsReach(detection: Detection): Box? = roomReaches(detection)?.reduce(Box::union)

    /** How far each of a mineshaft group's start rooms reaches, when it holds two or more; else null. */
    private fun roomReaches(detection: Detection): List<Box>? =
        detection.pieces.filter { it.kind == MineshaftPieces.ROOM_KIND }.takeIf { it.size >= 2 }?.map { MineshaftPieces.reachOf(it.box) }

    /** One mineshaft of a group's: its room and corridors ([MineshaftPieces.boxOf]), as far as its own start room reaches, which is its centre. */
    private fun mineshaftPartBox(part: Detection, pieces: List<Piece>): Box {
        val room = pieces.first { it.kind == MineshaftPieces.ROOM_KIND }.box
        part.centre = room
        val reach = MineshaftPieces.reachOf(room)
        return MineshaftPieces.boxOf(pieces, reach) ?: (part.bounds ?: room).clampedTo(reach)
    }

    /** The structures among [detection]'s pieces as [split] tells them apart, each with the cells nearest its pieces; none when they are one. */
    private fun sharesOf(detection: Detection, split: (List<Piece>) -> List<List<Piece>>): List<Detection.Share> {
        val pieces = split(detection.pieces)
        if (pieces.size < 2) return emptyList()
        val cells = detection.cells.values.groupBy { cell -> pieces.indices.minBy { i -> pieces[i].minOf { cell.gap(it.box) } } }
        return pieces.mapIndexed { i, its -> Detection.Share(its, cells[i].orEmpty()) }
    }

    /**
     * One group for each structure [detection] holds ([Detection.shares]: fortresses' and
     * mineshafts'), or none when it is one. A part that shares pieces with one from before is kept,
     * with what it was saved as. Each takes its share's cells, which make its outline.
     */
    private fun takeParts(detection: Detection) {
        val shares = detection.shares
        val before = detection.parts.toMutableList()
        if (before.isEmpty() && shares.isNotEmpty()) Log.info("{} #{}: its pieces are {} of them", detection.type.id, detection.id, shares.size)
        detection.parts = shares.map { share ->
            val pieces = share.pieces.toHashSet()
            val part = before.map { it to it.pieces.count(pieces::contains) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
                ?.also { before.remove(it) }
                ?: Detection(Detection.newPartId(), detection.type, detection.dimension)
            part.partOf = detection
            part.pieces = share.pieces
            part.takeCells(share.cells)
            part.box = if (detection.type == StructureType.MINESHAFT) mineshaftPartBox(part, share.pieces)
            else FortressPieces.outerBox(part.bounds ?: share.pieces.map { it.box }.reduce(Box::union), share.pieces)
            part
        }
    }

    /** Ties a group to the structure already saved where it stands, or to one deleted on purpose. */
    private fun link(detection: Detection, box: Box) {
        // Found again after rejoining, or seen from another side: it is the one already saved.
        val near = StructureStore.inDimension(detection.dimension)
            .filter { it.type == detection.type && Specs.sameStructure(it.type, it.box, box) }
            // Never the one a group split from it is (nor one of the structures it was told apart
            // into), nor another mineshaft its own group was told apart into (they cross into each
            // other), nor one with another centre.
            .filter { saved -> detection.apart.none { from -> from.storedId == saved.id || from.parts.any { it.storedId == saved.id } } && !StructureStore.twoCentres(saved.centre, detection.centre) }
            .filter { saved -> detection.type != StructureType.MINESHAFT || detection.partOf?.parts.orEmpty().none { it !== detection && it.storedId == saved.id } }
            .sortedByDescending { saved -> saved.centre != null && saved.centre == detection.centre }
        val saved = when {
            detection.type == StructureType.FORTRESS && detection.pieces.isNotEmpty() ->
                fortressFor(detection, near.filter { StructureStore.mayBe(it, box, detection.pieces) })
            // Mineshafts cross each other: only one it overlaps, the one it overlaps most.
            // One whose room is not in sight is another's only when it lies within that one's room's
            // reach: one beside it, taken for it, kept only what fell in that reach and was lost.
            detection.type == StructureType.MINESHAFT -> near.filter { it.box.overlaps(box) && StructureStore.mayBe(it, box, detection.pieces) && withinRoomOf(it, detection, box) }
                .maxWithOrNull(compareBy<Structure> { it.centre != null && it.centre == detection.centre }.thenBy { it.box.overlapArea(box) })
            else -> StructureStore.savedFor(box, detection.pieces, near)
        }
        if (saved != null) {
            detection.storedId = saved.id
            Log.info("{} #{} is the one discovered before ({})", detection.type.id, detection.id, saved.id)
        } else if (StructureStore.isDeleted(detection.type, detection.dimension, box)) {
            // Deleted on purpose: never shown or discovered again.
            detection.storedId = Menus.DELETED
            Log.info("{} #{} is one you deleted; ignoring it", detection.type.id, detection.id)
        }
    }

    /**
     * Whether [detection], seen at [box], may be the saved mineshaft [saved]: always when [detection]
     * has a start room of its own (two rooms are told apart by [StructureStore.twoCentres]); else when
     * at least half of [box] lies within the reach of [saved]'s room, or, [saved] having none, when
     * the two together are no bigger than one mineshaft can be ([MineshaftPieces.fitsOne]). Else it
     * is saved by itself, and joined to what it is a piece of after ([StructureStore.joinedMineshafts]).
     */
    private fun withinRoomOf(saved: Structure, detection: Detection, box: Box): Boolean {
        if (detection.centre?.let { !MineshaftPieces.isStretch(it) } == true) return true
        val room = saved.centre?.takeIf { !MineshaftPieces.isStretch(it) } ?: return MineshaftPieces.fitsOne(saved.box.union(box))
        return box.overlapArea(MineshaftPieces.reachOf(room)) * 2 >= box.sizeX.toLong() * box.sizeZ
    }

    /**
     * Of the fortresses saved near [fortress], the one it is: never one that would then hold more
     * crossroads than a fortress has, once it gives up the pieces of the group's other fortresses
     * (it may have been saved before they were told apart), nor one another of them is already;
     * of the rest, the one sharing most pieces with it, then the nearest.
     */
    private fun fortressFor(fortress: Detection, near: List<Structure>): Structure? {
        val taken = fortress.partOf?.parts.orEmpty().filter { it !== fortress }.mapNotNull { it.storedId }.toSet()
        val box = fortress.box ?: return null
        fun distance(saved: Structure) = Math.abs(saved.box.centreX - box.centreX).toLong() + Math.abs(saved.box.centreZ - box.centreZ)
        return near.filter { it.id !in taken }
            .map { saved -> saved to ownPieces(fortress, saved) }
            .filterNot { (_, kept) -> FortressPieces.tooManyCrossroads(fortress.pieces, kept) }
            .maxWithOrNull(compareBy<Pair<Structure, List<Piece>>> { (_, kept) -> kept.count { old -> fortress.pieces.any { it.box == old.box } } }
                .thenBy { (saved, _) -> -distance(saved) })
            ?.first
    }

    /** Grows a saved structure's box and pieces as more of it is seen. */
    private fun keepUpToDate(detection: Detection, stored: Structure, box: Box) {
        // Known whole: nothing seen can improve on it.
        if (stored.exact) return
        // More seen of a structure whose shape comes from what is seen makes its box bigger; an
        // exact box (a monument) can only get more certain. One that is a single design fitted (a
        // wreck, a ruined portal, an outpost's tower, an igloo) stays as first saved: designs alike
        // fit one about as well turned another way, or a giant portal's netherrack base over a small
        // one's splash, and 54 saved portals changed design on one scan of the same chunks.
        val whole = isWholeOf(detection, stored)
        val better = when {
            whole -> box
            fitterFor(detection.type) != null && detection.type !in PROVED_THEN_SEEN -> stored.box
            Specs.of(detection.type).reach == null -> box
            // A fortress's bottom is worked out, not seen: the new one replaces any older guess.
            detection.type == StructureType.FORTRESS ->
                fortressBase(detection, stored).union(box).let { if (box.minY == FortressPieces.LOWEST) it.copy(minY = FortressPieces.LOWEST) else it }
            // As far as the game reaches from its start room, however far its fences chain.
            // Without its room in sight, no wider than one can be from where it was saved: fences
            // chained across the mineshafts beside it grew one to 484 blocks.
            // Only by its own fences: those in another saved one are that one's, where they cross.
            detection.type == StructureType.MINESHAFT -> {
                val centre = stored.centre ?: detection.centre
                val reach = MineshaftPieces.reachOf(centre ?: MineshaftPieces.stretch(stored.box))
                // Grown by its room and corridors seen within reach ([mineshaftBox]), never cut: one
                // joined from pieces ([StructureStore.joinedMineshafts]) keeps them.
                val grown = if (reach.overlaps(box)) stored.box.union(box.clampedTo(reach)) else stored.box
                when {
                    centre != null && !MineshaftPieces.isStretch(centre) -> grown
                    // With no room in sight, by all of what it was taken to be while the two are one
                    // mineshaft's size ([withinRoomOf]), not cut to a stretch from its corner.
                    MineshaftPieces.fitsOne(stored.box.union(box)) -> stored.box.union(box)
                    else -> MineshaftPieces.noHigherThanOne(detection, grown)
                }
            }
            else -> stored.box.union(box)
        }.let { grown ->
            // A village drawn from its pieces only grows by them, as more of it loads.
            if (detection.type in PROVED_THEN_SEEN && detection.piece != null && detection.drawn == null) around(detection, grown, stored.centre) else grown
        }
        // Pieces stay once saved, so they are still there after the structure is torn down or out of
        // sight; but one a piece found now overlaps gives way to it (saved before pieces could be
        // told apart, or a block off).
        val own = if (detection.type == StructureType.FORTRESS) ownPieces(detection, stored) else stored.pieces
        val kept = own.filterNot { old -> detection.pieces.any { it.box != old.box && it.box.overlaps(old.box) } }
        if (kept.size != stored.pieces.size) {
            Log.info("{}: {} saved pieces replaced by ones found now", stored.name, stored.pieces.size - kept.size)
        }
        val pieces = if (detection.type == StructureType.MINESHAFT) stored.pieces
        else kept + detection.pieces.filter { new -> kept.none { it.box == new.box } }
        val centre = stored.centre ?: detection.centre
        val start = stored.start ?: detection.start
        val variant = if (whole) detection.variant else stored.variant
        if (whole) Log.info("{} saved as {} is a whole one, {}", stored.name, stored.variant, variant)
        if (better != stored.box || variant != stored.variant || pieces != stored.pieces || centre != stored.centre || start != stored.start) {
            StructureStore.put(stored.copy(box = better, variant = variant, pieces = pieces, centre = centre, start = start))
            if (detection.type == StructureType.MINESHAFT) joinPieces(detection.dimension, better)
        }
    }

    /**
     * Whether [detection] is the whole of a wreck saved as half: one of the game's half designs fits
     * a whole wreck about as well while only its first chunk has loaded, and was saved for good.
     */
    private fun isWholeOf(detection: Detection, stored: Structure): Boolean =
        detection.type == StructureType.SHIPWRECK && isHalf(stored.variant) && detection.variant != null && !isHalf(detection.variant) &&
            detection.start != null && (stored.start ?: detection.start) == detection.start && detection.share >= WHOLE_SHARE

    /** How much of a whole wreck must be there to take the place of a half one saved ([isWholeOf]). */
    private const val WHOLE_SHARE = 0.7

    /**
     * Of [saved]'s pieces, those that are [fortress]'s: all but the pieces of the other fortresses in
     * its group; and when what is left holds more crossroads than one fortress has, it was saved with
     * another fortress joined to it, seen as one group then and as two now, so only the pieces it
     * shares with [fortress]. Two fortresses saved as one, 197 pieces with 9 crossroads, were found
     * as two groups by a later scan, and each refused it for holding the other's crossroads.
     */
    private fun ownPieces(fortress: Detection, saved: Structure): List<Piece> {
        val theirs = othersPieces(fortress)
        val kept = saved.pieces.filterNot { old -> theirs.any { it.box.overlaps(old.box) } }
        if (FortressPieces.crossroads(kept) <= FortressPieces.MOST_CROSSROADS) return kept
        return kept.filter { old -> fortress.pieces.any { it.box.overlaps(old.box) } }
    }

    /** The pieces of the other fortresses in [part]'s group. */
    private fun othersPieces(part: Detection): List<Piece> = part.partOf?.parts.orEmpty().filter { it !== part }.flatMap { it.pieces }

    /**
     * What a saved fortress's box grows from: the box saved, or, when it was saved holding the
     * group's other fortresses too (before they were told apart), only around the pieces it keeps.
     */
    private fun fortressBase(part: Detection, stored: Structure): Box {
        val own = ownPieces(part, stored)
        if (own.size == stored.pieces.size) return stored.box
        Log.info("{}: saved with {} piece(s) of another fortress, now told apart", stored.name, stored.pieces.size - own.size)
        return own.map { it.box }.fold(part.box ?: stored.box, Box::union)
    }

    /**
     * Joins the saved mineshafts around [box] that are pieces of one ([StructureStore.joinedMineshafts])
     * and ties the groups that were tied to those joined to what they went into. Left to the end of
     * a scan of Bobby's cache ([joining] off), which joins them all at once.
     */
    private fun joinPieces(dimension: String, box: Box) {
        if (joining) followJoins(StructureStore.joinMineshafts(dimension, box.grow(MineshaftPieces.REACH)))
    }

    /** Whether each mineshaft saved joins its pieces at once ([joinPieces]): off while a scan of Bobby's cache saves. */
    var joining = true

    /** Ties every group tied to a saved structure joined into another ([into]: from its id to the other's) to the other. */
    fun followJoins(into: Map<String, String>) {
        if (into.isEmpty()) return
        for (detection in groups.detections.flatMap { listOf(it) + it.parts }) detection.storedId?.let { id -> into[id]?.let { detection.storedId = it } }
    }

    /** What became of a group found in Bobby's cache ([takeIn]). */
    enum class Taken { NEW, KNOWN, DELETED, NOT_ONE }

    /**
     * Saves a group recognised in Bobby's cache as discovered, without waiting for you to come near
     * it: you were there once, when Bobby saved it. One already saved is kept (its box grows if
     * more of it was seen), and one you deleted stays deleted, just as when you walk up to them.
     */
    fun takeIn(detection: Detection): Taken {
        val box = detection.box ?: return Taken.NOT_ONE
        link(detection, box)
        when (val id = detection.storedId) {
            Menus.DELETED -> return Taken.DELETED
            null -> {
                discover(detection, announce = false)
                return if (detection.storedId.isNullOrEmpty() || detection.storedId == Menus.DELETED) Taken.NOT_ONE else Taken.NEW
            }
            else -> {
                StructureStore.byId(id)?.let { keepUpToDate(detection, it, box) }
                return Taken.KNOWN
            }
        }
    }

    /**
     * Ties the groups recognised around you but not yet discovered to what is saved, after
     * structures were saved without you coming near them (a scan of Bobby's cache): one of them
     * may be among those, and should not be shown faintly beside it.
     */
    fun relinkUndiscovered() {
        for (detection in detections) {
            val box = detection.box ?: continue
            if (detection.storedId == null) link(detection, box)
        }
    }

    /**
     * The outline of [detection]'s fences within [within] that stand in no saved mineshaft but
     * the one [except] names, and how many there are; null for none.
     */
    private fun ownFences(detection: Detection, within: Box, except: String?): Pair<Box, Int>? {
        val others = StructureStore.inDimension(detection.dimension)
            .filter { it.type == StructureType.MINESHAFT && it.id != except && it.box.overlaps(within) }.map { it.box }
        var bounds: Box? = null
        var count = 0
        detection.forEachPosition { x, y, z ->
            if (!within.contains(x, y, z) || others.any { it.contains(x, y, z) }) return@forEachPosition
            bounds = bounds?.including(x, y, z) ?: Box.of(x, y, z)
            count++
        }
        return bounds?.let { it to count }
    }

    private fun discover(detection: Detection, announce: Boolean = Config.announce) {
        val box = detection.box ?: return
        if (!StructureStore.isOpen) {
            Log.warn("Inside {} #{}, but no structures file is open (not in a world?)", detection.type.id, detection.id)
            detection.storedId = ""
            return
        }
        // Asked again here, not only when it was first recognised: the file of what you have found
        // (and deleted) is read a moment after joining, and a structure recognised in that moment
        // was saved afresh, so one deleted on purpose came back.
        link(detection, box)
        if (detection.storedId != null) return
        // One whose start room is not in sight is a mineshaft of its own only with enough fences
        // outside those saved, a rail or cobweb by one of their supports: the rest are theirs,
        // chained in where mineshafts cross.
        if (detection.type == StructureType.MINESHAFT && detection.centre?.let(MineshaftPieces::isStretch) == true) {
            val own = ownFences(detection, box, null)
            if (own == null || own.second < MineshaftPieces.SUPPORTS * 4 || !MineshaftPieces.furnishedIn(detection, own.first)) return
            detection.box = box.clampedTo(own.first)
        }
        val structure = Structure(
            id = UUID.randomUUID().toString(),
            type = detection.type,
            dimension = detection.dimension,
            box = detection.box ?: box,
            discovered = System.currentTimeMillis(),
            variant = detection.variant,
            // A mineshaft's corridors read off its supports only tell its group's mineshafts apart.
            pieces = if (detection.type == StructureType.MINESHAFT) emptyList() else detection.pieces,
            centre = detection.centre,
            start = detection.start,
            world = Worlds.of(detection.dimension),
        )
        StructureStore.put(structure)
        detection.storedId = structure.id
        if (detection.type == StructureType.MINESHAFT) joinPieces(detection.dimension, structure.box)
        Log.info("Discovered {} #{} at {} {} {}, box {}", detection.type.id, detection.id, structure.box.centreX, structure.waypointY, structure.box.centreZ, structure.box)
        if (announce) {
            Minecraft.getInstance().player?.sendSystemMessage(
                Component.literal("Discovered ").withStyle { it.withColor(0xAAAAAA) }
                    .append(Component.literal(structure.name).withStyle { it.withColor(structure.type.colour and 0xFFFFFF) })
                    .append(Component.literal(" at ${box.centreX} ${structure.waypointY} ${box.centreZ}").withStyle { it.withColor(0xAAAAAA) })
            )
        }
    }

    private fun describeKinds(detection: Detection): String =
        detection.kinds.entries.sortedByDescending { it.value }.take(6)
            .joinToString(", ") { "${it.value} ${net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(it.key).path}" }

    /** The game designs a kind is matched against, when it is matched that way. */
    internal fun fitterFor(type: StructureType): TemplateFit? = when (type) {
        StructureType.SHIPWRECK -> ShipwreckFit
        StructureType.OUTPOST -> WatchtowerFit
        StructureType.VILLAGE -> TownCentreFit
        StructureType.TRAIL_RUINS -> TrailRuinsFit
        StructureType.END_CITY -> EndCityFit
        StructureType.BASTION -> BastionFit
        StructureType.ANCIENT_CITY -> AncientCityFit
        StructureType.MANSION -> MansionFit
        StructureType.RUINED_PORTAL -> RuinedPortalFit
        StructureType.IGLOO -> IglooFit
        StructureType.ABANDONED_CAMP -> CampFit
        StructureType.OCEAN_RUIN -> OceanRuinFit
        else -> null
    }

    /** Whether the layout of [detection]'s kind fits what it has seen, setting its piece when it does. */
    private fun layoutFit(detection: Detection, level: BlockSource): Boolean =
        LAYOUTS.getValue(detection.type).fit(detection.box!!, level)?.also { detection.piece = it } != null

    private val LAYOUTS = mapOf(
        StructureType.DESERT_TEMPLE to CodeLayout.DESERT_TEMPLE,
        StructureType.JUNGLE_TEMPLE to CodeLayout.JUNGLE_TEMPLE,
        StructureType.WITCH_HUT to CodeLayout.WITCH_HUT,
    )

    /**
     * [detection] with the blocks of its kind joined to it, in its biomes or not, for kinds that keep
     * only those in their biomes: each within its grouping distance ([Spec.merge]) of one already
     * in, as far as [WIDEN] round it, so a wreck runs on into the desert but a player's house
     * beside it, which drowned the wreck's vote, stays out. Null when that adds nothing. Read from
     * [level] again, so only for a group that did not match.
     */
    private fun widened(detection: Detection, level: BlockSource): Detection? {
        val spec = Specs.of(detection.type)
        if (!spec.biomeFiltered || spec.biomeAsWhole) return null
        val around = detection.bounds?.grow(WIDEN) ?: return null
        val wide = Detection(detection.id, detection.type, detection.dimension)
        val cursor = BlockPos.MutableBlockPos()
        // Not those that count only as a roof ([Spec.overAir]): a snowy slope is all of them.
        fun kindAt(key: Long): net.minecraft.world.level.block.Block? {
            val x = BlockPos.getX(key)
            val y = BlockPos.getY(key)
            val z = BlockPos.getZ(key)
            if (!around.contains(x, y, z) || y < spec.minY || y > spec.maxY || !level.hasChunk(x shr 4, z shr 4)) return null
            val state = level.getBlockState(cursor.set(x, y, z))
            return state.block.takeIf { spec.matches(state) && it !in spec.overAir }
        }
        // Every block of its kind round it, read once, by cells as wide as the grouping distance:
        // those within it of a block are in that block's cell or the next.
        val reach = spec.merge
        val cells = Long2ObjectOpenHashMap<LongArrayList>()
        fun cellOf(x: Int, y: Int, z: Int) = BlockPos.asLong(Math.floorDiv(x, reach + 1), Math.floorDiv(y, reach + 1), Math.floorDiv(z, reach + 1))
        var found = 0
        for (x in around.minX..around.maxX) for (z in around.minZ..around.maxZ) {
            if (!level.hasChunk(x shr 4, z shr 4)) continue
            for (y in maxOf(around.minY, spec.minY)..minOf(around.maxY, spec.maxY)) {
                val key = BlockPos.asLong(x, y, z)
                if (kindAt(key) == null) continue
                cells.computeIfAbsent(cellOf(x, y, z)) { _ -> LongArrayList() }.add(key)
                found++
            }
        }
        val queue = ArrayDeque<Long>()
        val iterator = detection.positions.iterator()
        while (iterator.hasNext()) {
            val key = iterator.nextLong()
            val block = kindAt(key) ?: continue
            if (wide.add(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), block)) queue.add(key)
        }
        // Nothing of its kind round it but its own blocks: widening adds nothing.
        if (found <= wide.count) return null
        while (queue.isNotEmpty()) {
            val key = queue.removeFirst()
            val x = BlockPos.getX(key)
            val y = BlockPos.getY(key)
            val z = BlockPos.getZ(key)
            val cell = cellOf(x, y, z)
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                val near = cells.get(BlockPos.offset(cell, dx, dy, dz)) ?: continue
                for (i in 0 until near.size) {
                    val next = near.getLong(i)
                    if (next in wide.positions) continue
                    val nx = BlockPos.getX(next)
                    val ny = BlockPos.getY(next)
                    val nz = BlockPos.getZ(next)
                    if (Math.abs(nx - x) > reach || Math.abs(ny - y) > reach || Math.abs(nz - z) > reach) continue
                    val block = kindAt(next) ?: continue
                    if (wide.add(nx, ny, nz, block)) queue.add(next)
                }
            }
        }
        return wide.takeIf { it.count > detection.count }
    }

    /** Whether one of [spec]'s biomes is within [Spec.biomeReach] of [detection] sideways, at its middle height, asked every few blocks. */
    private fun biomeNear(detection: Detection, level: BlockSource, spec: Spec): Boolean {
        if (spec.biomeReach <= 0) return false
        val bounds = detection.bounds ?: return false
        val cursor = BlockPos.MutableBlockPos()
        for (x in bounds.minX - spec.biomeReach..bounds.maxX + spec.biomeReach step BIOME_STEP) {
            for (z in bounds.minZ - spec.biomeReach..bounds.maxZ + spec.biomeReach step BIOME_STEP) {
                val biome = level.biome(cursor.set(x, bounds.centreY, z)) ?: continue
                if (spec.biomeAllowed(biome)) return true
            }
        }
        return false
    }

    /** The chunks [biomeNear] looks at that are not there yet. */
    private fun missingRound(detection: Detection, level: BlockSource): List<Pair<Int, Int>> {
        val area = detection.bounds?.grow(Specs.of(detection.type).biomeReach) ?: return emptyList()
        return ((area.minX shr 4)..(area.maxX shr 4)).flatMap { x -> ((area.minZ shr 4)..(area.maxZ shr 4)).map { z -> x to z } }
            .filterNot { (x, z) -> level.hasChunk(x, z) }
    }

    /** How far apart [biomeNear] asks: the game keeps a biome for each 4 × 4 × 4 blocks. */
    private const val BIOME_STEP = 4

    /** Whether [detection] reaches further than one structure of its kind does ([Specs.spanOf]). */
    private fun tooWide(detection: Detection): Boolean =
        detection.bounds?.let { maxOf(it.sizeX, it.sizeZ) > Specs.spanOf(detection.type) } ?: false

    /**
     * [detection]'s blocks as groups of their own, each of blocks touching one another (corners
     * too), biggest first: the [MAX_PARTS] biggest of at least [least] blocks.
     */
    private fun connectedParts(detection: Detection, least: Int): List<Detection> {
        val left = it.unimi.dsi.fastutil.longs.LongOpenHashSet(detection.blocks.keys)
        val parts = ArrayList<Detection>()
        // Each block in turn starts a part, unless an earlier part took it.
        val starts = detection.blocks.keys.iterator()
        while (starts.hasNext()) {
            val first = starts.nextLong()
            if (!left.remove(first)) continue
            val part = Detection(detection.id, detection.type, detection.dimension)
            val queue = ArrayDeque(listOf(first))
            while (queue.isNotEmpty()) {
                val key = queue.removeFirst()
                part.add(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), detection.blocks.get(key))
                for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                    val next = BlockPos.offset(key, dx, dy, dz)
                    if (left.remove(next)) queue.add(next)
                }
            }
            if (part.count >= least) parts.add(part)
        }
        return parts.sortedByDescending { it.count }.take(MAX_PARTS)
    }

    /** How many of a too-wide group's parts are tried ([connectedParts]). */
    private const val MAX_PARTS = 6

    /** How far round a group [widened] looks. */
    private const val WIDEN = 16

    /** How much of a design must line up for its biome not to matter ([widened]). */
    private const val OVERRIDE_SHARE = 0.85

    /** Kinds whose box is the piece that proved them ([Detection.piece]). */
    private val BOX_IS_PIECE = setOf(StructureType.DUNGEON, StructureType.DESERT_TEMPLE, StructureType.WITCH_HUT, StructureType.MONUMENT)

    /** Kinds proved once by one piece matching, whose box is then everything seen around it. */
    private val PROVED_THEN_SEEN = setOf(
        StructureType.VILLAGE, StructureType.TRAIL_RUINS, StructureType.END_CITY, StructureType.BASTION, StructureType.ANCIENT_CITY,
        StructureType.MANSION, StructureType.ABANDONED_CAMP, StructureType.OCEAN_RUIN,
    )

    /**
     * Blocks a village's town centre has in only a few places, so one of them says where the centre
     * is: the bell first, then what is left when someone has taken it (snowy centres are built of
     * packed ice and stripped wood, taiga ones of mossy cobblestone, with lanterns and trapdoors).
     */
    private val TOWN_CENTRE_ANCHORS = listOf(
        Blocks.BELL,
        Blocks.LANTERN,
        Blocks.SPRUCE_TRAPDOOR,
        Blocks.PACKED_ICE,
        Blocks.STRIPPED_SPRUCE_WOOD,
    )

    /**
     * Everything seen, within one structure's width of the piece that matched (see [Specs.spanOf],
     * measured from the structures the game had built in the test world): a taiga village's box ran
     * 262 blocks across and 127 high, picking up whatever lay near its streets, and no village is
     * that big. A village whose town centre is known ([Detection.centre], or [savedCentre]) is cut
     * to what the game can reach from it ([TOWN_REACH]); from a house it could be anywhere in the
     * village, so the whole width is allowed round that: player builds beside villages took their
     * boxes up to 96 blocks past the last house. An ancient city with its centre known is cut the
     * same way ([CITY_REACH]): the deepslate kept past its box for the next city ([CITY_MARGIN])
     * had made its box 16 blocks too wide.
     */
    private fun around(detection: Detection, seen: Box, savedCentre: Box? = null): Box {
        // A village drawn from its own pieces is as far as they go.
        detection.drawn?.let { return it }
        val reachFromCentre = when (detection.type) {
            StructureType.VILLAGE -> TOWN_REACH
            StructureType.ANCIENT_CITY -> CITY_REACH
            else -> null
        }
        val centre = if (reachFromCentre != null) detection.centre ?: savedCentre else null
        val piece = centre ?: detection.piece ?: return seen
        val reach = if (centre != null) reachFromCentre!! else Specs.spanOf(detection.type) / 2
        return Box(
            maxOf(seen.minX, piece.centreX - reach), maxOf(seen.minY, piece.minY - HEIGHT_REACH), maxOf(seen.minZ, piece.centreZ - reach),
            minOf(seen.maxX, piece.centreX + reach), minOf(seen.maxY, piece.maxY + HEIGHT_REACH), minOf(seen.maxZ, piece.centreZ + reach),
        )
    }

    /**
     * How far a village reaches from the middle of its town centre: the game lays its pieces at most
     * 80 blocks from there (`max_distance_from_center`), and every one of 497 in the test worlds kept
     * within 80.5; a little more for a house's eaves.
     */
    const val TOWN_REACH = 84

    /** How far an ancient city reaches from the middle of its centre piece: 116.5 at most in the test worlds. */
    private const val CITY_REACH = 120

    private const val TOWN_CENTRES = "/town_centers/"

    /**
     * Why a town centre that fits cannot be one, or null when it can: the game picks a village's
     * kind (plains, desert, savanna, snowy, taiga) by the biome where it starts, which is its town
     * centre, so a taiga centre in the plains is a player's spruce build. Asked at its middle and
     * corners on the ground, any of them enough: a village at a biome's edge starts in one corner of
     * it. One seen in the plains matched a taiga centre half way, anchored on a spruce trapdoor in
     * someone's base, and was saved as a village 130 blocks from the real one.
     */
    private fun townCentreRefusal(match: TemplateFit.Match, level: BlockSource): String? {
        // The village starts from it, laid from its chunk's corner: all 497 in the test worlds were.
        if (match.inChunk != (0 to 0)) return "a town centre off its chunk's corner"
        val kind = match.template.name.substringBefore('/')
        val allowed = VILLAGE_BIOMES[kind] ?: return null
        val b = match.box
        val y = b.minY + 1
        val spots = listOf(b.centreX to b.centreZ, b.minX to b.minZ, b.minX to b.maxZ, b.maxX to b.minZ, b.maxX to b.maxZ)
        val biomes = spots.mapNotNull { (x, z) -> level.biome(BlockPos(x, y, z)) }
        if (biomes.isEmpty() || biomes.any { it in allowed }) return null
        return "a $kind town centre in ${biomes.distinct().joinToString("/")}"
    }

    /** The biomes each kind of village can start in (the game's `has_structure/village_*` tags). */
    private val VILLAGE_BIOMES = mapOf(
        "plains" to setOf("plains", "meadow"),
        "desert" to setOf("desert"),
        "savanna" to setOf("savanna"),
        "snowy" to setOf("snowy_plains"),
        "taiga" to setOf("taiga"),
    )

    /** How far above or below the piece that matched a structure still reaches. */
    private const val HEIGHT_REACH = 64

    /**
     * A village too worn for any house to fit by itself: a house that fits at least [WORN_MATCH]
     * and opens onto a street, confirmed by a farm that does too ([VillageStreets]). Neither is
     * enough alone; a farm on its own is what a player's farm with a path to it is as well. Around
     * player bases a big house design fitted up to 36%, and 48% once, but never with a street at
     * both it and a farm.
     */
    private fun worn(detection: Detection, level: BlockSource): TemplateFit.Match? {
        VillageFarmFit.fitAnchored(detection, level, listOf(Blocks.COMPOSTER)) { VillageStreets.refuse(it, level) } ?: return null
        return VillageHouseFit.fitAnchored(detection, level, JOB_BLOCKS + DOORS, WORN_MATCH) { VillageStreets.refuse(it, level) }
    }

    /** How much of a house must fit when a farm on a street confirms it. */
    private const val WORN_MATCH = 0.4

    private val DOORS = listOf(Blocks.OAK_DOOR, Blocks.SPRUCE_DOOR, Blocks.ACACIA_DOOR, Blocks.JUNGLE_DOOR)

    /** The job blocks of a village's working houses, one or two to a design. */
    private val JOB_BLOCKS = listOf(
        Blocks.LECTERN, Blocks.SMITHING_TABLE,
        Blocks.GRINDSTONE, Blocks.BLAST_FURNACE,
        Blocks.SMOKER, Blocks.CARTOGRAPHY_TABLE,
        Blocks.FLETCHING_TABLE, Blocks.LOOM,
        Blocks.STONECUTTER, Blocks.BARREL,
    )

    /** Blocks in an allowed biome a group needs, when the biome is asked of the whole group. */
    const val BIOME_BLOCKS = 20

    /** A group of this many blocks is worth a line in the log when nothing fits it. */
    private const val LOG_FROM = 100

    /** Blocks this far above an outpost's base can only be its tower. */
    private const val OUTPOST_TOWER_FROM = 6

    /** Recognised but not yet discovered, in [dimension]: shown faintly when that is turned on. */
    fun undiscovered(dimension: String): List<Detection> =
        detections.filter { it.dimension == dimension && it.box != null && it.storedId == null }
}
