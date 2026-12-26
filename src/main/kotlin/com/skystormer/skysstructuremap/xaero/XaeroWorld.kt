package com.skystormer.skysstructuremap.xaero

import com.skystormer.skysstructuremap.WorldReading
import com.skystormer.skysstructuremap.dimensionId
import net.minecraft.client.multiplayer.ClientLevel
import xaero.map.WorldMapSession

/**
 * Which world of a server Xaero's World Map is on, by its own Map Selection (Single, World Spawn,
 * Manual, or told by the server). It keeps one map per world in each dimension, and this is that
 * map's id. Only reading: nothing of Xaero's is changed.
 */
object XaeroWorld {

    /** Xaero's Map Selection when the player picks the world by hand. */
    private const val MANUAL = 1

    /** What Xaero says for [level], or null when it has no map to ask (not started, say). */
    fun read(level: ClientLevel): WorldReading? {
        val processor = WorldMapSession.getCurrentSession()?.mapProcessor ?: return null
        val world = processor.mapWorld ?: return null
        val ids = HashMap<String, String>()
        for (dimension in world.dimensionsList) {
            ids[dimensionId(dimension.dimId ?: continue)] = dimension.currentMultiworld ?: continue
        }
        val here = world.getDimension(level.dimension())
        // Settled once it draws the level you are in, into a map it has chosen and may write to.
        val settled = processor.world === level && processor.isMapWorldUsable && !processor.isWaitingForWorldUpdate &&
            here?.currentMultiworld != null && here.currentMultiworldWritable
        return WorldReading(ids, settled, byHand = world.currentMultiworldType == MANUAL)
    }
}
