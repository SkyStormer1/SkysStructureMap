package com.skystormer.skysstructuremap

import net.minecraft.client.Minecraft
import xaero.common.HudMod
import xaero.common.graphics.CustomRenderTypes
import xaero.common.graphics.renderer.multitexture.MultiTextureRenderTypeRenderer
import xaero.common.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider
import xaero.hud.minimap.element.render.MinimapElementGraphics
import xaero.hud.minimap.element.render.MinimapElementReader
import xaero.hud.minimap.element.render.MinimapElementRenderInfo
import xaero.hud.minimap.element.render.MinimapElementRenderLocation
import xaero.hud.minimap.element.render.MinimapElementRenderProvider
import xaero.hud.minimap.element.render.MinimapElementRenderer
import xaero.lib.client.graphics.XaeroBufferProvider

/**
 * The same structure icons on Xaero's Minimap, through its own element system (as Sky's Map
 * Exposer draws its markers), smaller than on the world map. Only those inside the minimap are
 * drawn: Xaero would otherwise pin every one further away to its edge, as it does waypoints.
 *
 * Only touched when Xaero's Minimap is installed.
 */
object MinimapMarkers {

    class Context {
        var markers: List<Marker> = emptyList()
        var next = 0
        var icons: MultiTextureRenderTypeRenderer? = null
        /** The dimension the minimap itself is showing, taken from Xaero before each frame's elements. */
        var dimension: String? = null
        /**
         * Around the middle of the minimap, past any edge it can have, in the dimension it shows:
         * Xaero gives the middle converted into that one already.
         */
        var area: Area? = null
    }

    /**
     * The dimension the minimap is showing, which Xaero gives with each frame. The world map's own
     * dimension is not it: with the map left on the overworld, nether structures were dropped and
     * overworld ones scattered across the nether minimap at their overworld coordinates.
     */
    private fun dimension(context: Context): String? =
        context.dimension ?: Minecraft.getInstance().level?.let { dimensionId(it) }

    /** The markers of one [layer] near enough to be on the minimap: this mod's own, or an add-on's. */
    class Provider(private val feature: String, private val layer: (String) -> List<Marker>) : MinimapElementRenderProvider<Marker, Context>() {
        private val onScreen = OnScreen()

        override fun begin(location: MinimapElementRenderLocation, context: Context) {
            context.markers = HookErrors.guard(feature, emptyList()) {
                dimension(context)?.let { onScreen.of(layer(it), context.area) } ?: emptyList()
            }
            context.next = 0
        }

        override fun hasNext(location: MinimapElementRenderLocation, context: Context): Boolean = context.next < context.markers.size

        override fun getNext(location: MinimapElementRenderLocation, context: Context): Marker = context.markers[context.next++]

        override fun end(location: MinimapElementRenderLocation, context: Context) {
            context.markers = emptyList()
        }
    }

    class Reader : MinimapElementReader<Marker, Context>() {
        override fun isHidden(marker: Marker, context: Context): Boolean = false
        /**
         * Xaero places an element at its coordinates times this, divided by the scale of the
         * background it is drawing (8 while the minimap shows the nether and you are in the
         * overworld, 1 in your own dimension), and the minimap is already centred on your position
         * converted into the dimension it is showing. These markers are read from that dimension
         * too, so matching the background's scale leaves them exactly where they are. Returning 1
         * instead drew them eight times too close to the middle, and the default (the scale of the
         * dimension you are standing in) has the same fault.
         */
        override fun getCoordinateScale(marker: Marker, context: Context, info: MinimapElementRenderInfo): Double =
            info.backgroundCoordinateScale

