package com.skystormer.skysstructuremap.gui

import net.minecraft.resources.Identifier

/** A switch in the legend's header, lit while [on]. */
class LegendSwitch(val label: String, val on: () -> Boolean, val tip: () -> String, val click: () -> Unit)

/** A line of the legend: a kind of structure with its [picture] and [count], or without them a heading. */
class LegendRow(
    val label: String,
    val picture: Identifier?,
    val count: Int?,
    /** Whether what it stands for is shown on the map: its line is faded when not. */
    val shown: Boolean,
    val tip: String,
    /** Fainter than the structures found, as its icons on the map are. */
    val faint: Boolean = false,
    val click: (() -> Unit)? = null,
)
