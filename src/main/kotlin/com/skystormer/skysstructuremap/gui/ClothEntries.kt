package com.skystormer.skysstructuremap.gui

import me.shedaniel.clothconfig2.api.AbstractConfigEntry
import me.shedaniel.clothconfig2.api.AbstractConfigListEntry
import me.shedaniel.clothconfig2.gui.entries.SubCategoryListEntry
import me.shedaniel.clothconfig2.gui.entries.TooltipListEntry
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
//? if >=26.4 {
/*import net.minecraft.client.gui.narration.NarrationTrigger
*///?}
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import java.util.Optional

/**
 * One button of a [ButtonsEntry]. Whether it can be pressed is read every frame, and what it says and
 * its tooltip a few times a second ([Cached]), so a Start turns into Stop while what it started runs.
 */
class RowButton(
    val text: () -> String,
    val tip: () -> String? = { null },
    val active: () -> Boolean = { true },
    val press: () -> Unit,
)

/**
 * A row for what Cloth Config has no entry for: things that happen at once rather than on Save
 * (looking again around you, a scan of Bobby's cache) and the screens opened from the settings. It is named
 * like any other row, with its button where the other rows have their switches, so it lines up
 * with them and the search finds it. [label] is read every frame, so it can count something.
 */
class ButtonsEntry(private val label: () -> Component, private val buttons: List<RowButton>) : TooltipListEntry<Any>(Component.empty(), null) {

    constructor(label: Component, vararg buttons: RowButton) : this({ label }, buttons.toList())

    private val widgets: List<Button> = buttons.map { row -> Button.builder(Component.empty()) { row.press() }.bounds(0, 0, SettingsColumn.FULL, ROW).build() }

    private val said = buttons.map { row -> Cached { row.text() } }
    private val tipSaid = buttons.map { row -> Cached { row.tip() ?: "" } }

    /** The tooltip each button has, so it is only made again when it changes. */
    private val tips = arrayOfNulls<String>(buttons.size)

    override fun getFieldName(): Component = label()

    /** Nothing here is saved, so the name is never shown as changed. */
    override fun isEdited(): Boolean = false

    override fun getValue(): Any = Unit

    override fun getDefaultValue(): Optional<Any> = Optional.empty()

    //? if >=26.4 {
    /*// Cloth Config 26.4 leaves the mouse and partial tick to the graphics, as Minecraft does.
    override fun extractRenderState(
        graphics: GuiGraphicsExtractor, index: Int, y: Int, x: Int, entryWidth: Int, entryHeight: Int, isHovered: Boolean,
    ) {
        super.extractRenderState(graphics, index, y, x, entryWidth, entryHeight, isHovered)
    *///?} else {
    override fun extractRenderState(
        graphics: GuiGraphicsExtractor, index: Int, y: Int, x: Int, entryWidth: Int, entryHeight: Int,
        mouseX: Int, mouseY: Int, isHovered: Boolean, delta: Float,
    ) {
        super.extractRenderState(graphics, index, y, x, entryWidth, entryHeight, mouseX, mouseY, isHovered, delta)
    //?}
        val minecraft = Minecraft.getInstance()
        val font = minecraft.font
        val name = displayedFieldName
        val texts = said.map { it.get() }
        // Where Cloth Config puts a switch and its Reset button; narrower on a small screen, down to what
        // the buttons need, rather than over a long name. Mirrored for a right-to-left language.
        val needs = texts.sumOf { font.width(it) + PAD } + GAP * (widgets.size - 1)
        val column = SettingsColumn.fit(font.width(name), entryWidth, needs)
        val left = if (font.isBidirectional) {
            graphics.text(font, name, minecraft.window.guiScaledWidth - x - font.width(name), y + 6, preferredTextColor)
            x
        } else {
            graphics.text(font, name, x, y + 6, preferredTextColor)
            x + entryWidth - column
        }
        val each = (column - GAP * (widgets.size - 1)) / widgets.size
        widgets.forEachIndexed { i, widget ->
            val row = buttons[i]
            widget.message = Component.literal(texts[i])
            widget.active = isEditable && row.active()
            val tip = tipSaid[i].get().ifEmpty { null }
            if (tip != tips[i]) {
                tips[i] = tip
                widget.setTooltip(tip?.let { Tooltip.create(Component.literal(it)) })
            }
            widget.x = left + i * (each + GAP)
            widget.y = y
            widget.width = if (i < widgets.size - 1) each else column - (each + GAP) * i
            //? if >=26.4 {
            /*widget.extractRenderState(graphics)
            *///?} else {
            widget.extractRenderState(graphics, mouseX, mouseY, delta)
            //?}
        }
    }

    override fun children(): List<GuiEventListener> = widgets

    override fun narratables(): List<NarratableEntry> = widgets

    //? if >=26.4 {
    /*// 26.4 asks every entry this; Cloth Config's own rows still leave it unanswered.
    override fun narrationPriority(trigger: NarrationTrigger): NarratableEntry.NarrationPriority =
        widgets.maxOfOrNull { it.narrationPriority(trigger) } ?: NarratableEntry.NarrationPriority.NONE
    *///?}

