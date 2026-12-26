package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.RecogniseManager.Step
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** When a group is looked at again, and when not ([RecogniseManager]). */
class RecogniseManagerTest {

    companion object {
        @BeforeAll
        @JvmStatic
        fun setUp() {
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }

    private val BROKEN = 5_000

    private object Nothing : BlockSource {
        override fun hasChunk(chunkX: Int, chunkZ: Int) = true
        override fun getBlockState(pos: BlockPos): BlockState = Blocks.AIR.defaultBlockState()
    }

    private var now = 10_000L
    private val toDo = ArrayDeque<Runnable>()
    private var copies = 0
    private var slices = 1
    private val looked = ArrayList<Int>()

    private val manager = RecogniseManager({ toDo.add(it) }, { toDo.add(it) }, main = { it() }, clock = { now }, copying = {
        copies++
        var left = slices
        object : RecogniseManager.Copying {
            override fun more(until: Long) = if (it.minX == BROKEN) error("a broken chunk, on purpose") else if (--left <= 0) Nothing else null
        }
    })

    private var x = 0
    private fun group(id: Int, at: Int = 0) = Detection(id, StructureType.DUNGEON, OVERWORLD).also { it.add(at, 0, 0, Blocks.SPAWNER) }
    private fun more(d: Detection) = d.add(++x, 1, 0, Blocks.SPAWNER)

    private fun ask(d: Detection, step: Step = Step.MATCH) = manager.ask(d, step) { RecogniseManager.Job(d.bounds!!) { { looked.add(d.id) } } }

    private fun work() {
        manager.tick(0, 0)
        while (toDo.isNotEmpty()) toDo.removeFirst().run()
    }

    @Test
    fun nothingNewIsNotLookedAtAgain() {
        val d = group(1)
        repeat(20) {
            ask(d)
            work()
            now += 60_000
        }
        assertEquals(listOf(1), looked)
        more(d)
        ask(d)
        work()
        assertEquals(listOf(1, 1), looked)
    }

    @Test
    fun whatComesTooSoonIsLookedAtOnceTheWaitIsOver() {
        val d = group(1)
        ask(d)
        work()
        // The last of it a moment later, asked for once, and never again.
        now += 500
        more(d)
        ask(d)
        work()
        assertEquals(1, looked.size, "not yet")
        now += Step.MATCH.every
        work()
        assertEquals(2, looked.size)
    }

    @Test
    fun oneCopyAtATimeTheNearestFirst() {
        val far = group(1, 900)
        val near = group(2, 10)
        val middle = group(3, -300)
        listOf(far, near, middle).forEach(::ask)
        manager.tick(0, 0)
        assertEquals(1, copies, "the rest wait for the thread, not copied")
        while (toDo.isNotEmpty()) toDo.removeFirst().run()
        assertEquals(listOf(2, 3, 1), looked)
    }

    @Test
    fun aWideCopyIsSpreadOverTicks() {
        slices = 3
        ask(group(1))
        manager.tick(0, 0)
        manager.tick(0, 0)
        assertEquals(0, toDo.size)
        work()
        assertEquals(listOf(1), looked)
    }

    @Test
    fun whatWasBegunBeforeLeavingIsNotTakenIn() {
        ask(group(1))
        manager.tick(0, 0)
        ask(group(2))
        manager.clear()
        while (toDo.isNotEmpty()) toDo.removeFirst().run()
        work()
        assertEquals(emptyList<Int>(), looked)
        ask(group(3))
        work()
        assertEquals(listOf(3), looked)
    }

    @Test
    fun anAnswerForAGroupSplitSinceIsDropped() {
        val groups = Groups()
        fun row(from: Int) = (from until from + 40).map { ChunkScanner.SignatureBlock(it, 0, 0, Blocks.DIRT_PATH) }
        groups.add(StructureType.VILLAGE, OVERWORLD, row(0) + row(500), true)
        groups.add(StructureType.VILLAGE, OVERWORLD, (40 until 500).map { ChunkScanner.SignatureBlock(it, 0, 0, Blocks.DIRT_PATH) }, true)
        val d = groups.detections.single()
        ask(d)
        manager.tick(0, 0)
        groups.splitOff(d, listOf(Box(0, 0, 0, 200, 0, 0)), 12)
        while (toDo.isNotEmpty()) toDo.removeFirst().run()
        assertEquals(emptyList<Int>(), looked)
        // And it is asked for again: its blocks are not those it was asked for with.
        now += 60_000
        ask(d)
        work()
        assertEquals(1, looked.size)
    }

    @Test
    fun chunksThatCannotBeCopiedHoldUpNoOther() {
        ask(group(1, BROKEN))
        ask(group(2, 9_000))
        work()
        work()
        assertEquals(listOf(2), looked)
    }

    @Test
    fun oneThatFailsHoldsUpNoOther() {
        val d = group(1)
        manager.ask(d, Step.MATCH) { RecogniseManager.Job(d.bounds!!) { error("broken on purpose") } }
        ask(group(2, 50))
        work()
        assertEquals(listOf(2), looked)
    }
}
