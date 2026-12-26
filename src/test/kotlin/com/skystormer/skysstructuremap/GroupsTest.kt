package com.skystormer.skysstructuremap

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Blocks gathered into groups the same whichever way the groups near them are looked up. */
class GroupsTest {

    companion object {
        @BeforeAll
        @JvmStatic
        fun setUp() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }

    /** What joins what, worked out the plain way: each block compared with every group there is. */
    private class Plain(val reach: Int) {
        val groups = ArrayList<Pair<Int, ArrayList<Box>>>()
        private var next = 1
        private fun bounds(g: Pair<Int, ArrayList<Box>>) = g.second.reduce(Box::union)
        fun add(x: Int, y: Int, z: Int) {
            val cell = Box.of(x, y, z)
            val near = groups.filter { bounds(it).grow(reach).overlaps(cell) }
            val target = near.minByOrNull { bounds(it).gap(cell) } ?: (next++ to ArrayList<Box>()).also(groups::add)
            for (other in near) if (other !== target) {
                target.second.addAll(other.second)
                groups.remove(other)
            }
            target.second.add(cell)
        }
        fun outlines() = groups.sortedBy { it.first }.map { it.first to bounds(it) }
    }

    @Test
    fun groupsAreTheSameAsComparingWithEveryOne() {
        val random = java.util.Random(26)
        repeat(20) {
            val plain = Plain(Specs.of(StructureType.RUINED_PORTAL).merge)
            val groups = Groups()
            repeat(400) {
                // Round 0, 0, where squares left of and right of it must not be one.
                val x = random.nextInt(600) - 300
                val z = random.nextInt(600) - 300
                val y = random.nextInt(20)
                plain.add(x, y, z)
                groups.add(StructureType.RUINED_PORTAL, OVERWORLD, listOf(ChunkScanner.SignatureBlock(x, y, z, Blocks.OBSIDIAN)), true)
            }
            assertEquals(plain.outlines(), groups.detections.map { it.id to it.bounds })
        }
    }
}
