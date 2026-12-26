package com.skystormer.skysstructuremap

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.util.Mth
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The way across the Nether's bedrock roof for [GhastPilot] on a horse: round holes in the roof,
 * portals, farms and anything else built on it. A block of the roof can be walked when the bedrock
 * under it is whole and the three blocks above are clear (no block, liquid, fire or portal); the
 * horse needs that for the blocks all round it too, being wider than one. The way is found over
 * the loaded chunks near you (A*, eight ways, no corners cut) and found again every half second
 * as you go, so what comes into view is taken into account.
 */
object RoofPath {

    /** The top layer of the Nether's bedrock roof. */
    const val ROOF = 127

    /** Whether you stand on the roof: in the Nether, above it. */
    fun on(level: Level, y: Double): Boolean = level.dimension() == Level.NETHER && y >= ROOF + 0.9

    private var path: IntArray? = null
    private var goalX = Int.MIN_VALUE
    private var goalZ = Int.MIN_VALUE
    private var plannedAt = 0

    fun reset() {
        path = null
        goalX = Int.MIN_VALUE
    }

    /**
     * Where to head next from [x], [z] on the way to [toX], [toZ]: a point on the way found, as far
     * along it as can be seen straight from here. Null when there is no way there from here.
     */
    fun steer(level: Level, x: Double, z: Double, toX: Double, toZ: Double, tick: Int): Pair<Double, Double>? =
        steer({ bx, bz -> walkable(level, bx, bz) }, x, z, toX, toZ, tick)

    /** [steer] over whatever [walkable] says of each block of the roof. */
    internal fun steer(walkable: (Int, Int) -> Boolean, x: Double, z: Double, toX: Double, toZ: Double, tick: Int): Pair<Double, Double>? {
        val gx = Mth.floor(toX)
        val gz = Mth.floor(toZ)
        // With no way found it is looked for no more often than with one.
        if (goalX == Int.MIN_VALUE || tick - plannedAt >= REPLAN_TICKS || abs(gx - goalX) + abs(gz - goalZ) > 8) {
            plannedAt = tick
            goalX = gx
            goalZ = gz
            find(walkable, Mth.floor(x), Mth.floor(z), gx, gz)
        }
        val way = path ?: return null
        // The furthest point of the way within reach that can be gone to in a straight line.
        val fromX = x
        val fromZ = z
        var nearest = 0
        var nearestDistance = Double.MAX_VALUE
        for (i in 0 until way.size / 2) {
            val d = hypot(way[i * 2] + 0.5 - fromX, way[i * 2 + 1] + 0.5 - fromZ)
            if (d < nearestDistance) {
                nearestDistance = d
                nearest = i
            }
        }
        var best = nearest
        for (i in nearest until way.size / 2) {
            val px = way[i * 2] + 0.5
            val pz = way[i * 2 + 1] + 0.5
            if (hypot(px - fromX, pz - fromZ) > SIGHT) break
            if (clear(walkable, fromX, fromZ, px, pz)) best = i
        }
        return (way[best * 2] + 0.5) to (way[best * 2 + 1] + 0.5)
    }

    /** Whether a horse can go in a straight line from one point to the other. */
    private fun clear(walkable: (Int, Int) -> Boolean, x1: Double, z1: Double, x2: Double, z2: Double): Boolean {
        // A tenth of a block at a time, or the corner of a block by a hole is gone over unseen; each block once.
        val steps = max(1, (hypot(x2 - x1, z2 - z1) * 10).toInt())
        var lastX = Int.MIN_VALUE
        var lastZ = Int.MIN_VALUE
        for (k in 0..steps) {
            val x = Mth.floor(x1 + (x2 - x1) * k / steps)
            val z = Mth.floor(z1 + (z2 - z1) * k / steps)
            if (x == lastX && z == lastZ) continue
            lastX = x
            lastZ = z
            if (!roomy(walkable, x, z)) return false
        }
        return true
    }

