package com.skystormer.skysstructuremap

import com.google.gson.JsonObject
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.skystormer.skysstructuremap.gui.LegendRow
import com.skystormer.skysstructuremap.gui.LegendSwitch
import com.skystormer.skysstructuremap.gui.SettingsEntries
import com.skystormer.skysstructuremap.gui.SettingsTabs
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.resources.Identifier
import net.minecraft.world.level.chunk.LevelChunk

/**
 * A mod built on top of this one, adding to its maps, legend, settings and command. Named in its
 * `fabric.mod.json` as an entrypoint called [Addons.ENTRYPOINT], and asked for everything below at its
 * place in this mod's own work ([Addons.each]). An error in one is logged and costs only what it was asked for.
 *
 * It reaches inside this mod, so it is made for one version of it: a mod that only adds or reads
 * structures uses [api.StructureMapApi], which stays as it is.
 */
interface Extension {

    /** Once, as the game starts, when the settings have been read. */
    fun start() {}

    // ---- Settings, kept in this mod's own file ----

    /** Takes its settings from [json]. [newKinds]: the kinds of structure added since the file was written. */
    fun readSettings(json: JsonObject, newKinds: Set<StructureType>) {}

    /** Puts its settings in [json], which is empty: they go into the file together with this mod's own, which one of the same name does not replace. */
    fun writeSettings(json: JsonObject) {}

    // ---- The world you are in ----

    /** How the names of the files it keeps beside a world's structures go on after the world's key, as patterns of letters and hyphens. */
    val fileNames: List<String> get() = emptyList()

    /** A world was joined: the structures file is being opened. */
    fun worldOpened(minecraft: Minecraft) {}

    /** The world is being left, or the game closed: its files are saved and let go of. */
    fun worldClosing() {}

    fun tick(minecraft: Minecraft) {}

    fun chunkLoaded(level: ClientLevel, chunk: LevelChunk) {}

    /** The round border of [dimension] it knows of, where none is set by hand ([RoundBorders]). */
    fun roundBorder(dimension: String): RoundBorders.Border? = null

    // ---- The maps ----

    /**
     * Its own markers for [dimension], drawn under the structures found: [Marker]s with an
     * [ExtraMarker]. Asked every frame, so the same list as long as nothing changed.
     */
    fun markersIn(dimension: String): List<Marker> = emptyList()

    /** Adds anything else of its own to Xaero's world map, once that has started. */
    fun addToWorldMap() {}

    /** What it draws on the maps under the icons. */
    val layers: List<MapLayer> get() = emptyList()

    // ---- The legend, the settings screen, the command, sharing ----

    /** Switches in the legend's header, before "Set". */
    val legendSwitches: List<LegendSwitch> get() = emptyList()

    /** Lines of the legend after the kinds found; [types] are the kinds of the [dimension] it shows. */
    fun legendRows(types: List<StructureType>, dimension: String?): List<LegendRow> = emptyList()

    /** Its tabs on the settings screen made of [screen], between Finding and Sharing. */
    fun settingsTabs(screen: SettingsEntries): SettingsTabs? = null

    /** What it adds under `/skysstructuremap`. */
    fun command(): LiteralArgumentBuilder<FabricClientCommandSource>? = null

    /** What it shares in chat that is not a structure found. */
    val shares: List<ExtraShare> get() = emptyList()
}

/** Something an [Extension] puts on the maps that was neither found nor seen nearby. */
interface ExtraMarker {
    // Up to [name], asked once, as its [Marker] is made.
    val type: StructureType
    val dimension: String
    val box: Box
    val y: Int
    val name: String get() = type.displayName
    /** How solid its icon is drawn. */
    val alpha: Float
    /** Its icon, where that is not its kind's. */
    val picture: Identifier? get() = null
    /** What its tooltip says it is. */
    val about: String

    /** Whether its box is outlined on the world map; [all]: outlines are on for every structure. */
    fun isOutlined(all: Boolean): Boolean = false
}

/**
 * Something an [Extension] shares in chat that never becomes a structure on the map: its line ends in one
 * of [names] where a structure's has its kind, and its button makes a waypoint of [marker].
 */
class ExtraShare(
    val names: List<String>,
    /** Its letter in the code of the add button ([StructureShare.encode]). */
    val code: String,
    /** The kind whose colour and dimension it goes by. */
    val type: StructureType,
    /** Added to the button's tooltip. */
    val about: String,
    val marker: (StructureShare.Shared) -> Marker,
)
