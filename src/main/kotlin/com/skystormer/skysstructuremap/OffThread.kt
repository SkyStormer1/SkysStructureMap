package com.skystormer.skysstructuremap

import net.minecraft.client.Minecraft
import java.util.concurrent.Executors

/**
 * Work on the blocks round a group done on a thread of its own, so a large structure does not hold
 * up a frame: labelling a fortress's pieces ([FortressLabelling]), drawing a village ([VillageDrawing]).
 * The chunks' sections are copied on the main thread first (the world is only safe to read there,
 * and a copy is quick), and what was worked out is handed back to it. A group is worked on again
 * only once more of it has been seen, and at most every [everyMillis].
 */
open class OffThread<T : Any>(private val what: String, private val everyMillis: Long) {

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Sky's Structure Map $what").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    /** Groups being worked on now, by id. */
    private val busy = HashSet<Int>()

    /** How many blocks each group had when it was last worked on, and when that was. */
    private val doneAt = HashMap<Int, Int>()
    private val doneWhen = HashMap<Int, Long>()

    /**
     * Runs [work] on the blocks over [box], then [done] with what it worked out on the main thread,
     * unless already asked for what has been seen of [detection]. Main thread.
     */
    protected fun request(detection: Detection, box: Box, work: (BlockSource) -> T?, done: (T) -> Unit) {
        if (detection.id in busy || doneAt[detection.id] == detection.count) return
        val now = System.currentTimeMillis()
        if (now - (doneWhen[detection.id] ?: 0L) < everyMillis) {
            // Asked again once the wait is over, whether or not more arrives.
            detection.changed = true
            return
        }
        doneWhen[detection.id] = now
        val level = Minecraft.getInstance().level ?: return
        val snapshot = WorldSnapshot.of(level, box, 2)
        val count = detection.count
        busy.add(detection.id)
        worker.execute {
            val result = try {
                work(snapshot)
            } catch (e: Throwable) {
                Log.error("Could not work out ${detection.type.id} #${detection.id}'s $what", e)
                null
            }
            Minecraft.getInstance().execute {
                busy.remove(detection.id)
                doneAt[detection.id] = count
                if (result != null) {
                    done(result)
                    detection.changed = true
                }
            }
        }
    }

    fun clear() {
        doneAt.clear()
        doneWhen.clear()
    }
}
