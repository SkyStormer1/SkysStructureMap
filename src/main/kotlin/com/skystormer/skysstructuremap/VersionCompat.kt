package com.skystormer.skysstructuremap

import com.mojang.blaze3d.platform.InputConstants
//? if >=26.3 {
import com.mojang.renderpearl.api.textures.GpuTextureView
//?} else {
/*import com.mojang.blaze3d.textures.GpuTextureView
*///?}
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.HolderLookup
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.chat.FormattedText
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.biome.BiomeManager
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.level.material.Fluids
//? if >=26.4 {
/*import net.minecraft.client.gui.GuiPipeline
*///?} else {
import net.minecraft.client.renderer.RenderPipelines
//?}

/**
 * Small things that are spelt differently from one Minecraft version to the next, kept in one place
 * so the code that uses them reads the same on every version.
 */
object VersionCompat {

    /** The GUI's pipeline for a plain textured quad. */
    //? if >=26.4 {
    /*val GUI_TEXTURED: GuiPipeline get() = GuiPipeline.TEXTURED
    *///?} else {
    val GUI_TEXTURED get() = RenderPipelines.GUI_TEXTURED
    //?}

    /** A key of the keyboard, not a mouse button. */
    //? if >=26.3 {
    val KEYBOARD = InputConstants.Type.KEYBOARD
    //?} else {
    /*val KEYBOARD = InputConstants.Type.KEYSYM
    *///?}

    fun textureView(id: Identifier): GpuTextureView? =
        //? if >=26.4 {
        /*Minecraft.getInstance().textureManager.getTexture(id).textureView()
        *///?} else {
        Minecraft.getInstance().textureManager.getTexture(id).textureView
        //?}

    /** The game's own rules for generating a world, without any world. */
    fun worldRules(): HolderLookup.Provider =
        //? if >=26.3 {
        VanillaRegistries.createWorldLookup()
        //?} else {
        /*VanillaRegistries.createLookup()
        *///?}

    /** What marks an abandoned camp's tent, and where the game starts camps: they came with 26.3. */
    //? if >=26.3 {
    const val HAS_CAMPS = true
    val CAMP_BLOCKS: Set<Block> get() = setOf(Blocks.WOOL_STAIRS.white(), Blocks.STRAW_BED)
    val CAMP_STARTS: ResourceKey<StructureSet>? get() = BuiltinStructureSets.ABANDONED_CAMP
    //?} else {
    /*const val HAS_CAMPS = false
    val CAMP_BLOCKS: Set<Block> get() = emptySet()
    val CAMP_STARTS: ResourceKey<StructureSet>? get() = null
    *///?}

    /** What Bobby calls its folder of the world you are in. */
    //? if >=26.4 {
    /*// The server sends no number of the world's any more, so Bobby keeps one folder.
    fun bobbyWorld(@Suppress("UNUSED_PARAMETER") level: ClientLevel): String = "0"
    *///?} else {
    // The number the game gives clients for mixing biomes: its one number field.
    fun bobbyWorld(level: ClientLevel): String {
        val field = BiomeManager::class.java.declaredFields.single { it.type == java.lang.Long.TYPE && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        field.isAccessible = true
        return field.getLong(level.biomeManager).toString()
    }
    //?}
}

/** Whether each block has a biome of its own, rather than each 4×4×4 of them: since 26.4. */
//? if >=26.4 {
/*const val BIOME_PER_BLOCK = true
*///?} else {
const val BIOME_PER_BLOCK = false
//?}

/** The biome at block [x], [y], [z] of a section (0 to 15 each), as its id without `minecraft:`; null for one without a name. */
fun LevelChunkSection.biomeAt(x: Int, y: Int, z: Int): String? =
    //? if >=26.4 {
    /*getBiome(x, y, z).unwrapKey().map { it.identifier().path }.orElse(null)
    *///?} else {
    getNoiseBiome(x shr 2, y shr 2, z shr 2).unwrapKey().map { it.identifier().path }.orElse(null)
    //?}

/** Whether any block of a section may be in a biome that is [wanted]. */
fun LevelChunkSection.mayHoldBiome(wanted: (String) -> Boolean): Boolean =
    //? if >=26.4 {
    /*// A biome for each block since 26.4: asked of the few there are, not of 4096 blocks.
    biomes.maybeHas { biome -> wanted(biome.unwrapKey().map { it.identifier().path }.orElse("")) }
    *///?} else {
    (0 until 16 step 4).any { x -> (0 until 16 step 4).any { y -> (0 until 16 step 4).any { z -> wanted(biomeAt(x, y, z) ?: "") } } }
    //?}

val FluidState.isWater: Boolean
    //? if >=26.4 {
    /*get() = `is`(Fluids.WATER)
    *///?} else {
    get() = type.isSame(Fluids.WATER)
    //?}

/** All of its text, however long. */
val FormattedText.whole: String
    //? if >=26.4 {
    /*get() = getString(Int.MAX_VALUE)
    *///?} else {
    get() = string
    //?}

/** Whether a widget is drawn and takes the mouse: a public field before 26.4. */
val AbstractWidget.isShown: Boolean
    //? if >=26.4 {
    /*get() = isVisible
    *///?} else {
    get() = visible
    //?}
