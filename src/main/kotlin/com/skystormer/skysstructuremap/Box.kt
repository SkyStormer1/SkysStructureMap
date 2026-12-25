package com.skystormer.skysstructuremap

import net.minecraft.world.phys.AABB

/**
 * A box of whole blocks, both corners included, the way Minecraft's own structure bounding boxes
 * are: a block at `maxX` is inside it.
 */
data class Box(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int) {

    val centreX: Int get() = Math.floorDiv(minX + maxX, 2)
    val centreY: Int get() = Math.floorDiv(minY + maxY, 2)
    val centreZ: Int get() = Math.floorDiv(minZ + maxZ, 2)
    val sizeX: Int get() = maxX - minX + 1
    val sizeY: Int get() = maxY - minY + 1
    val sizeZ: Int get() = maxZ - minZ + 1

    /**
     * Whether a structure could have this box: the right way round, inside the world, and no bigger
     * than any structure. Worked out in longs: a box from a chat line or a file can be so wide that
     * its size as an int comes out negative.
     */
    fun isPossible(): Boolean =
        minX <= maxX && minY <= maxY && minZ <= maxZ &&
            minX >= -WORLD_EDGE && maxX <= WORLD_EDGE && minZ >= -WORLD_EDGE && maxZ <= WORLD_EDGE &&
            minY >= -MOST_HIGH && maxY <= MOST_HIGH &&
            maxX.toLong() - minX < MOST_ACROSS && maxZ.toLong() - minZ < MOST_ACROSS && maxY.toLong() - minY < MOST_ACROSS

    fun union(other: Box) = Box(
        minOf(minX, other.minX), minOf(minY, other.minY), minOf(minZ, other.minZ),
        maxOf(maxX, other.maxX), maxOf(maxY, other.maxY), maxOf(maxZ, other.maxZ),
    )

    fun including(x: Int, y: Int, z: Int) = Box(
        minOf(minX, x), minOf(minY, y), minOf(minZ, z),
        maxOf(maxX, x), maxOf(maxY, y), maxOf(maxZ, z),
    )

    fun grow(sideways: Int, down: Int = sideways, up: Int = sideways) =
        Box(minX - sideways, minY - down, minZ - sideways, maxX + sideways, maxY + up, maxZ + sideways)

    /** This box cut down to what lies inside [within]. */
    fun clampedTo(within: Box) = Box(
        maxOf(minX, within.minX), maxOf(minY, within.minY), maxOf(minZ, within.minZ),
        minOf(maxX, within.maxX), minOf(maxY, within.maxY), minOf(maxZ, within.maxZ),
    )

    fun overlaps(other: Box): Boolean =
        minX <= other.maxX && maxX >= other.minX &&
            minY <= other.maxY && maxY >= other.minY &&
            minZ <= other.maxZ && maxZ >= other.minZ

    /** How many columns (x by z) this box shares with [other]. */
    fun overlapArea(other: Box): Long {
        val x = minOf(maxX, other.maxX) - maxOf(minX, other.minX) + 1
        val z = minOf(maxZ, other.maxZ) - maxOf(minZ, other.minZ) + 1
        return if (x > 0 && z > 0) x.toLong() * z else 0L
    }

    fun contains(x: Int, y: Int, z: Int): Boolean = x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    /** Whether an entity's hitbox reaches into any of these blocks. */
    fun touches(hitbox: AABB): Boolean =
        hitbox.minX < maxX + 1 && hitbox.maxX > minX &&
            hitbox.minY < maxY + 1 && hitbox.maxY > minY &&
            hitbox.minZ < maxZ + 1 && hitbox.maxZ > minZ

    /** How many blocks apart this and [other] are at their nearest: 0 when they overlap, 1 when they touch. */
    fun gap(other: Box): Int = maxOf(
        maxOf(minX - other.maxX, other.minX - maxX, 0),
        maxOf(minY - other.maxY, other.minY - maxY, 0),
        maxOf(minZ - other.maxZ, other.minZ - maxZ, 0),
    )

    /** How far ([x], [z]) is from this box sideways, ignoring height: 0 inside it. */
    fun horizontalDistance(x: Double, z: Double): Double {
        val dx = maxOf(minX - x, 0.0, x - (maxX + 1))
        val dz = maxOf(minZ - z, 0.0, z - (maxZ + 1))
        return Math.sqrt(dx * dx + dz * dz)
    }

    fun describeSize(): String = "$sizeX × $sizeZ blocks, $sizeY high"

    companion object {
        private const val WORLD_EDGE = 30_000_000
        private const val MOST_HIGH = 4096
        private const val MOST_ACROSS = 4096

        /** The box between two corners, whichever way round they are: an old file has one saved inside out. */
        fun between(x: Int, y: Int, z: Int, x2: Int, y2: Int, z2: Int) =
            Box(minOf(x, x2), minOf(y, y2), minOf(z, z2), maxOf(x, x2), maxOf(y, y2), maxOf(z, z2))

        fun of(x: Int, y: Int, z: Int) = Box(x, y, z, x, y, z)
    }
}
