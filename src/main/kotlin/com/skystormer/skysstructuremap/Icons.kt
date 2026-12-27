package com.skystormer.skysstructuremap

//? if >=26.3 {
import com.mojang.renderpearl.api.textures.GpuTextureView
//?} else {
/*import com.mojang.blaze3d.textures.GpuTextureView
*///?}
import com.mojang.blaze3d.vertex.BufferBuilder
import net.minecraft.resources.Identifier
import org.joml.Matrix4f

/**
 * Each kind of structure's 16×16 picture, in `assets/skysstructuremap/textures/structure/`. They are
 * this mod's own, drawn from the pixel grids in `tools/icons.ps1`.
 */
object Icons {

    /** Each made once: asked for by every icon in every frame. */
    private val IDS = StructureType.entries.map { Identifier.fromNamespaceAndPath("skysstructuremap", "textures/structure/${it.id}.png") }

    fun id(type: StructureType): Identifier = IDS[type.ordinal]

    private val TICK: Identifier = Identifier.fromNamespaceAndPath("skysstructuremap", "textures/structure/completed.png")

    private var failed = false

    /** The loaded texture, or null (logged once) when it cannot be. */
    fun view(type: StructureType): GpuTextureView? = load(id(type))

    /**
     * Draws [marker]'s picture (its kind's, unless an add-on gave it one) in the middle of [pose], with the tick of a
     * completed one. [begin] gives the buffer a picture is drawn in: each map has a kind of its own. False when the
     * picture could not be loaded, or there is no buffer: something else is to be drawn then.
     */
    fun draw(marker: Marker, pose: Matrix4f, size: Float, begin: (GpuTextureView) -> BufferBuilder?): Boolean {
        val view = marker.extra?.picture?.let(::load) ?: view(marker.type) ?: return false
        quad(begin(view) ?: return false, pose, size, marker.alpha)
        if (marker.completed) load(TICK)?.let(begin)?.let { tick(it, pose, size) }
        return true
    }

    fun load(id: Identifier): GpuTextureView? = try {
        VersionCompat.textureView(id)
    } catch (e: Throwable) {
        if (!failed) {
            failed = true
            Log.error("Could not load the icon $id (logged once)", e)
        }
        null
    }

    /** The tick, a little over half the icon's [size], on its lower right, overlapping the edge. */
    fun tick(buffer: BufferBuilder, matrix: Matrix4f, size: Float) {
        val s = size * 0.6f
        val left = size * 0.2f
        val top = -size * 0.05f
        buffer.addVertex(matrix, left, top + s, 0f).setColor(1f, 1f, 1f, 1f).setUv(0f, 1f)
        buffer.addVertex(matrix, left + s, top + s, 0f).setColor(1f, 1f, 1f, 1f).setUv(1f, 1f)
        buffer.addVertex(matrix, left + s, top, 0f).setColor(1f, 1f, 1f, 1f).setUv(1f, 0f)
        buffer.addVertex(matrix, left, top, 0f).setColor(1f, 1f, 1f, 1f).setUv(0f, 0f)
    }

    /** The whole picture as a square [size] units across, centred on the pose's origin. */
    fun quad(buffer: BufferBuilder, matrix: Matrix4f, size: Float, alpha: Float) {
        val half = size / 2f
        buffer.addVertex(matrix, -half, half, 0f).setColor(1f, 1f, 1f, alpha).setUv(0f, 1f)
        buffer.addVertex(matrix, half, half, 0f).setColor(1f, 1f, 1f, alpha).setUv(1f, 1f)
        buffer.addVertex(matrix, half, -half, 0f).setColor(1f, 1f, 1f, alpha).setUv(1f, 0f)
        buffer.addVertex(matrix, -half, -half, 0f).setColor(1f, 1f, 1f, alpha).setUv(0f, 0f)
    }
}