    private companion object {
        const val ROW = 20
        const val GAP = 2
        const val PAD = 8
    }
}

/**
 * How much of a row on the settings screen goes to its switch, slider, box or buttons (and the
 * Reset button beside them): the 150 pixels Cloth Config always gives, narrowed on a small screen
 * so the row's name is not covered, down to what they need. Cloth Config's own rows are narrowed
 * by ClothColumnMixin, only on this mod's screen.
 */
object SettingsColumn {
    const val FULL = 150

    /** Enough for a Reset button and a switch or slider beside it (including longer German Reset labels). */
    private const val LEAST = 120
    private const val PAD = 8

    /** The column for one of Cloth Config's rows [entryWidth] wide; the full 150 on any other mod's screen. */
    @JvmStatic
    fun of(entry: AbstractConfigEntry<*>, entryWidth: Int): Int =
        if (SettingsScreen.isShown()) fit(Minecraft.getInstance().font.width(entry.displayedFieldName), entryWidth, LEAST) else FULL

    /** The column on a row [entryWidth] wide whose name is [name] wide, at least [least] (never past the full 150). */
    fun fit(name: Int, entryWidth: Int, least: Int): Int = (entryWidth - name - PAD).coerceIn(minOf(least, FULL), FULL)
}

/** Keeps what [read] says for [ttlNs], so what is asked again and again in a frame is not worked out each time. */
internal class Cached<T>(
    private val ttlNs: Long = REFRESH_NS,
    private val clock: () -> Long = System::nanoTime,
    private val read: () -> T,
) {
    private var kept: Pair<T, Long>? = null

    fun get(): T {
        val now = clock()
        kept?.let { (value, at) -> if (now - at < ttlNs) return value }
        return read().also { kept = it to now }
    }

    companion object {
        const val REFRESH_NS = 50_000_000L
    }
}

/**
 * A few lines of how something is going (a scan, what looking again found),
 * refreshed periodically so they change while the screen is open without re-running on every layout
 * or height query; or a note that never changes.
 */
class StatusEntry(private val text: () -> String, private val colour: Int = STATUS) : TooltipListEntry<Any>(Component.empty(), null) {

    private val cached = Cached { text() }
    private var shown: String? = null
    private var shownWidth = -1
    private var lines: List<FormattedCharSequence> = emptyList()

    override fun getValue(): Any = Unit

    override fun getDefaultValue(): Optional<Any> = Optional.empty()

    //? if >=26.4 {
    /*// Cloth Config 26.4 leaves the mouse and partial tick to the graphics, as Minecraft does.
    override fun extractRenderState(
        graphics: GuiGraphicsExtractor, index: Int, y: Int, x: Int, entryWidth: Int, entryHeight: Int, isHovered: Boolean,
    ) {
        super.extractRenderState(graphics, index, y, x, entryWidth, entryHeight, isHovered)
    *///?} else {
    override fun extractRenderState(
        graphics: GuiGraphicsExtractor, index: Int, y: Int, x: Int, entryWidth: Int, entryHeight: Int,
        mouseX: Int, mouseY: Int, isHovered: Boolean, delta: Float,
    ) {
        super.extractRenderState(graphics, index, y, x, entryWidth, entryHeight, mouseX, mouseY, isHovered, delta)
    //?}
        val font = Minecraft.getInstance().font
        val now = cached.get()
        if (now != shown || entryWidth != shownWidth) {
            shown = now
            shownWidth = entryWidth
            lines = if (now.isEmpty()) emptyList() else font.split(Component.literal(now), entryWidth)
        }
        lines.forEachIndexed { i, line -> graphics.text(font, line, x, y + PAD + i * LINE, if (isEnabled) colour else DISABLED) }
    }

    /** No room while it says nothing; a line as soon as it says something, until it is drawn and its lines counted. */
    override fun getItemHeight(): Int {
        val now = cached.get()
        return if (now.isEmpty()) 0 else PAD * 2 + (if (now == shown) maxOf(1, lines.size) else 1) * LINE
    }

    override fun children(): List<GuiEventListener> = emptyList()

    override fun narratables(): List<NarratableEntry> = emptyList()

    //? if >=26.4 {
    /*// 26.4 asks every entry this; Cloth Config's own rows still leave it unanswered.
    override fun narrationPriority(trigger: NarrationTrigger): NarratableEntry.NarrationPriority =
        NarratableEntry.NarrationPriority.NONE
    *///?}

    companion object {
        const val STATUS = 0xFFC8C8C8.toInt()
        const val HINT = 0xFF9EC5FE.toInt()
        private const val DISABLED = 0xFF707070.toInt()
        private const val LINE = 12
        private const val PAD = 3
    }
}

/**
 * A group that folds away. Cloth Config's own takes the typing away from a text box in it that is
 * clicked a second time, or after its Reset: it lets go of the row it holds and takes hold of it
 * again, and the row does not hand that on to its box.
 */
class GroupEntry(name: Component, rows: List<AbstractConfigListEntry<*>>, expanded: Boolean) :
    SubCategoryListEntry(name, rows, expanded) {

    override fun setFocused(listener: GuiEventListener?) {
        if (listener == null || listener !== focused || !listener.isFocused) super.setFocused(listener)
    }
}
