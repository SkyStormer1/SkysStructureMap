package com.skystormer.skysstructuremap.gui

import com.skystormer.skysstructuremap.Addons
import com.skystormer.skysstructuremap.Config
import com.skystormer.skysstructuremap.HookErrors
import com.skystormer.skysstructuremap.Icons
import com.skystormer.skysstructuremap.Markers
import com.skystormer.skysstructuremap.Structure
import com.skystormer.skysstructuremap.StructureStore
import com.skystormer.skysstructuremap.StructureType
import com.skystormer.skysstructuremap.VersionCompat
import com.skystormer.skysstructuremap.isShown
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import java.lang.ref.WeakReference

/**
 * The legend on Xaero's world map: a small see-through panel with one line per kind of structure
 * that can exist in the dimension the map is showing, with its icon and how many you have
 * discovered. Clicking a line shows or hides that kind. Add-ons put switches and lines of their own on it.
 *
 * The header's switches hide every kind at once (and bring back just those), turn box outlines and
 * not-yet-visited structures on and off, and open the settings; with more kinds than lines, the list scrolls with the wheel. It is as wide as its text
 * needs, so nothing overlaps at any GUI scale. Moving, folding, docking under another panel, the
 * grips and the size are [DockPanel]'s.
 */
object Legend {

    private const val ROW = DockPanel.ROW

    private const val BACKGROUND = 0x70000000
    private const val HOVER = 0x30FFFFFF
    private const val OFF = 0xFF9A9A9A.toInt()

    private const val TITLE = "Structures"
    private const val FEATURE = "the legend"
    private const val SWITCH = "An add-on's switch in the legend"

    /** How wide a tooltip may be before it wraps onto another line. */
    private const val TOOLTIP_WIDTH = 170

    /** The panel on the map screen open now, for the scroll hook in `GuiMapMixin`. */
    private var current = WeakReference<Panel>(null)

    fun addTo(screen: Screen) {
        val panel = Panel(screen)
        Screens.getWidgets(screen).add(panel)
        current = WeakReference(panel)
    }

