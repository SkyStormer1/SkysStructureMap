package com.skystormer.skysstructuremap

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.PalettedContainer

/**
 * Copies of the loaded chunk sections over a box, and their biomes, readable from any thread. The
 * world is only safe to read on the main thread, and a copy is quick, so work too slow for a frame
 * copies what it needs here and is done on a thread of its own ([RecogniseManager]).
 */
class WorldSnapshot private constructor(
    private val sections: Long2ObjectOpenHashMap<PalettedContainer<BlockState>>,
    private val biomes: Long2ObjectOpenHashMap<PalettedContainer<Holder<Biome>>>,
    private val chunks: LongOpenHashSet,
) : BlockSource {

    override fun hasChunk(chunkX: Int, chunkZ: Int) = chunks.contains(key(chunkX, 0, chunkZ))

    override fun getBlockState(pos: BlockPos): BlockState =
        sections.get(key(pos.x shr 4, pos.y shr 4, pos.z shr 4))?.get(pos.x and 15, pos.y and 15, pos.z and 15) ?: AIR

    override fun biome(pos: BlockPos): String? =
        biomes.get(key(pos.x shr 4, pos.y shr 4, pos.z shr 4))?.get((pos.x shr 2) and 3, (pos.y shr 2) and 3, (pos.z shr 2) and 3)
            ?.unwrapKey()?.map { it.identifier().path }?.orElse(null)

    companion object {
        private val AIR: BlockState = Blocks.AIR.defaultBlockState()

        private fun key(x: Int, y: Int, z: Int) = BlockPos.asLong(x, y, z)

    }

    /**
     * The copy of the sections over [box] being made, a chunk at a time, so a wide one can be spread
     * over a few ticks. A chunk that comes or goes meanwhile is there or not, never half. Main thread.
     */
    class Copy(private val level: ClientLevel, private val box: Box) : RecogniseManager.Copying {
        private val sections = Long2ObjectOpenHashMap<PalettedContainer<BlockState>>()
        private val biomes = Long2ObjectOpenHashMap<PalettedContainer<Holder<Biome>>>()
        private val chunks = LongOpenHashSet()
        private var cx = box.minX shr 4
        private var cz = box.minZ shr 4

        override fun more(until: Long): BlockSource? {
            while (cx <= box.maxX shr 4) {
                chunk(cx, cz)
                if (++cz > box.maxZ shr 4) {
                    cz = box.minZ shr 4
                    cx++
                }
                if (System.nanoTime() > until && cx <= box.maxX shr 4) return null
            }
            return WorldSnapshot(sections, biomes, chunks)
        }

        private fun chunk(cx: Int, cz: Int) {
            if (!level.hasChunk(cx, cz)) return
            chunks.add(key(cx, 0, cz))
            val chunk = level.getChunk(cx, cz)
            for (sy in (box.minY shr 4)..(box.maxY shr 4)) {
                val index = chunk.getSectionIndexFromSectionY(sy)
                if (index < 0 || index >= chunk.sections.size) continue
                val section = chunk.getSection(index)
                // The biome of the air over the sea is asked for too.
                biomes.put(key(cx, sy, cz), section.biomes.copy())
                if (!section.hasOnlyAir()) sections.put(key(cx, sy, cz), section.states.copy())
            }
        }
    }
}
