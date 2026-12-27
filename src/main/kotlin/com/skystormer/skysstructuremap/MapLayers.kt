package com.skystormer.skysstructuremap

import com.mojang.blaze3d.vertex.VertexConsumer
import org.joml.Matrix4f

/** Something drawn on both maps under the icons, as rectangles of colour in blocks. */
interface MapLayer {
    /** What drawing it is called in the log: "Drawing ...". */
    val what: String

    /** Whether there is anything to draw; when no layer has, the maps are left alone. */
    val active: Boolean

    /** Draws what lies in [area]; [blocksPerUnit]: how many blocks one unit of the map's screen is. */
    fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area, blocksPerUnit: Float)

    fun drawMinimap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int)
}

/**
 * Every [MapLayer]: Bobby's saved chunks, then those of add-ons.
 *
 * Xaero's minimap draws its terrain one of two ways: from the World Map's data, or from its own (as it does
 * underground in cave mode). The minimap mixins hook both, and the second draws only when the first did
 * not this frame.
 */
object MapLayers {

    private val all: List<MapLayer> by lazy { listOf(BobbyCoverage) + Addons.extensions.flatMap { it.layers } }

    val active: Boolean get() = all.any { it.active }

    /** Called from the world map's drawing hook. */
    fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area, blocksPerUnit: Float) {
        for (layer in all) if (layer.active) layer.drawWorldMap(dimension, buffer, matrix, originX, originZ, area, blocksPerUnit)
    }

    private var drawnFromWorldMap = false

    /** Whether the minimap's own way should draw this frame. Asked first, so the buffer is only taken when it is needed. */
    @JvmStatic
    fun minimapStillToDraw(): Boolean {
        val drawn = drawnFromWorldMap
        drawnFromWorldMap = false
        return !drawn && active
    }

    /** Draws on the minimap, from either of its ways; [fromWorldMap] says which. */
    @JvmStatic
    fun drawMinimap(dimension: String?, matrix: Matrix4f, originX: Int, originZ: Int, buffer: VertexConsumer, fromWorldMap: Boolean) {
        if (fromWorldMap) drawnFromWorldMap = true
        if (dimension == null) return
        for (layer in all) HookErrors.step(layer.what) {
            if (layer.active) layer.drawMinimap(dimension, buffer, matrix, originX, originZ)
        }
    }
}
