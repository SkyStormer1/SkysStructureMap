package com.skystormer.skysstructuremap

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.joml.Vector3f
import xaero.lib.XaeroLib
import xaero.map.MapProcessor
import xaero.map.graphics.CustomRenderTypes

/**
 * Each structure's box drawn on Xaero's world map as an outline of constant screen thickness, in
 * its kind's colour; fainter for one not visited yet.
 */
object Outlines {

    private var hookRan = false
    private var failed = false
    private val onScreen = OnScreen()
    /** What is on screen of each add-on's markers. */
    private val extras by lazy { Addons.extensions.map { it to OnScreen() } }

    @JvmStatic
    fun drawWorldMap(mapProcessor: MapProcessor, matrix: Matrix4f, originX: Int, originZ: Int) {
        if (!hookRan) {
            hookRan = true
            Log.info("World map outline hook working")
        }
        try {
            val dimension = mapProcessor.mapWorld?.currentDimension?.dimId?.let { dimensionId(it) } ?: return
            val blocksPerUnit = Matrix4f(matrix).invert().transformDirection(Vector3f(1f, 0f, 0f)).length().coerceAtLeast(1e-4f)
            // What is on screen, the map being centred on the origin, with room for a line past each edge.
            val window = Minecraft.getInstance().window
            val margin = LINE_WIDTH * blocksPerUnit + 16.0
            val area = Area.around(originX.toDouble(), originZ.toDouble(),
                window.guiScaledWidth * 0.5 * blocksPerUnit + margin, window.guiScaledHeight * 0.5 * blocksPerUnit + margin)
            // Every structure's box when outlines are on (or just this one's); spawn boxes, a
            // fortress's pieces included, whenever those are on.
            val markers = onScreen.of(Markers.visibleIn(dimension), area).filter {
                Config.outlines || it.outlined || (Config.spawnBoxesOnMap && SpawnBoxes.hasSpawns(it.type))
            }
            val extra = extras.flatMap { (extension, near) ->
                HookErrors.ask("Outlining an add-on's structures", emptyList()) {
                    near.of(extension.markersIn(dimension), area).filter { marker ->
                        HookErrors.ask("Outlining an add-on's structure", false) { marker.extra?.isOutlined(Config.outlines) == true }
                    }
                }
            }
            if (markers.isEmpty() && extra.isEmpty() && !MapLayers.active && GhastPilot.route == null) return
            val buffer = XaeroLib.INSTANCE.client.bufferProvider.getBuffer(CustomRenderTypes.MAP_COLOR_OVERLAY)
            MapLayers.drawWorldMap(dimension, buffer, matrix, originX, originZ, area, blocksPerUnit)
            val half = (LINE_WIDTH * blocksPerUnit / 2).toDouble()
            GhastPilot.drawWorldMap(dimension, buffer, matrix, originX, originZ, half)
            // Smaller than this on screen, a box is a dot under its icon: four bars each for nothing.
            val least = LEAST_SIZE * blocksPerUnit
            fun tooSmall(b: Box) = maxOf(b.sizeX, b.sizeZ) < least
            fun outline(b: Box, colour: Int, alpha: Float) =
                rectangle(buffer, matrix, b.minX.toDouble(), b.minZ.toDouble(), b.maxX + 1.0, b.maxZ + 1.0, half, originX, originZ, colour, alpha)
            for (marker in markers) {
                if (tooSmall(marker.box)) continue
                val alpha = if (marker.discovered) 1f else 0.45f
                if (Config.spawnBoxesOnMap && SpawnBoxes.hasSpawns(marker.type)) {
                    for (drawn in marker.boxes) {
                        val b = drawn.box
                        if (tooSmall(b)) continue
                        outline(b, drawn.colour, alpha)
                    }
                } else {
                    outline(marker.box, marker.type.colour, alpha)
                }
            }
            for (marker in extra) HookErrors.step("Outlining an add-on's structure") {
                if (!tooSmall(marker.box)) outline(marker.box, marker.type.colour, marker.alpha)
            }
        } catch (e: Throwable) {
            if (!failed) {
                failed = true
                Log.error("Could not draw structure outlines on the world map (logged once)", e)
            }
        }
    }

    private fun rectangle(
        buffer: VertexConsumer, matrix: Matrix4f, x1: Double, z1: Double, x2: Double, z2: Double, half: Double,
        originX: Int, originZ: Int, colour: Int, alpha: Float,
    ) {
        // Four bars, each widened by [half] either side of the edge; the long ones cover the corners.
        bar(buffer, matrix, x1 - half, z1 - half, x2 + half, z1 + half, originX, originZ, colour, alpha)
        bar(buffer, matrix, x1 - half, z2 - half, x2 + half, z2 + half, originX, originZ, colour, alpha)
        bar(buffer, matrix, x1 - half, z1 + half, x1 + half, z2 - half, originX, originZ, colour, alpha)
        bar(buffer, matrix, x2 - half, z1 + half, x2 + half, z2 - half, originX, originZ, colour, alpha)
    }

    /** A filled rectangle on the world map, in block coordinates, of [colour] (RGB) at [alpha]. */
    fun bar(
        buffer: VertexConsumer, matrix: Matrix4f, x1: Double, z1: Double, x2: Double, z2: Double,
        originX: Int, originZ: Int, colour: Int, alpha: Float,
    ) {
        val red = ((colour shr 16) and 0xFF) / 255f
        val green = ((colour shr 8) and 0xFF) / 255f
        val blue = (colour and 0xFF) / 255f
        val ax = (x1 - originX).toFloat()
        val az = (z1 - originZ).toFloat()
        val bx = (x2 - originX).toFloat()
        val bz = (z2 - originZ).toFloat()
        buffer.addVertex(matrix, ax, az, 0f).setColor(red, green, blue, alpha)
        buffer.addVertex(matrix, ax, bz, 0f).setColor(red, green, blue, alpha)
        buffer.addVertex(matrix, bx, bz, 0f).setColor(red, green, blue, alpha)
        buffer.addVertex(matrix, bx, az, 0f).setColor(red, green, blue, alpha)
    }

    /** In screen units. */
    private const val LINE_WIDTH = 2f
    private const val LEAST_SIZE = 5f
}
