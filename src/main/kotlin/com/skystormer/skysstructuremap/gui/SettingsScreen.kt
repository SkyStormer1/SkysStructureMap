package com.skystormer.skysstructuremap.gui

import com.skystormer.skysstructuremap.Addons
import com.skystormer.skysstructuremap.BobbyCoverage
import com.skystormer.skysstructuremap.BobbyScan
import com.skystormer.skysstructuremap.ChunkScanner
import com.skystormer.skysstructuremap.Config
import com.skystormer.skysstructuremap.HookErrors
import com.skystormer.skysstructuremap.StructureStore
import com.skystormer.skysstructuremap.StructureType
import com.skystormer.skysstructuremap.dimensionId
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.lang.ref.WeakReference

/**
 * The settings screen: what is in `config/skysstructuremap.json` and not on the legend, built with
 * Cloth Config. **Map**: what the maps show, and how big. **Finding**: how close counts
 * as discovering a structure, and Bobby's saved chunks. **Sharing**: private shares, and with an
 * add-on that shares structures which kinds go to friends and come from them. An add-on's own tabs go before that one.
 *
 * A change waits for **Save**, and a box with something wrong in it turns red and holds Save back
 * until it is fixed. The buttons act at once. Opened from the legend's "Set" switch, or Mod Menu's cog.
 */
object SettingsScreen {

    fun create(parent: Screen?): Screen = Builder(parent).build().also { shown = WeakReference(it) }

    /** The screen made last, to tell it from other mods' Cloth Config screens. */
    private var shown = WeakReference<Screen>(null)

    /** Whether this mod's settings screen is the one up. */
    @JvmStatic
    fun isShown(): Boolean = Minecraft.getInstance().gui.screen().let { it != null && it === shown.get() }

    /** What is wrong with [text] as the command of a private share, or null when it will do. */
    internal fun wrongCommand(text: String): String? = when {
        plainCommand(text).isEmpty() -> "Type a command, like tell"
        plainCommand(text).any(Char::isWhitespace) -> "One word only, like tell"
        plainCommand(text).length > MAX_COMMAND -> "At most $MAX_COMMAND letters"
        else -> null
    }

    internal fun plainCommand(text: String): String = text.trim().removePrefix("/")

    /** The places of the discovery slider: from only inside a structure to the server's whole [range], [Config.DISCOVER_ALL] last. */
    internal fun distances(range: Int): List<Int> = (0 until range step DISTANCE_STEP).toList() + Config.DISCOVER_ALL

    /** Where [distance] is among [distances]; one past the range is the whole range, which the server may have made smaller. */
    internal fun placeOf(distance: Int, distances: List<Int>): Int =
        if (distance == Config.DISCOVER_ALL || distance >= (distances.size - 1) * DISTANCE_STEP) distances.lastIndex
        else SettingsEntries.nearest(distances.dropLast(1), distance)

    private const val DISTANCE_STEP = 4
    private const val MAX_COMMAND = 24

    private class Builder(parent: Screen?) : SettingsEntries(parent, "Sky's Structure Map") {

        fun build(): Screen {
            mapTab()
            findingTab()
            val added = ArrayList<SettingsTabs>()
            Addons.each("Adding an add-on's settings") { extension -> extension.settingsTabs(this)?.let { it.add(); added += it } }
            sharingTab()
            config.setSavingRunnable {
                for (tabs in added) HookErrors.step("Saving an add-on's settings") { tabs.save() }
                Config.save()
            }
            return config.build()
        }

        // ---- Map ----

        private fun mapTab() = tab("Map") {
            val show = +toggle("Show structures",
                "Everything this mod draws, in one switch: icons, outlines and spawn boxes. Your discoveries are kept either way.",
                Config::show, true)
            +toggle("Hide completed",
                "Leaves the structures you have marked as completed off the maps, so only the ones left show.",
                Config::hideCompleted, false, on(show))
            +group("Icon size") {
                +percent("World map icons", "How big the structure icons are on Xaero's World Map.",
                    Config::iconScale, Config.MIN_SCALE, Config.MAX_SCALE, 1f)
                +percent("Minimap icons", "How big the structure icons are on Xaero's Minimap.",
                    Config::minimapIconScale, Config.MIN_SCALE, Config.MAX_SCALE, 1f)
            }
            +group("Spawn boxes") {
                +toggle("On the world map",
                    "The boxes mobs spawn in, on the world map: fortresses (with each of their pieces), ocean monuments, pillager outposts and witch huts.",
                    Config::spawnBoxesOnMap, true, on(show))
                +toggle("In the world",
                    "The same boxes drawn in the world around you, like MiniHUD's. A key for this can be set in Controls.",
                    Config::spawnBoxesInWorld, true, on(show))
            }
        }

