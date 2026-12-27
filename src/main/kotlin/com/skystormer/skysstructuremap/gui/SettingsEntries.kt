package com.skystormer.skysstructuremap.gui

import com.skystormer.skysstructuremap.whole
import me.shedaniel.clothconfig2.api.AbstractConfigListEntry
import me.shedaniel.clothconfig2.api.ConfigBuilder
import me.shedaniel.clothconfig2.api.Requirement
import me.shedaniel.clothconfig2.gui.entries.BooleanListEntry
import me.shedaniel.clothconfig2.gui.entries.IntegerSliderEntry
import me.shedaniel.clothconfig2.gui.entries.StringListEntry
import me.shedaniel.clothconfig2.impl.builders.AbstractFieldBuilder
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import java.util.Optional
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.reflect.KMutableProperty0

/**
 * The kinds of rows the settings screen ([SettingsScreen]) is made of, each a few lines there: a
 * switch, a slider, a text box, a button, a group. An entry takes its name and its tooltip, then
 * what it shows, its default (for its Reset button) and what Save does with a value that was changed.
 */
abstract class SettingsEntries private constructor(protected val config: ConfigBuilder) {

    /** A settings screen of its own. */
    constructor(parent: Screen?, title: String) : this(ConfigBuilder.create().setParentScreen(parent).setTitle(Component.literal(title)))

    /** For an add-on's tabs on the same screen as [others]. */
    constructor(others: SettingsEntries) : this(others.config)


    protected val minecraft: Minecraft = Minecraft.getInstance()
    protected val entries = config.entryBuilder()

    // ---- Tabs and groups ----

    /** The entries of a tab or a group: `+entry` puts one at the end, and gives it back to be used by others. */
    protected class Rows {
        val all = ArrayList<AbstractConfigListEntry<*>>()
        operator fun <E : AbstractConfigListEntry<*>> E.unaryPlus(): E = also { all += it }
    }

    /** A line that explains, inside a tab or a group. */
    protected fun hint(text: String): StatusEntry = StatusEntry({ text }, StatusEntry.HINT)

    /** A tab, after those made before it. */
    protected fun tab(name: String, rows: Rows.() -> Unit) {
        val tab = config.getOrCreateCategory(Component.literal(name))
        Rows().apply(rows).all.forEach(tab::addEntry)
    }

    /** Entries in a group that folds away, open to start with when [expanded]. */
    protected fun group(name: String, expanded: Boolean = true, rows: Rows.() -> Unit): AbstractConfigListEntry<*> =
        GroupEntry(Component.literal(name), Rows().apply(rows).all, expanded)

    // ---- Entries ----

    /** For an entry's `needs`: it is greyed out unless [switch] is on. */
    protected fun on(switch: BooleanListEntry): Requirement = Requirement.isTrue(switch)

    /**
     * Finishes an entry that shows [shown]: its tooltip, what it [needs], what is wrong with a value
     * ([wrong], which holds Save back) and what [save] does with it. Saved only if it was changed
     * here, so a setting changed elsewhere meanwhile is not put back.
     */
    protected fun <T : Any, E : AbstractConfigListEntry<*>, B : AbstractFieldBuilder<T, E, B>> B.finish(
        shown: T, tip: String, needs: Requirement? = null, wrong: ((T) -> String?)? = null, save: (T) -> Unit,
    ): E {
        setTooltip(*lines(tip))
        setSaveConsumer { if (it != shown) save(it) }
        if (needs != null) setRequirement(needs)
        if (wrong != null) setErrorSupplier { value -> Optional.ofNullable(wrong(value)?.let { Component.literal(it) }) }
        return build()
    }

    /** An on/off switch. */
    protected fun toggle(name: String, tip: String, shown: Boolean, default: Boolean, needs: Requirement? = null, save: (Boolean) -> Unit): BooleanListEntry =
        entries.startBooleanToggle(Component.literal(name), shown).setDefaultValue(default).finish(shown, tip, needs, save = save)

    /** An on/off switch for [setting]. */
    protected fun toggle(name: String, tip: String, setting: KMutableProperty0<Boolean>, default: Boolean, needs: Requirement? = null): BooleanListEntry =
        toggle(name, tip, setting.get(), default, needs) { setting.set(it) }

    /** A slider from [min] to [max], each place shown by [text]. */
    protected fun slider(
        name: String, tip: String, shown: Int, min: Int, max: Int, default: Int, needs: Requirement? = null,
        wrong: ((Int) -> String?)? = null, text: (Int) -> String, save: (Int) -> Unit,
    ): IntegerSliderEntry {
        val at = shown.coerceIn(min, max)
        return entries.startIntSlider(Component.literal(name), at, min, max)
            .setDefaultValue(default)
            .setTextGetter { Component.literal(text(it)) }
            .finish(at, tip, needs, wrong, save)
    }

    /** A size or a share for [setting], in percent from [min] to [max]. */
    protected fun percent(
        name: String, tip: String, setting: KMutableProperty0<Float>, min: Float, max: Float, default: Float, needs: Requirement? = null,
        text: (Int) -> String = { "$it%" },
    ): IntegerSliderEntry =
        slider(name, tip, hundredths(setting.get()), hundredths(min), hundredths(max), hundredths(default), needs, text = text) { setting.set(it / 100f) }

    /** One of [steps] as a slider, at the one nearest to [shown]; each step shown by [text]. */
    protected fun steps(
        name: String, tip: String, steps: List<Int>, shown: Int, default: Int, needs: Requirement? = null, text: (Int) -> String, save: (Int) -> Unit,
    ): IntegerSliderEntry =
        slider(name, tip, nearest(steps, shown), 0, steps.lastIndex, nearest(steps, default), needs, text = { text(steps[it]) }) { save(steps[it]) }

    /** A text box. */
    protected fun box(name: String, tip: String, shown: String, default: String, wrong: ((String) -> String?)? = null, save: (String) -> Unit): StringListEntry =
        entries.startStrField(Component.literal(name), shown).setDefaultValue(default).finish(shown, tip, wrong = wrong, save = save)

    /** A row called [name] with one button; see [RowButton]. */
    protected fun button(name: String, text: String, tip: String, active: () -> Boolean = { true }, press: () -> Unit) =
        ButtonsEntry(Component.literal(name), RowButton({ text }, { tip }, active, press))

    // ---- Tooltips ----

    /** [text] cut into lines a tooltip's width, which Cloth Config would otherwise stretch across the screen. */
    protected fun lines(text: String): Array<Component> =
        minecraft.font.splitter.splitLines(text, TIP_WIDTH, Style.EMPTY).map { Component.literal(it.whole) }.toTypedArray()

    companion object {
        private const val TIP_WIDTH = 220

        private fun hundredths(share: Float): Int = (share * 100).roundToInt()

        /** The place in [steps] of the one nearest to [value]. */
        fun nearest(steps: List<Int>, value: Int): Int = steps.indices.minBy { abs(steps[it].toLong() - value) }
    }
}

/** The tabs an [com.skystormer.skysstructuremap.Extension] adds to the settings screen, made for one screen. */
interface SettingsTabs {
    fun add()

    /** Save was pressed, and each entry has saved its own. */
    fun save() {}
}