    /** Called before Xaero zooms the map: true when the wheel was over the legend and scrolled it. */
    @JvmStatic
    fun scrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
        val panel = current.get() ?: return false
        if (!panel.isShown || !panel.isMouseOver(mouseX, mouseY)) return false
        panel.scroll(amount)
        return true
    }

    class Panel(screen: Screen) : DockPanel(screen, "skysstructuremap:legend", TITLE) {

        private var offset = 0
        override var scrollOffset: Int
            get() = offset
            set(value) { offset = value }
        private var dimension: String? = null

        override fun savedLeft(width: Int) = screen.width - Config.legendRight - width
        override fun saveLeft(left: Int, width: Int) { Config.legendRight = screen.width - left - width }
        override var savedWidth: Int
            get() = Config.legendWidth
            set(value) { Config.legendWidth = value }
        override var savedTop: Int
            get() = Config.legendTop
            set(value) { Config.legendTop = value }
        override var savedRows: Int
            get() = Config.legendRows
            set(value) { Config.legendRows = value }
        override var savedOpen: Boolean
            get() = Config.legendOpen
            set(value) { Config.legendOpen = value }
        override var savedScale: Float
            get() = Config.legendScale
            set(value) { Config.legendScale = value }
        override var savedExtra: Int
            get() = Config.legendExtra
            set(value) { Config.legendExtra = value }
        override var savedUnder: String
            get() = Config.legendUnder
            set(value) { Config.legendUnder = value }
        override val maxScale get() = Config.panelMaxScale
        override fun save() = Config.save()

        override val background = BACKGROUND
        override val listTop = ROW + 1

        /** The kinds that can generate in the dimension the map shows; all of them if it is not a vanilla one. */
        private val types: List<StructureType>
            get() {
                val shown = Markers.mapDimension()
                if (shown != dimension || kinds.isEmpty()) {
                    if (shown != dimension) offset = 0
                    dimension = shown
                    kinds = StructureType.inGame.filter { it.dimension == shown }.ifEmpty { StructureType.inGame }
                    natural = 0
                }
                return kinds
            }

        /** [types] and [naturalWidth] as last worked out: asked for several times a frame. */
        private var kinds: List<StructureType> = emptyList()
        private var natural = 0
        /** What the lines last drawn need, an add-on's among them. */
        private var widest = 0

        /** The lines of the list: the kinds here, then those of add-ons. */
        private val rows: List<LegendRow>
            get() {
                val types = types
                val counts = foundCounts.of(StructureStore.inThisWorld)
                val found = types.map { type ->
                    val shown = Config.isShown(type)
                    LegendRow(type.plural, Icons.id(type), counts[type] ?: 0, shown, "${if (shown) "Hide" else "Show"} ${type.plural.lowercase()} on the map") {
                        Config.setShown(type, !shown)
                    }
                }
                return found + Addons.gather("An add-on's lines in the legend") { it.legendRows(types, dimension) }
            }

        /** The lines as last drawn: a click is on one of those. */
        private var drawn: List<LegendRow> = emptyList()

        /** How many lines there were when last drawn; before that, one for each kind. */
        private var lines = 0

        override fun itemCount() = maxOf(lines, types.size)

        private val settings = LegendSwitch("Set", { false }, { "Settings: icon sizes, how close counts as discovering, sharing" }) {
            Minecraft.getInstance().gui.setScreen(SettingsScreen.create(screen))
        }

        /** The switches at the right end of the header, left to right. */
        private val switches: List<LegendSwitch> = listOf(
            // Lit while every kind here is hidden.
            LegendSwitch("Hide", { types.none { Config.isShown(it) } }, { hideTip(types) }) { Config.toggleHide(types) },
            LegendSwitch("Box", Config::outlines, { "Box outlines for every structure: ${onOff(Config.outlines)}" }) {
                Config.outlines = !Config.outlines
                Config.save()
            },
            LegendSwitch("Near", Config::showUndiscovered, { "Structures seen nearby that you have not discovered yet, faded: ${onOff(Config.showUndiscovered)}" }) {
                Config.showUndiscovered = !Config.showUndiscovered
                Config.save()
            },
        ) + Addons.gather("An add-on's switches in the legend") { it.legendSwitches }.map(::guarded) + settings

        /** An add-on's [switch], an error in which is not one of the whole legend. */
        private fun guarded(switch: LegendSwitch) = LegendSwitch(switch.label,
            { HookErrors.ask(SWITCH, false, switch.on) }, { HookErrors.ask(SWITCH, switch.label, switch.tip) }) { HookErrors.step(SWITCH, switch.click) }

        private fun switchWidth(switch: LegendSwitch) = font().width(switch.label) + 4

        private fun switchesWidth() = switches.sumOf { switchWidth(it) + 2 }

        /** Where the switches begin, from the left. */
        private val switchesLeft get() = baseWidth - switchesWidth()

        /** Every switch with its left edge. */
        private inline fun eachSwitch(action: (LegendSwitch, Int) -> Unit) {
            var left = switchesLeft
            for (switch in switches) {
                action(switch, left)
                left += switchWidth(switch) + 2
            }
        }

        /** The switch at [lx] in the header. */
        private fun switchAt(lx: Double): LegendSwitch? {
            eachSwitch { switch, left -> if (lx >= left && lx < left + switchWidth(switch)) return switch }
            return null
        }

        /** Wide enough for the header and for every line, with its count. */
        override fun naturalWidth(): Int {
            val types = types
            if (natural > 0) return maxOf(natural, widest)
            val font = font()
            val header = 3 + font.width("- $TITLE") + 6 + switchesWidth()
            val lines = types.maxOfOrNull { 13 + font.width(it.plural) + 8 + font.width("9999") + 8 } ?: 0
            natural = maxOf(header, lines)
            return maxOf(natural, widest)
        }

        /** Where a line's label begins. */
        private fun labelLeft(row: LegendRow) = if (row.picture == null) 3 else 13

        private fun widthOf(row: LegendRow) = labelLeft(row) + font().width(row.label) + 8 + (row.count?.let { font().width(it.toString()) } ?: 0) + 8

        override fun afterLayout() {
            offset = offset.coerceIn(0, maxOf(0, itemCount() - shownRows))
        }

        fun scroll(amount: Double) {
            if (!open) return
            offset = (offset - Math.signum(amount).toInt()).coerceIn(0, maxOf(0, itemCount() - shownRows))
        }

        override fun drawLocal(graphics: GuiGraphicsExtractor, lx: Int, ly: Int, mouseX: Int, mouseY: Int, idle: Boolean, partialTick: Float) =
            HookErrors.guard(FEATURE) { draw(graphics, lx, ly, mouseX, mouseY, idle) }

        private fun draw(graphics: GuiGraphicsExtractor, lx: Int, ly: Int, mouseX: Int, mouseY: Int, idle: Boolean) {
            val font = font()

            // Header
            val inside = lx in 0 until baseWidth
            val overHeader = inside && ly in 0 until ROW
            val overSwitch = if (overHeader) switchAt(lx.toDouble()) else null
            if (overHeader && lx < switchesLeft - 1) graphics.fill(0, 0, switchesLeft - 1, ROW, HOVER)
            graphics.text(font, if (open) "- $TITLE" else "+ $TITLE", 3, 2, 0xFFFFFFFF.toInt(), false)
            eachSwitch { switch, left -> draw(graphics, switch, left, switch === overSwitch) }
            if (idle && overHeader) {
                val tip = overSwitch?.tip?.invoke() ?: "Click to fold the legend away or open it. Drag to move it, or under another panel to dock it there."
                tooltip(graphics, tip, mouseX, mouseY)
            }
            if (!open) return

            // One line per kind, scrolled.
            val rows = rows
            drawn = rows
            lines = rows.size
            widest = if (Addons.extensions.isEmpty()) 0 else rows.maxOfOrNull(::widthOf) ?: 0
            for (i in 0 until shownRows) {
                val row = rows.getOrNull(i + offset) ?: break
                val top = listTop + i * ROW
                val over = idle && inside && ly >= top && ly < top + ROW
                if (over && row.click != null) graphics.fill(0, top, baseWidth, top + ROW, HOVER)
                // The same picture as on the map, faded when that kind is hidden.
                val solid = if (row.faint) (if (row.shown) 0x90 else 0x40) else if (row.shown) 0xFF else 0x60
                row.picture?.let { graphics.blit(VersionCompat.GUI_TEXTURED, it, 2, top + 1, 0f, 0f, 9, 9, 16, 16, 16, 16, (solid shl 24) or 0xFFFFFF) }
                graphics.text(font, row.label, labelLeft(row), top + 2, if (row.shown) 0xFFFFFFFF.toInt() else OFF, false)
                val count = row.count?.toString() ?: ""
                graphics.text(font, count, baseWidth - 3 - DockPanel.BAR - 3 - font.width(count), top + 2, if (row.shown) 0xFFD0D0D0.toInt() else OFF, false)
                if (over) tooltip(graphics, row.tip, mouseX, mouseY)
            }
        }

        /** How many of each kind are saved, counted once per list rather than through all 25,000 for each line every frame. */
        private class Counts {
            private var from: List<Structure>? = null
            private var counts: Map<StructureType, Int> = emptyMap()

            fun of(list: List<Structure>): Map<StructureType, Int> {
                if (list !== from) {
                    counts = list.groupingBy { it.type }.eachCount()
                    from = list
                }
                return counts
            }
        }

        private val foundCounts = Counts()

        private fun hideTip(types: List<StructureType>): String {
            val remembered = types.count { it in Config.hiddenByHide }
            return when {
                types.any { Config.isShown(it) } -> "Hide every kind of structure showing here, and remember which, so clicking again brings back only those. Kinds you hid yourself stay hidden."
                remembered > 0 -> "Bring back the $remembered kind${if (remembered == 1) "" else "s"} Hide hid here, and no others."
                else -> "Show every kind of structure here."
            }
        }

        /**
         * A tooltip wrapped onto several lines, and never above the top of the screen: the game
         * puts tooltips a little above the mouse, which near the top edge ran them off screen.
         */
        private fun tooltip(graphics: GuiGraphicsExtractor, text: String, mouseX: Int, mouseY: Int) {
            DockPanel.tooltip(graphics, text, mouseX, mouseY, TOOLTIP_WIDTH)
        }

        private fun draw(graphics: GuiGraphicsExtractor, switch: LegendSwitch, left: Int, hovered: Boolean) {
            val on = switch.on()
            graphics.fill(left, 1, left + switchWidth(switch), ROW - 1, if (on) 0x60FFFFFF else if (hovered) 0x30FFFFFF else 0x20FFFFFF)
            graphics.text(font(), switch.label, left + 2, 2, if (on || switch === settings) 0xFFFFFFFF.toInt() else OFF, false)
        }

        override fun clickLocal(lx: Double, ly: Double): Click = HookErrors.guard(FEATURE, Click.DONE) { clicked(lx, ly) }

        private fun clicked(lx: Double, ly: Double): Click {
            if (ly < ROW) {
                // The title: a drag moves the legend, a click without one folds it (on release).
                val switch = switchAt(lx) ?: return Click.MOVE
                switch.click()
                return Click.DONE
            }
            val row = ((ly - listTop) / ROW).toInt()
            if (row in 0 until shownRows) drawn.getOrNull(row + offset)?.click?.let { HookErrors.step("Clicking a line of the legend", it) }
            return Click.DONE
        }

        private fun font() = Minecraft.getInstance().font

        private fun onOff(on: Boolean) = if (on) "on" else "off"
    }
}
