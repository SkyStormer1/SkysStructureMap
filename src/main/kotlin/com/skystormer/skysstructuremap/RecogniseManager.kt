package com.skystormer.skysstructuremap

import java.util.IdentityHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Works out what the groups around you are on threads of its own, so no structure, however large,
 * holds up a frame. The world is only safe to read on the main thread, so the chunks round a group
 * are copied first ([Copying]), a little each tick, and what was worked out is handed back to it.
 *
 * One rule for every kind: a group is looked at again only once something of it has changed since
 * the last look was begun ([Detection.version]), and not too soon after that one ([Step.every]). One
 * that has to wait stays asked for until its turn comes, so the last blocks of a structure to load
 * are never passed over. Only one group is copied at a time, the nearest first, when there is a
 * thread free for it: copies never pile up in memory.
 *
 * Main thread only, but for what it runs on [quick] and [slow].
 */
class RecogniseManager(
    private val quick: Executor,
    private val slow: Executor,
    /** Runs something on the main thread, soon. */
    private val main: (() -> Unit) -> Unit,
    /** The time, in milliseconds. */
    private val clock: () -> Long,
    /** Begins a copy of the chunks over a box, or null when there is no world to copy. */
    private val copying: (Box) -> Copying?,
) {

    /** What can be worked out about a group, and how long at least from one time to the next. */
    enum class Step(val every: Long, val slow: Boolean) {
        /** Whether it is a structure at all, and its box. */
        MATCH(2_000, slow = false),

        /** A fortress's pieces ([FortressPieces.label]). */
        PIECES(5_000, slow = true),

        /** A village drawn from its houses ([VillagePieces.draw]). */
        DRAW(10_000, slow = true),
    }

    /** A copy of some chunks being made, [more] of it at a time. */
    interface Copying {
        /** Copies on until [until] (as [System.nanoTime]); the copy once it is whole, else null. */
        fun more(until: Long): BlockSource?
    }

    /** One look at a group: [area] is copied, [work] done on the copy off the main thread, and what it answers run back on it. */
    class Job(val area: Box, val work: (BlockSource) -> () -> Unit)

    private class Asked(val detection: Detection, val step: Step, val begin: () -> Job?)

    private class Lane(val worker: Executor, val steps: List<Step>) {
        val waiting = Step.entries.associateWith { IdentityHashMap<Detection, Asked>() }
        /** What is being copied or worked out now. */
        var busy: Asked? = null
        var job: Job? = null
        var copy: Copying? = null
        var splits = 0
    }

    private val lanes = listOf(Lane(quick, Step.entries.filter { !it.slow }), Lane(slow, Step.entries.filter { it.slow }))

    /** Counts each [clear], so what was begun before it is not taken in after. */
    @Volatile
    private var round = 0

    /** When the copying of this tick is to stop. */
    private var until = 0L
    private var x = 0
    private var z = 0

    /**
     * Asks for [step] of [detection], unless nothing of it has changed since that was last begun.
     * [begin] is asked for the job when its turn comes, so it is done on all that has been seen by
     * then; null for not needed after all.
     */
    fun ask(detection: Detection, step: Step, begin: () -> Job?) {
        if (detection.lookedAt[step.ordinal] == detection.version) return
        laneOf(step).waiting.getValue(step)[detection] = Asked(detection, step, begin)
    }

    /** Whether [detection] is waiting to be matched, or being matched now. */
    fun matching(detection: Detection): Boolean = lanes[0].let { it.busy?.detection === detection || detection in it.waiting.getValue(Step.MATCH) }

    /** Each tick, from where you are: goes on copying, and begins what is due. */
    fun tick(x: Int, z: Int) {
        this.x = x
        this.z = z
        until = System.nanoTime() + COPY_NANOS
        lanes.forEach(::pump)
    }

    /** Lets go of one group. */
    fun forget(detection: Detection) {
        for (lane in lanes) lane.waiting.values.forEach { it.remove(detection) }
    }

    /** Lets go of everything asked for, and of what comes back from before. */
    fun clear() {
        round++
        for (lane in lanes) {
            lane.waiting.values.forEach { it.clear() }
            free(lane)
        }
    }

    private fun laneOf(step: Step) = lanes.first { step in it.steps }

    private fun free(lane: Lane) {
        lane.busy = null
        lane.job = null
        lane.copy = null
    }

    private fun pump(lane: Lane) {
        while (true) {
            if (lane.busy == null && !begin(lane)) return
            // Being worked out: it comes back by itself.
            val copy = lane.copy ?: return
            val blocks = try {
                copy.more(until)
            } catch (e: Throwable) {
                // Given up on, or it would be tried every tick for good and the rest never have a turn.
                Log.error("Could not copy the chunks round #${lane.busy?.detection?.id}", e)
                free(lane)
                continue
            } ?: return
            run(lane, blocks)
        }
    }

    /** Begins the nearest group whose turn has come; false when there is none. */
    private fun begin(lane: Lane): Boolean {
        val now = clock()
        while (true) {
            var next: Asked? = null
            var nearest = Double.MAX_VALUE
            for (step in lane.steps) for (asked in lane.waiting.getValue(step).values) {
                if (now < asked.detection.nextLook[step.ordinal]) continue
                val away = asked.detection.bounds?.horizontalDistance(x + 0.5, z + 0.5) ?: 0.0
                if (away < nearest) {
                    nearest = away
                    next = asked
                }
            }
            if (next == null) return false
            val detection = next.detection
            lane.waiting.getValue(next.step).remove(detection)
            detection.lookedAt[next.step.ordinal] = detection.version
            detection.nextLook[next.step.ordinal] = now + next.step.every
            val job = next.begin() ?: continue
            lane.copy = copying(job.area) ?: continue
            lane.busy = next
            lane.job = job
            lane.splits = detection.splits
            return true
        }
    }

    private fun run(lane: Lane, blocks: BlockSource) {
        val asked = lane.busy ?: return
        val job = lane.job ?: return
        val round = this.round
        lane.copy = null
        lane.worker.execute {
            // Left meanwhile: nobody is waiting for it.
            if (round != this.round) return@execute
            val started = clock()
            val done = try {
                job.work(blocks)
            } catch (e: Throwable) {
                Log.error("Could not work out ${asked.detection.type.id} #${asked.detection.id} (${asked.step})", e)
                null
            }
            val took = clock() - started
            main {
                if (round == this.round) {
                    val detection = asked.detection
                    val splits = lane.splits
                    free(lane)
                    // One that takes long is asked for less often, or a huge group would keep the rest waiting.
                    val at = asked.step.ordinal
                    detection.nextLook[at] = maxOf(detection.nextLook[at], clock() + minOf(took * REST, MOST_REST))
                    // Some of its blocks were given to a group of their own since: what fitted may be theirs.
                    // It is looked at again, as those blocks left are something new.
                    if (done != null && detection.splits == splits) done()
                    pump(lane)
                }
            }
        }
    }

    companion object {
        /** How long a tick may spend copying chunks. */
        private const val COPY_NANOS = 2_000_000L

        /** A group rests this many times as long as it took. */
        private const val REST = 4
        private const val MOST_REST = 30_000L

        fun worker(name: String): Executor =
            Executors.newSingleThreadExecutor { Thread(it, "Sky's Structure Map $name").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    }
}