        // ---- Finding ----

        /** What looking again came to. */
        private var lookedAgain = ""

        private fun findingTab() = tab("Finding") {
            +distance()
            +toggle("Chat line on discovering one", "A line in your chat, which only you see, whenever you discover a structure.",
                Config::announce, true)
            +button("Structures around you", "Look again",
                "Goes through the chunks loaded around you again, as if they had just arrived, and lets anything you " +
                    "deleted here be found again. Worth a try after an update, or if something plainly there is missing.",
                { minecraft.level != null },
            ) { lookAgain() }
            +StatusEntry({ lookedAgain })
            +group("Bobby's saved chunks") {
                +ButtonsEntry(Component.literal("Structures you passed before"), RowButton(
                    text = { if (BobbyScan.isRunning) "Stop the scan" else "Scan" },
                    tip = {
                        if (BobbyScan.isRunning) "Stops looking through Bobby's cache. What it has already saved stays."
                        else "Looks through every chunk the Bobby mod saved of this server for structures you passed before " +
                            "installing this mod, and saves them as discovered. Backs up your structures first. " +
                            "Ones you already have are kept, and ones you deleted stay deleted."
                    },
                    active = { minecraft.level != null },
                ) { if (BobbyScan.isRunning) BobbyScan.stop() else BobbyScan.start() })
                +StatusEntry({ if (BobbyScan.isRunning) "Scanning. How it goes is said in chat." else "" })
                if (BobbyCoverage.available) {
                    +toggle("Show them on the map",
                        "A debug tint on the world map over every chunk Bobby has saved of this server. Anywhere your map " +
                            "shows without it, Bobby has nothing, so a Bobby scan cannot find structures there. Pointing at " +
                            "a chunk says when Bobby saved it.",
                        Config.bobbyCoverage, false,
                    ) { if (it != Config.bobbyCoverage) BobbyCoverage.toggle() }
                }
            }
        }

        /** How near counts as discovering, in blocks, up to the server's whole range; the far end follows the server if it changes. */
        private fun distance() = Config.discoverRange().let { range ->
            val distances = distances(range)
            slider("Discover within",
                "How close you must come to a structure for it to count as discovered, sideways, at any height. " +
                    "From inside it, all the way to the server's range ($range blocks): " +
                    "structures are only recognised in the chunks the server sends you.",
                placeOf(Config.discoverDistance, distances), 0, distances.lastIndex, placeOf(Config.DEFAULT_DISCOVER_DISTANCE, distances),
                text = {
                    when (val blocks = distances[it]) {
                        0 -> "Only when inside"
                        Config.DISCOVER_ALL -> "Server range ($range)"
                        else -> "$blocks blocks"
                    }
                },
            ) { Config.discoverDistance = distances[it] }
        }

        /** Looks through the loaded chunks again, and says what came of it. */
        private fun lookAgain() {
            val level = minecraft.level ?: return
            val here = minecraft.player?.blockPosition() ?: return
            // Anything deleted around here gets another chance, or looking again could not find it.
            val forgotten = StructureStore.forgetDeletedNear(dimensionId(level), here.x, here.z, ChunkScanner.LOOK_AGAIN_CHUNKS * 16.0)
            val chunks = ChunkScanner.lookAgain(level, here, ChunkScanner.LOOK_AGAIN_CHUNKS)
            lookedAgain = "Looked again through $chunks chunks around you" +
                if (forgotten > 0) ", and $forgotten you had deleted here can be found again" else ""
        }

        // ---- Sharing ----

        private fun sharingTab() = tab("Sharing") {
            +box("Private share command",
                "The command Share sends to one player with: tell on most servers, or msg or w where those are used.",
                Config.privateShareCommand, "tell", ::wrongCommand) { Config.privateShareCommand = plainCommand(it) }
            // Which kinds of found structure go to friends and come from them, with an add-on that shares them.
            if (Addons.sharing) {
                +group("Send to friends", false) {
                    +hint("The kinds you find that friends get. Off takes back what was sent before.")
                    for (type in StructureType.entries) {
                        +toggle(type.plural, "Send the ${type.plural.lowercase()} you find to friends.",
                            Config.isSent(type), type !in Config.DEFAULT_SHARE_OFF) { Config.setSent(type, it) }
                    }
                }
                +group("Take from friends", false) {
                    +hint("The kinds friends find that go on your map. Off also hides the ones already taken. Yours are never changed by a friend's.")
                    for (type in StructureType.entries) {
                        +toggle(type.plural, "Add friends' ${type.plural.lowercase()} to your map.",
                            Config.isReceived(type), type !in Config.DEFAULT_SHARE_OFF) { Config.setReceived(type, it) }
                    }
                }
            }
        }
    }
}
