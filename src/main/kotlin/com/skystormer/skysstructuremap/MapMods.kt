package com.skystormer.skysstructuremap

import net.fabricmc.loader.api.FabricLoader

/** Which map mods are here. */
object MapMods {

    /** Xaero's Minimap, or its Fair-Play edition, which goes by another name and is the same inside. */
    val xaeroMinimap: Boolean by lazy { FabricLoader.getInstance().let { it.isModLoaded("xaerominimap") || it.isModLoaded("xaerominimapfair") } }
}
