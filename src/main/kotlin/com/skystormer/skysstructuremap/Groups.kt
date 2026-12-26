package com.skystormer.skysstructuremap

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import java.util.EnumMap

/**
 * Signature blocks gathered into groups, one [Detection] for each structure they could be: blocks
 * close to a group of the same kind join it, and two groups a block joins become one, unless one
 * was split from the other ([splitOff]). [Tracker]
 * keeps one of these for the chunks around you, and a scan of Bobby's cache ([BobbyScan]) one of
 * its own for each dimension it reads.
 *
 * To monitor: nothing stops a group growing far past any one structure. Where players have built
 * all over (paths, doors, barrels, workstations), village blocks chain from one build to the next,
 * and a group becomes one [Detection] however many villages it holds, tried from only a few
 * anchors (`TemplateFit.fitAnchored`). On a busy survival server, a scan of Bobby's cache has
 * joined the whole area around spawn, well over a thousand blocks across, into one village group
 * and found no village in it, missing a real one there that live detection, which only sees the
 * chunks around you, had found. Ancient cities side by side chained the same way, and are now
 * split once one city's centre is known ([splitOff], `Tracker.splitOffNext`). Villages are not:
 * a house fits anywhere in a village, so a box from one may not cover the village, and splitting
 * there could cut a village in two. Watch for groups like it ("village #… at Box(…)" lines far
 * wider than a village in the log).
 */
class Groups(private var nextId: Int = 1) {

    /** Every group, oldest first: each has a higher id than the ones before it. */
    val detections: List<Detection>
        get() = listed ?: byId.values.toList().also { listed = it }

    private val byId = LinkedHashMap<Int, Detection>()

    /** [detections], remade only when one has come or gone. */
    private var listed: List<Detection>? = null

    /**
     * The groups of one kind by the squares of [SQUARE] blocks their bounds reach into, so a block is
     * only compared with the groups it could join, not with every one since you came. A group stays
     * listed where its bounds once were, which costs a look and changes nothing.
     */
    private class Nearby(val reach: Int) {
        private val squares = Long2ObjectOpenHashMap<ArrayList<Detection>>()

        private inline fun each(box: Box, action: (Long) -> Unit) {
            for (x in (box.minX shr SQUARE)..(box.maxX shr SQUARE)) for (z in (box.minZ shr SQUARE)..(box.maxZ shr SQUARE)) action(cellKey(x, z))
        }

        /** [detection]'s bounds are now what they are, and were [before] (null for a new one). */
        fun grown(detection: Detection, before: Box?) {
            val now = detection.bounds?.grow(reach) ?: return
            val was = before?.grow(reach)
            if (was != null && was.minX shr SQUARE == now.minX shr SQUARE && was.maxX shr SQUARE == now.maxX shr SQUARE &&
                was.minZ shr SQUARE == now.minZ shr SQUARE && was.maxZ shr SQUARE == now.maxZ shr SQUARE) return
            each(now) { key -> squares.computeIfAbsent(key) { _ -> ArrayList(2) }.let { if (detection !in it) it.add(detection) } }
        }

        fun remove(gone: Set<Detection>) {
            val lists = squares.values.iterator()
            while (lists.hasNext()) {
                val list = lists.next()
                if (list.removeAll(gone) && list.isEmpty()) lists.remove()
            }
        }

        /** Those whose bounds could be within [reach] of [cell], oldest first. */
        fun around(cell: Box): List<Detection> {
            var found: MutableSet<Detection>? = null
            each(cell) { key -> squares.get(key)?.let { list -> found = (found ?: HashSet()).also { it.addAll(list) } } }
            return found?.sortedBy { it.id }.orEmpty()
        }
    }

    private val byType = EnumMap<StructureType, Nearby>(StructureType::class.java)

    private fun nearby(type: StructureType) = byType.getOrPut(type) { Nearby(Specs.of(type).merge) }

    operator fun contains(detection: Detection): Boolean = byId[detection.id] === detection

    fun clear() {
        byId.clear()
        listed = null
        byType.clear()
    }

    /** Lets go of every group [gone] says to, and answers them. */
    fun letGo(gone: (Detection) -> Boolean): List<Detection> {
        val let = byId.values.filter(gone)
        if (let.isEmpty()) return let
        for ((type, some) in let.groupBy { it.type }) byType[type]?.remove(some.toSet())
        for (detection in let) {
            byId.remove(detection.id)
            // A copy: one split off is apart from itself too.
            detection.apart.toList().forEach { it.apart.remove(detection) }
        }
        listed = null
        return let
    }

    fun add(type: StructureType, dimension: String, found: List<ChunkScanner.SignatureBlock>, keepBlocks: Boolean) {
        val ofType = nearby(type)
        val reach = Specs.of(type).merge
        for (group in found.groupBy { Detection.cellKey(it.x, it.y, it.z) }.values) {
            var cell = Box.of(group[0].x, group[0].y, group[0].z)
            for (f in group) cell = cell.including(f.x, f.y, f.z)
            // Mineshafts by their own fences, not their outline: a group's box grows over the ground
            // between the mineshafts it holds, and took in all round it, one 45,699 fences and 47 rooms.
            val near = ofType.around(cell).filter { it.bounds?.grow(reach)?.overlaps(cell) == true && (type != StructureType.MINESHAFT || it.nearCells(cell, reach)) }
            // The nearest takes the blocks; others near them join it, unless split from it.
            val target = near.minByOrNull { it.bounds!!.gap(cell) } ?: Detection(nextId++, type, dimension).also {
                byId[it.id] = it
                listed = null
            }
            val before = target.bounds
            val joining = near.filter { it !== target && it !in target.apart }
            if (joining.isNotEmpty()) {
                for (other in joining) target.absorb(other)
                val gone = joining.toSet()
                gone.forEach { byId.remove(it.id) }
                listed = null
                ofType.remove(gone)
                Log.info("Joined {} groups of {} blocks into #{}", joining.size + 1, type.id, target.id)
            }
            for (f in group) target.add(f.x, f.y, f.z, f.block, keepBlocks, f.inBiome)
            ofType.grown(target, before)
        }
    }

    /**
     * Moves [detection]'s blocks outside all of [keep] into a group of their own, when there are at least
     * [least] of them, and keeps the two apart from then on: blocks of two structures that chain
     * into one group (two ancient cities side by side), once one is known, leave the other to be
     * matched by itself. Answers the new group.
     */
    fun splitOff(detection: Detection, keep: List<Box>, least: Int): Detection? {
        val outside = detection.countOutside(keep)
        // Every block outside: the new group would be this one again, split again for ever.
        if (outside < least || outside == detection.count) return null
        val other = Detection(nextId++, detection.type, detection.dimension)
        detection.moveOutside(keep, other)
        detection.apart.add(other)
        // Apart from every group this one was split from too: a long chain is split again and again,
        // and the last of it was otherwise free to be taken for a structure the first was told apart into.
        other.apart.addAll(detection.apart)
        other.apart.add(detection)
        byId[other.id] = other
        listed = null
        nearby(detection.type).grown(other, null)
        Log.info("Split {} blocks of {} #{} beyond {} into #{}", other.count, detection.type.id, detection.id, keep, other.id)
        return other
    }

    private companion object {
        /** Squares of 64 blocks, as a shift. */
        const val SQUARE = 6
    }
}
