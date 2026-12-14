package com.skystormer.skysstructuremap

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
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
 * copies what it needs here and is done on a thread of its own ([OffThread], [Tracker]'s design fitting).
 */
class WorldSnapshot private constructor(
    private val sections: Long2ObjectOpenHashMap<PalettedContainer<BlockState>>,
    private val biomes: Long2ObjectOpenHashMap<PalettedContainer<Holder<Biome>>>,
    private val chunks: Set<Long>,
) : BlockSource {

    override fun hasChunk(chunkX: Int, chunkZ: Int) = key(chunkX, 0, chunkZ) in chunks

    override fun getBlockState(pos: BlockPos): BlockState =
        sections.get(key(pos.x shr 4, pos.y shr 4, pos.z shr 4))?.get(pos.x and 15, pos.y and 15, pos.z and 15) ?: AIR

    override fun biome(pos: BlockPos): String? =
        biomes.get(key(pos.x shr 4, pos.y shr 4, pos.z shr 4))?.get((pos.x shr 2) and 3, (pos.y shr 2) and 3, (pos.z shr 2) and 3)
            ?.unwrapKey()?.map { it.identifier().path }?.orElse(null)

    companion object {
        private val AIR: BlockState = Blocks.AIR.defaultBlockState()

        private fun key(x: Int, y: Int, z: Int) = BlockPos.asLong(x, y, z)

        /** The sections over [box] and [margin] blocks round it. Main thread. */
        fun of(level: ClientLevel, box: Box, margin: Int): WorldSnapshot {
            val sections = Long2ObjectOpenHashMap<PalettedContainer<BlockState>>()
            val biomes = Long2ObjectOpenHashMap<PalettedContainer<Holder<Biome>>>()
            val chunks = HashSet<Long>()
            for (cx in ((box.minX - margin) shr 4)..((box.maxX + margin) shr 4)) {
                for (cz in ((box.minZ - margin) shr 4)..((box.maxZ + margin) shr 4)) {
                    if (!level.hasChunk(cx, cz)) continue
                    chunks.add(key(cx, 0, cz))
                    val chunk = level.getChunk(cx, cz)
                    for (sy in ((box.minY - margin) shr 4)..((box.maxY + margin) shr 4)) {
                        val index = chunk.getSectionIndexFromSectionY(sy)
                        if (index < 0 || index >= chunk.sections.size) continue
                        val section = chunk.getSection(index)
                        if (section.hasOnlyAir()) continue
                        sections.put(key(cx, sy, cz), section.states.copy())
                        biomes.put(key(cx, sy, cz), section.biomes.copy())
                    }
                }
            }
            return WorldSnapshot(sections, biomes, chunks)
        }
    }
}