    /** A* from [sx], [sz] to [gx], [gz] (or the nearest walkable block to it), within [WINDOW] blocks of the start. */
    private fun find(walkable: (Int, Int) -> Boolean, sx: Int, sz: Int, gxIn: Int, gzIn: Int) {
        path = null
        val size = WINDOW * 2 + 1
        // The goal kept inside the window, along the way to it.
        var gx = gxIn
        var gz = gzIn
        val far = max(abs(gx - sx), abs(gz - sz))
        if (far > WINDOW - 2) {
            gx = sx + (gx - sx) * (WINDOW - 2) / far
            gz = sz + (gz - sz) * (WINDOW - 2) / far
        }
        // Each block: 0 not looked at, 1 can be stood on with room, 2 cannot.
        val known = ByteArray(size * size)
        // And each block by itself, with those just past the window: each is asked for by all round it.
        val wide = size + 2
        val whole = ByteArray(wide * wide)
        fun whole(x: Int, z: Int): Boolean {
            val i = (x - sx + WINDOW + 1) * wide + (z - sz + WINDOW + 1)
            if (whole[i].toInt() == 0) whole[i] = if (walkable(x, z)) 1 else 2
            return whole[i].toInt() == 1
        }
        fun walk(x: Int, z: Int): Boolean {
            val i = (x - sx + WINDOW) * size + (z - sz + WINDOW)
            if (x - sx !in -WINDOW..WINDOW || z - sz !in -WINDOW..WINDOW) return false
            if (known[i].toInt() == 0) known[i] = if ((-1..1).all { dx -> (-1..1).all { dz -> whole(x + dx, z + dz) } }) 1 else 2
            return known[i].toInt() == 1
        }
        if (!walk(gx, gz)) {
            // The nearest block to it that can be.
            var found = false
            search@ for (r in 1..GOAL_SEARCH) {
                for (dx in -r..r) for (dz in -r..r) {
                    if (max(abs(dx), abs(dz)) != r) continue
                    if (walk(gx + dx, gz + dz)) {
                        gx += dx
                        gz += dz
                        found = true
                        break@search
                    }
                }
            }
            if (!found) return
        }
        val cost = FloatArray(size * size) { Float.MAX_VALUE }
        val from = IntArray(size * size) { -1 }
        fun index(x: Int, z: Int) = (x - sx + WINDOW) * size + (z - sz + WINDOW)
        fun guess(x: Int, z: Int): Float {
            val dx = abs(x - gx)
            val dz = abs(z - gz)
            return (max(dx, dz) + (DIAGONAL_COST - 1) * min(dx, dz))
        }
        val open = PriorityQueue<LongArray>(compareBy { java.lang.Float.intBitsToFloat(it[1].toInt()) })
        val start = index(sx, sz)
        cost[start] = 0f
        open += longArrayOf(start.toLong(), java.lang.Float.floatToIntBits(guess(sx, sz)).toLong())
        var expanded = 0
        val goal = index(gx, gz)
        while (open.isNotEmpty() && expanded++ < MAX_EXPANDED) {
            val cell = open.poll()[0].toInt()
            if (cell == goal) break
            val cx = cell / size - WINDOW + sx
            val cz = cell % size - WINDOW + sz
            for (dx in -1..1) for (dz in -1..1) {
                if (dx == 0 && dz == 0) continue
                val nx = cx + dx
                val nz = cz + dz
                if (!walk(nx, nz)) continue
                if (dx != 0 && dz != 0 && (!walk(cx + dx, cz) || !walk(cx, cz + dz))) continue
                val n = index(nx, nz)
                val c = cost[cell] + if (dx != 0 && dz != 0) DIAGONAL_COST else 1f
                if (c < cost[n]) {
                    cost[n] = c
                    from[n] = cell
                    open += longArrayOf(n.toLong(), java.lang.Float.floatToIntBits(c + guess(nx, nz)).toLong())
                }
            }
        }
        if (from[goal] < 0 && goal != start) return
        val cells = ArrayList<Int>()
        var at = goal
        while (at >= 0) {
            cells += at
            if (at == start) break
            at = from[at]
        }
        cells.reverse()
        path = IntArray(cells.size * 2).also { out ->
            cells.forEachIndexed { i, c ->
                out[i * 2] = c / size - WINDOW + sx
                out[i * 2 + 1] = c % size - WINDOW + sz
            }
        }
    }

    /** Whether the horse can stand with its middle on [x], [z]: that block and all round it walkable. */
    private fun roomy(walkable: (Int, Int) -> Boolean, x: Int, z: Int): Boolean {
        for (dx in -1..1) for (dz in -1..1) if (!walkable(x + dx, z + dz)) return false
        return true
    }

    private val pos = BlockPos.MutableBlockPos()

    /** Whether [x], [z] of the roof can be stood on: whole bedrock below, nothing in the way above. */
    private fun walkable(level: Level, x: Int, z: Int): Boolean {
        // Not loaded yet: taken as open, and looked at again once it is.
        if (!level.chunkSource.hasChunk(x shr 4, z shr 4)) return true
        val below = level.getBlockState(pos.set(x, ROOF, z))
        if (!below.isFaceSturdy(level, pos, Direction.UP)) return false
        for (y in ROOF + 1..ROOF + HEADROOM) {
            val state = level.getBlockState(pos.set(x, y, z))
            if (!state.getCollisionShape(level, pos).isEmpty) return false
            if (!state.fluidState.isEmpty || state.`is`(Blocks.NETHER_PORTAL) || state.`is`(BlockTags.FIRE)) return false
        }
        return true
    }

    /** How far round you the way is looked for, in blocks. */
    private const val WINDOW = 48
    private const val REPLAN_TICKS = 10
    private const val MAX_EXPANDED = 20_000
    /** How far from the goal to look for a block to stand on when the goal itself cannot be. */
    private const val GOAL_SEARCH = 12
    /** The furthest point along the way it heads straight for, in blocks. */
    private const val SIGHT = 20.0
    private const val HEADROOM = 3
    private const val DIAGONAL_COST = 1.4142f
}
