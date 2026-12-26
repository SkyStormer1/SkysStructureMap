package com.skystormer.skysstructuremap

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Where add-ons plug in, inside this mod. Add-on mods call [api.StructureMapApi], never this: it
 * may change from one version to the next. With no add-on installed none of this does anything.
 */
object Addons {

    /** Says whether a saved structure is left off the maps for now (a friend's, while friends' are hidden). */
    fun interface StructureHider {
        fun hides(structure: Structure): Boolean
    }

    private val structureHiders = CopyOnWriteArrayList<StructureHider>()

    /** Raised whenever what add-ons hide may have changed, so what is drawn is worked out again. */
    val hidingVersion: Int get() = hidings.get()
    private val hidings = java.util.concurrent.atomic.AtomicInteger()

    fun addStructureHider(hider: StructureHider) {
        structureHiders += hider
        hidingChanged()
    }

    /** Whether [structure] is left off the maps by an add-on. Any thread. */
    fun hidden(structure: Structure): Boolean = structureHiders.isNotEmpty() && structureHiders.any { it.hides(structure) }

    /** Whether an add-on shares structures, so the settings show which kinds go. */
    @Volatile var sharing = false

    fun hidingChanged() {
        hidings.incrementAndGet()
    }
}
