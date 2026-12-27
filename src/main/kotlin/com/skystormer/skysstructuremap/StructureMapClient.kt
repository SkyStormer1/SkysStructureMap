package com.skystormer.skysstructuremap

import com.skystormer.skysstructuremap.gui.Legend
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents

object StructureMapClient : ClientModInitializer {

    private var markersAdded = false
    private var minimapMarkersAdded = false
    private var hookChecked = false

    /** Shows or hides the spawn boxes in the world. Unbound until you pick a key in Controls. */
    private val spawnBoxesKey = KeyMapping(
        "key.skysstructuremap.spawn_boxes",
        InputConstants.Type.KEYBOARD,
        InputConstants.UNKNOWN.value,
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("skysstructuremap", "structures")),
    )

    override fun onInitializeClient() {
        Addons.load()
        Config.load()
        Addons.each("Starting an add-on") { it.start() }
        KeyMappingHelper.registerKeyMapping(spawnBoxesKey)
        watchWorlds()
        watchChat()
        ClientChunkEvents.CHUNK_LOAD.register { level, chunk ->
            ChunkScanner.scan(level, chunk)
            BobbyCoverage.chunkLoaded(dimensionId(level), chunk.pos.x, chunk.pos.z)
            Addons.each("An add-on's look at a chunk") { it.chunkLoaded(level, chunk) }
        }
        addLegendToTheMap()
        // Once every mod has added its blocks, and before you can join a world.
        ClientLifecycleEvents.CLIENT_STARTED.register { Tracker.warmUp() }
        // Closing the game straight from a world: what was found last is written first.
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            closeFiles()
            HookErrors.step("Saving what is left") { StructureStore.stop() }
            Saves.flush()
        }
        ClientTickEvents.END_CLIENT_TICK.register { client -> tick(client) }
    }

    /** Opens the file of discovered structures for the world you join, and lets go of it after. */
    private fun watchWorlds() {
        ClientPlayConnectionEvents.JOIN.register { _, _, client ->
            client.execute {
                // A server that sends you to another of its worlds can join you again without a
                // disconnect: what belongs to the one before is let go of first.
                if (StructureStore.isOpen || StructureStore.loading) {
                    GhastPilot.clear()
                    leave()
                }
                StructureStore.open(client)
                RoundBorders.open(client)
                Addons.each("Opening an add-on's files") { it.worldOpened(client) }
                GhastPilot.joined()
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, client ->
            client.execute {
                GhastPilot.disconnected()
                leave()
            }
        }
    }

    /** Saves and lets go of everything kept for the world you were in, what was found first: whatever else fails, that is kept. */
    private fun leave() {
        HookErrors.step("Stopping the Bobby scan") { BobbyScan.stop(quietly = true) }
        closeFiles()
        HookErrors.step("Leaving the world") {
            RoundBorders.close()
            BobbyCoverage.clear()
            StructureShare.clear()
        }
        HookErrors.step("Letting go of what was seen") { Tracker.clear() }
        Worlds.leave()
        HookErrors.clear()
        // Whatever was being saved is written before the game can close.
        Saves.flush()
    }

    /** Closes each file kept for a world, what was found first; one that fails does not keep the rest from being saved. */
    private fun closeFiles() {
        HookErrors.step("Closing the structures file") { StructureStore.close() }
        Addons.each("Closing an add-on's files") { it.worldClosing() }
    }

    /** Keeps to the world the map mod is on. Another one picked while you stand there: all in sight is looked at anew, for that one. */
    private fun followWorld(client: Minecraft) {
        if (!Worlds.tick(client)) return
        val level = client.level ?: return
        val player = client.player ?: return
        Log.info("This is another world of the server now ({}); looking at what is in sight again", Worlds.of(dimensionId(level)) ?: "the main one")
        BobbyScan.stop(quietly = true)
        GhastPilot.worldChanged()
        ChunkScanner.lookAgain(level, player.blockPosition())
    }

    /** A structure shared in chat becomes a message with an add button; everything else is untouched. */
    private fun watchChat() {
        ClientReceiveMessageEvents.ALLOW_CHAT.register { message, _, _, _, _ -> StructureShare.onChat(message.string) }
        ClientReceiveMessageEvents.ALLOW_GAME.register { message, _ -> StructureShare.onChat(message.string) }
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(
                ClientCommands.literal(StructureShare.COMMAND)
                    // Named first: a word that is one of these is never read as a structure code.
                    .then(ClientCommands.literal("bobby")
                        .executes {
                            BobbyScan.start()
                            1
                        }
                        .then(ClientCommands.literal("stop").executes {
                            BobbyScan.stop()
                            1
                        })
                        .then(ClientCommands.literal("newest").executes {
                            BobbyScan.start(newest = true)
                            1
                        })
                        .apply {
                            // Only with Bobby installed: it shows Bobby's saved chunks as you play.
                            if (BobbyCoverage.available) then(ClientCommands.literal("overlay").executes {
                                BobbyCoverage.toggle()
                                1
                            })
                        })
                    .apply {
                        // Only with Bobby installed: it flies to what Bobby has not saved.
                        if (BobbyCoverage.available) then(ClientCommands.literal("ghast")
                            .executes { Menus.tell(GhastPilot.start()); 1 }
                            .then(ClientCommands.literal("plan").executes { Menus.tell(GhastPilot.plan()); 1 })
                            .then(ClientCommands.literal("clear").executes { GhastPilot.clear(); Menus.tell("Ghast route taken off the map"); 1 })
                            .then(ClientCommands.literal("stop").executes { GhastPilot.stopAll(); 1 })
                            .then(ClientCommands.literal("border")
                                .executes { context -> Menus.tell(RoundBorders.describe(dimensionId(context.source.level))); 1 }
                                .then(ClientCommands.literal("off").executes { context -> Menus.tell(RoundBorders.clear(dimensionId(context.source.level))); 1 })
                                .then(ClientCommands.argument("radius", IntegerArgumentType.integer(16, 1_000_000))
                                    // Round the middle of the game's own border, unless told where.
                                    .executes { context ->
                                        val level = context.source.level
                                        val radius = IntegerArgumentType.getInteger(context, "radius").toDouble()
                                        Menus.tell(RoundBorders.set(dimensionId(level), level.worldBorder.centerX, level.worldBorder.centerZ, radius))
                                        1
                                    }
                                    .then(ClientCommands.argument("x", IntegerArgumentType.integer()).then(ClientCommands.argument("z", IntegerArgumentType.integer())
                                        .executes { context ->
                                            val radius = IntegerArgumentType.getInteger(context, "radius").toDouble()
                                            val x = IntegerArgumentType.getInteger(context, "x").toDouble()
                                            val z = IntegerArgumentType.getInteger(context, "z").toDouble()
                                            Menus.tell(RoundBorders.set(dimensionId(context.source.level), x, z, radius))
                                            1
                                        })))))
                    }
                    .apply { Addons.each("Adding an add-on's command") { extension -> extension.command()?.let { then(it) } } }
                    .then(ClientCommands.literal("paste").executes {
                        StructureShare.paste()
                        1
                    })
                    .then(ClientCommands.argument("code", StringArgumentType.word()).executes { context ->
                        StructureShare.accept(StringArgumentType.getString(context, "code"))
                        1
                    })
            )
        }
    }

    private fun addLegendToTheMap() {
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen.javaClass.name == "xaero.map.gui.GuiMap") {
                try {
                    Legend.addTo(screen)
                    BobbyCoverage.addTo(screen)
                } catch (e: Throwable) {
                    Log.error("Could not add the legend to Xaero's world map", e)
                }
            }
        }
    }

    private fun tick(client: Minecraft) {
        // Each by itself, its error logged once: one that fails every tick filled the log, or ended the game.
        HookErrors.step("Adding to Xaero's maps") { addToXaero() }
        // Whether or not it is known which world this is: an add-on's go in before that too.
        HookErrors.step("Saving the structures") { StructureStore.saveIfChanged() }
        HookErrors.step("Sending shared structures") { StructureShare.tick() }
        SpawnBoxes.tick(client)
        HookErrors.step("Reading Bobby's saved chunks") { BobbyCoverage.tick(client) }
        HookErrors.step("Saving what the Bobby scan found") { BobbyScan.tick() }
        try {
            GhastPilot.tick(client)
        } catch (e: Throwable) {
            GhastPilot.stop("The ghast autopilot failed and let go; see the log")
            HookErrors.log("Ghast autopilot failed", e)
        }
        Addons.each("An add-on's work") { it.tick(client) }
        while (spawnBoxesKey.consumeClick()) {
            Config.spawnBoxesInWorld = !Config.spawnBoxesInWorld
            Config.save()
            Menus.say(if (Config.spawnBoxesInWorld) "Spawn boxes shown in the world" else "Spawn boxes hidden in the world")
        }
        HookErrors.step("Structure tracking") {
            followWorld(client)
            Tracker.tick(client)
        }
    }

    /**
     * Xaero's map and minimap are only there to be added to once they have started, so this tries
     * each tick until it takes. A failure is logged once and never tried again.
     */
    private fun addToXaero() {
        if (!hookChecked) {
            hookChecked = true
            val hooked = try {
                Class.forName("xaero.map.gui.GuiMap").declaredMethods.any { it.name.contains("drawOutlines") }
            } catch (e: Throwable) {
                false
            }
            if (hooked) Log.info("Xaero hook installed") else Log.warn("This version of Xaero's World Map is not supported; outlines will not be drawn")
        }
        if (!markersAdded) {
            markersAdded = try {
                Markers.register().also {
                    if (!it) return@also
                    Log.info("Markers added to Xaero's world map")
                    Addons.each("Adding an add-on's to Xaero's world map") { extension -> extension.addToWorldMap() }
                }
            } catch (e: Throwable) {
                Log.error("Could not add structure markers to Xaero's world map", e)
                true
            }
        }
        if (!minimapMarkersAdded) {
            minimapMarkersAdded = if (!MapMods.xaeroMinimap) true else try {
                MinimapMarkers.register().also { if (it) Log.info("Markers added to Xaero's minimap") }
            } catch (e: Throwable) {
                Log.error("Could not add structure markers to Xaero's minimap", e)
                true
            }
        }
    }
}