        override fun getRenderX(marker: Marker, context: Context, partialTicks: Float): Double = (marker.box.minX + marker.box.maxX + 1) / 2.0
        override fun getRenderY(marker: Marker, context: Context, partialTicks: Float): Double = marker.y.toDouble()
        override fun getRenderZ(marker: Marker, context: Context, partialTicks: Float): Double = (marker.box.minZ + marker.box.maxZ + 1) / 2.0
        override fun getInteractionBoxLeft(marker: Marker, context: Context, partialTicks: Float): Int = -half()
        override fun getInteractionBoxRight(marker: Marker, context: Context, partialTicks: Float): Int = half()
        override fun getInteractionBoxTop(marker: Marker, context: Context, partialTicks: Float): Int = -half()
        override fun getInteractionBoxBottom(marker: Marker, context: Context, partialTicks: Float): Int = half()
        override fun getRenderBoxLeft(marker: Marker, context: Context, partialTicks: Float): Int = -half()
        override fun getRenderBoxRight(marker: Marker, context: Context, partialTicks: Float): Int = half()
        override fun getRenderBoxTop(marker: Marker, context: Context, partialTicks: Float): Int = -half()
        override fun getRenderBoxBottom(marker: Marker, context: Context, partialTicks: Float): Int = half()
        override fun getLeftSideLength(marker: Marker, minecraft: Minecraft): Int = minecraft.font.width(marker.name) + 9
        override fun getMenuName(marker: Marker): String = marker.name
        override fun getFilterName(marker: Marker): String = marker.name
        override fun getMenuTextFillLeftPadding(marker: Marker): Int = 0
        override fun getRightClickTitleBackgroundColor(marker: Marker): Int = marker.type.colour
        override fun shouldScaleBoxWithOptionalScale(): Boolean = true
    }

    /** Draws the markers of one [layer]. [feature] is what it is called should it fail: only that is switched off then. */
    class Renderer(private val feature: String, private val below: Boolean, layer: (String) -> List<Marker>) :
        MinimapElementRenderer<Marker, Context>(Reader(), Provider(feature, layer), Context()) {

        // Xaero draws these in ascending order; an add-on's go just under the structures found.
        override fun getOrder(): Int = if (below) super.getOrder() - 1 else super.getOrder()

        override fun shouldRender(location: MinimapElementRenderLocation): Boolean =
            location == MinimapElementRenderLocation.OVER_MINIMAP || location == MinimapElementRenderLocation.IN_MINIMAP

        override fun preRender(info: MinimapElementRenderInfo, buffers: XaeroBufferProvider, renderers: MultiTextureRenderTypeRendererProvider) {
            // Xaero calls this before it asks the provider for the elements, so the provider has it.
            HookErrors.guard(feature) {
                context.dimension = info.mapDimension?.let { dimensionId(it) }
                context.area = Area.around(info.renderPos.x, info.renderPos.z, REACH.toDouble(), REACH.toDouble())
                context.icons = renderers.getRenderer(CustomRenderTypes.GUI_NEAREST)
            }
        }

        override fun postRender(info: MinimapElementRenderInfo, buffers: XaeroBufferProvider, renderers: MultiTextureRenderTypeRendererProvider) {
            HookErrors.guard(feature) {
                context.icons?.let(renderers::draw)
                buffers.endBatch()
            }
            context.icons = null
        }

        override fun renderElement(
            marker: Marker, highlighted: Boolean, outOfBounds: Boolean, depth: Double, scale: Float,
            partialX: Double, partialY: Double, info: MinimapElementRenderInfo, graphics: MinimapElementGraphics, buffers: XaeroBufferProvider,
        ): Boolean {
            // Past the minimap's edge Xaero would pin it there; structures only show when in view.
            if (outOfBounds) return false
            val pose = graphics.pose()
            pose.pushPose()
            HookErrors.guard(feature) {
                pose.translate(partialX, partialY, 0.0)
                pose.scale(scale, scale, 1f)
                if (!Icons.draw(marker, pose.last().pose(), size()) { context.icons?.begin(it) }) {
                    graphics.fill(-half() + 1, -half() + 1, half() - 1, half() - 1, 0xFF000000.toInt() or (marker.type.colour and 0xFFFFFF))
                }
            }
            pose.popPose()
            return true
        }
    }

    /** Registers with Xaero's Minimap, once it has started. */
    fun register(): Boolean {
        val handler = HudMod.INSTANCE?.minimap?.overMapRendererHandler ?: return false
        for (extension in Addons.extensions) handler.add(Renderer("$FEATURE of ${Addons.nameOf(extension)}", below = true, extension::markersIn))
        handler.add(Renderer(FEATURE, below = false, Markers::visibleIn))
        return true
    }

    /** The icon's size on the minimap, in its element units: about half the world map's, times its own size setting. */
    private fun size(): Float = SIZE * Config.minimapIconScale
    private fun half(): Int = (size() / 2).toInt()
    private const val SIZE = 14f
    private const val FEATURE = "the icons on the minimap"
    /** How far from its middle the minimap is asked for icons, in blocks: past its edge however far out it is zoomed. */
    private const val REACH = 2048
}
