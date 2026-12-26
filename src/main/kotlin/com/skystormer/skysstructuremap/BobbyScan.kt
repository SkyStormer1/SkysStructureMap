package com.skystormer.skysstructuremap

import net.minecraft.client.Minecraft
import java.nio.file.Path
import java.util.EnumMap

/**
 * Looks through everything Bobby saved of this server ([BobbyCache]) for structures, the same way
 * as the chunks the server sends ([ChunkScanner], [Tracker]), and saves each one found as
 * discovered straight away: you were there once, when Bobby saved it. Ones already saved are
 * kept as they are (their box grows if Bobby saw more of them), and ones you deleted stay deleted.
 *
 * The saved structures are backed up first ([StructureStore.backup]). Reading and matching run on
 * a thread of their own, a dimension at a time, so the game carries on; what is found is handed
 * to the main thread, which is the only one that touches the saved structures.
 */
object BobbyScan {

    @Volatile
    private var running: Job? = null

    /** The scan still being saved and told of, though it may have been stopped; null once you have left. Main thread. */
    private val ending = ArrayList<Job>()

    val isRunning: Boolean get() = running != null

    /**
     * Starts a scan of this server's Bobby cache, or says why it cannot. [newest]: of the newest world
     * Bobby has, though it is not the one you are in ([BobbyCache.locate]). Main thread only.
     */
    fun start(newest: Boolean = false) {
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level
        if (level == null || minecraft.player == null) return Menus.tell("Join a world first")
        if (!Worlds.settled) return Menus.tell("Still finding out which world this is: try again in a moment")
        if (!StructureStore.isOpen) return Menus.tell("No structures file is open for this world, so nothing could be saved")
        if (running != null) return Menus.tell("Already scanning Bobby's cache; /${StructureShare.COMMAND} bobby stop stops it")
        val found = try {
            BobbyCache.locate(minecraft, level, newest).getOrThrow()
        } catch (e: BobbyCache.Missing) {
            return Menus.tell(e.message ?: "No Bobby cache found")
        } catch (e: Exception) {
            Log.error("Could not look for Bobby's cache", e)
            return Menus.tell("Could not look for Bobby's cache: $e")
        }
        val backup = try {
            StructureStore.backup("before-bobby-scan")
        } catch (e: Exception) {
            Log.error("Could not back up the structures file", e)
            return Menus.tell("Could not back up your structures, so the scan did not start: $e")
        }
        val reader = try {
            BobbyCache.Reader(level)
        } catch (e: Exception) {
            Log.error("Could not get ready to read Bobby's cache", e)
            return Menus.tell("Could not get ready to read Bobby's cache: $e")
        }
        Menus.tell("Backed up your ${StructureStore.all.size} structures to config/skysstructuremap/backups/${backup.fileName}")
        found.notes.forEach(Menus::tell)
        Menus.tell("Scanning ${found.regionCount} region files Bobby saved (${found.folder}). " +
            "You can keep playing; /${StructureShare.COMMAND} bobby stop stops it.")
        val job = Job(found, reader, StructureStore.worldName)
        running = job
        ending += job
        Thread({ job.run() }, "Sky's Structure Map Bobby scan").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** Stops a scan; what it had already saved stays. */
    fun stop(quietly: Boolean = false) {
        val job = running
        if (quietly) ending.clear()
        if (job == null) {
            if (!quietly) Menus.tell("Not scanning Bobby's cache")
            return
        }
        job.stopped = true
        job.letGo()
        running = null
        if (!quietly) Menus.tell("Stopping the scan of Bobby's cache")
    }

    private class Job(val found: BobbyCache.Found, val reader: BobbyCache.Reader, val world: String?) {

        @Volatile
        var stopped = false

        /** It broke off: what it had found by then is saved all the same. */
        @Volatile
        private var failed = false

        // Counted on the main thread only.
        val new = EnumMap<StructureType, Int>(StructureType::class.java)
        var known = 0
        var deleted = 0

        private val tally = Tally()
        private val chunks get() = tally.chunks
        private val unreadable get() = tally.unreadable
        private var lastProgress = System.currentTimeMillis()

        fun run() {
            val started = System.currentTimeMillis()
            try {
                for ((dimension, files) in found.regions) {
                    if (stopped) break
                    scan(dimension, files)
                }
            } catch (e: Throwable) {
                Log.error("The scan of Bobby's cache failed", e)
                onMain { Menus.tell("The scan of Bobby's cache failed: $e (see the log)") }
                failed = true
            }
            val seconds = (System.currentTimeMillis() - started) / 1000
            Log.info("Bobby scan: {} chunks in {} s, {} unreadable, {} from another version", chunks, seconds, unreadable, reader.otherVersion)
            onMain { read = seconds }
        }

        /** One dimension: every chunk read for signature blocks, then each group matched and handed over. */
        private fun scan(dimension: String, files: List<Path>) {
            val recognised = recognise(dimension, files, reader, tally, { stopped }, ::progress, found.regionCount) ?: return
            onMain { takeIn(recognised) }
        }

        /** Hands what was recognised over to be saved, a little each tick ([tick]). Main thread. */
        private fun takeIn(recognised: List<Detection>) {
            if (!here()) return
            taking.add(Taking(recognised) { detection, taken ->
                when (taken) {
                    Tracker.Taken.NEW -> new.merge(detection.type, 1, Int::plus)
                    Tracker.Taken.KNOWN -> known++
                    Tracker.Taken.DELETED -> deleted++
                    Tracker.Taken.NOT_ONE -> {}
                }
            })
        }

        /** Whether this is still the world scanned; else the scan is over. */
        private fun here(): Boolean {
            if (stopped) return false
            if (StructureStore.isOpen && StructureStore.worldName == world) return true
            Log.warn("Left {} during the Bobby scan; its finds were not saved", world)
            stopped = true
            return false
        }

        private val taking = ArrayDeque<Taking>()

        /** How long it took, once every dimension has been read. */
        private var read: Long? = null

        /** Each tick: goes on saving what was found. Main thread. */
        fun tick() {
            // Which world this is, is not known just now: what is found goes into it once it is.
            if (!stopped && !Worlds.settled) return
            val until = System.nanoTime() + TAKE_NANOS
            while (taking.isNotEmpty() && here()) {
                if (!taking.first().more(until)) return
                taking.removeFirst()
            }
            read?.let {
                read = null
                finish(it)
            }
        }

        /** Stopped: no more of it is saved, and what was so far is made whole, unless you have left already. Main thread. */
        fun letGo() {
            val begun = taking.firstOrNull()?.takeIf { it.begun }
            taking.clear()
            if (begun != null && StructureStore.isOpen && StructureStore.worldName == world) begun.finish()
        }

        private fun finish(seconds: Long) {
            if (running === this) running = null
            ending -= this
            val total = new.values.sum()
            val kinds = new.entries.joinToString(", ") { (type, n) -> "$n ${if (n == 1) type.displayName else type.plural}" }
            Menus.tell(
                (if (stopped || failed) "Stopped the scan of Bobby's cache after $chunks chunks. " else "Scanned $chunks chunks from Bobby's cache in ${seconds}s. ") +
                    (if (total == 0) "No new structures found" else "Discovered $total new: $kinds") +
                    (if (known > 0) "; $known you already had" else "") +
                    (if (deleted > 0) "; $deleted you had deleted, left deleted" else "") + "."
            )
            if (reader.otherVersion > 0) {
                Menus.tell("${reader.otherVersion} chunks were saved by another Minecraft version and were skipped. " +
                    "Bobby's /bobby upgrade brings them up to date; then scan again.")
            }
            if (unreadable > 0) Menus.tell("$unreadable chunks could not be read and were skipped (see the log).")
        }

        /** A line on the action bar every few seconds, so a long scan is plainly still going. */
        private fun progress(message: String) {
            val now = System.currentTimeMillis()
            if (now - lastProgress < PROGRESS_EVERY) return
            lastProgress = now
            onMain { if (running === this) Menus.say(message) }
        }

        private fun onMain(action: () -> Unit) = Minecraft.getInstance().execute { action() }
    }

    /** Chunks read and not readable so far in a scan, and region files done. */
    class Tally {
        @Volatile var chunks = 0
        @Volatile var unreadable = 0
        @Volatile var regionsDone = 0
    }

    /**
     * One dimension of Bobby's cache: every chunk in [files] read for signature blocks, then each
     * group matched. Answers the groups recognised, or null when [stopped] first. Any thread; the
     * saved structures are not touched ([saveFound] does that).
     */
    fun recognise(dimension: String, files: List<Path>, reader: BobbyCache.Reader, tally: Tally,
                  stopped: () -> Boolean = { false }, progress: (String) -> Unit = {}, regionCount: Int = files.size): List<Detection>? {
        // Numbered well away from the groups around you, so the log tells them apart.
        val groups = Groups(nextId = 1_000_000)
        for (file in files) {
            if (stopped()) return null
            val region = try {
                BobbyCache.Region(file)
            } catch (e: Exception) {
                Log.warn("Could not read {}: {}", file, e.toString())
                tally.unreadable++
                continue
            }
            for ((x, z) in region.chunks()) {
                val chunk = try {
                    region.tag(x, z)?.let(reader::chunk)
                } catch (e: Exception) {
                    tally.unreadable++
                    null
                } ?: continue
                tally.chunks++
                for ((type, blocks) in ChunkScanner.find(chunk.sections, chunk.minSectionY, x * 16, z * 16, dimension)) {
                    groups.add(type, dimension, blocks, Tracker.keepsBlocks(type))
                }
            }
            tally.regionsDone++
            progress("Reading Bobby's cache: ${tally.regionsDone} of $regionCount regions, ${tally.chunks} chunks")
        }
        val blocks = BobbyCache.CachedBlocks(files, reader)
        val recognised = ArrayList<Detection>()
        // Grows as a city's or mineshaft's group gives up the next one's blocks (Tracker.splitOffNext).
        val all = ArrayList(groups.detections)
        var index = 0
        while (index < all.size) {
            if (stopped()) return null
            val detection = all[index++]
            try {
                Tracker.recognise(detection, blocks, now = true)
                // A group too wide to match gives up one stretch at a time, and what it keeps is matched again.
                var rest = Tracker.splitOffNext(groups, detection)
                while (rest != null) {
                    all.add(rest)
                    if (detection.box != null) break
                    Tracker.recognise(detection, blocks, now = true)
                    rest = Tracker.splitOffNext(groups, detection)
                }
            } catch (e: Exception) {
                Log.error("Could not match ${detection.type.id} #${detection.id} from Bobby's cache", e)
            }
            if (detection.box != null) recognised.add(detection)
            progress("Matching what Bobby saw in the ${dimensionName(dimension)}: $index of ${all.size}")
        }
        Log.info("Bobby scan of {}: {} groups, {} recognised", dimension, all.size, recognised.size)
        return recognised
    }

    /**
     * Saves what a scan recognised: new ones as discovered, known ones grown, deleted ones left
     * deleted ([Tracker.takeIn]); [taken] hears what became of each. Main thread in the game.
     */
    fun saveFound(recognised: List<Detection>, taken: (Detection, Tracker.Taken) -> Unit = { _, _ -> }) {
        Taking(recognised, taken).more(Long.MAX_VALUE)
    }

    /**
     * [saveFound] a part at a time: each is compared with all that is saved, and a whole dimension at
     * once held the game up.
     */
    class Taking(recognised: List<Detection>, private val taken: (Detection, Tracker.Taken) -> Unit) {
        // A fortress group holding more than one fortress is saved as one for each.
        private val all = recognised.flatMap { it.parts.ifEmpty { listOf(it) } }
        private var next = 0
        val begun: Boolean get() = next > 0

        /** Goes on until [until] (as [System.nanoTime]); true once all are saved. */
        fun more(until: Long): Boolean {
            Tracker.joining = false
            try {
                while (next < all.size) {
                    val detection = all[next++]
                    taken(detection, Tracker.takeIn(detection))
                    if (System.nanoTime() > until && next < all.size) return false
                }
            } finally {
                Tracker.joining = true
            }
            finish()
            return true
        }

        /** Once no more is to come. */
        fun finish() {
            // Mineshafts saved in pieces joined once, now all are in ([StructureStore.joinedMineshafts]).
            val into = StructureStore.joinMineshafts()
            Tracker.followJoins(into)
            for (detection in all) detection.storedId?.let { id -> into[id]?.let { detection.storedId = it } }
            Tracker.relinkUndiscovered()
            StructureStore.saveIfChanged(now = true)
        }
    }

    /** Each tick. Main thread. */
    fun tick() {
        ending.toList().forEach { it.tick() }
    }

    /** How long a tick may spend saving what was found. */
    private const val TAKE_NANOS = 4_000_000L
    private const val PROGRESS_EVERY = 3000L
}
