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

    private val all: List<MapLayer> by lazy { listOf(BobbyCoverage) + Addons.gather("An add-on's map layers") { it.layers } }

    val active: Boolean get() = anyActive(all)

    internal fun anyActive(layers: List<MapLayer>): Boolean = layers.any { HookErrors.ask(it.what, false) { it.active } }

    /** Draws each of [layers] that has something to draw; one that fails does not keep the rest from it. */
    internal inline fun each(layers: List<MapLayer>, draw: (MapLayer) -> Unit) {
        for (layer in layers) HookErrors.step(layer.what) { if (layer.active) draw(layer) }
    }

    /** Called from the world map's drawing hook. */
    fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, area: Area, blocksPerUnit: Float) {
        each(all) { it.drawWorldMap(dimension, buffer, matrix, originX, originZ, area, blocksPerUnit) }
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
        each(all) { it.drawMinimap(dimension, buffer, matrix, originX, originZ) }
    }
}
