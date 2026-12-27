package com.skystormer.skysstructuremap

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import java.util.Base64
import java.util.UUID

/**
 * Sharing a structure in chat: a plain line anyone can read, such as
 * `Woodland Mansion: -894 90 742 (Overworld) · box -924 75 718 to -865 105 767`. Players without
 * this mod see just that; anyone with it sees an [Add to my map] button beside it, which puts the
 * structure on their map with its icon and box. (An earlier version put a coded string on the end,
 * which read as random characters to everyone else; those old lines are still understood.)
 *
 * The line carries the structure's own dimension, so it always lands on the right map. Nothing is
 * added without the other player clicking. The same lines can go anywhere else (Discord, say):
 * "Copy share line" puts one on the clipboard, and `/skysstructuremap paste` adds every one in it.
 */
object StructureShare {

    /** How old versions marked a shared line: the code followed it. */
    private const val TAG = "SSM1:"

    /** Between the readable part of a shared line and its box. */
    private const val BOX = " · box "

    /** The client-side command the add button runs. */
    const val COMMAND = "skysstructuremap"

    private val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder: Base64.Decoder = Base64.getUrlDecoder()

    /** What was shared: enough to make a saved structure, or with [extra] something of an add-on's, never saved as one. */
    class Shared(val type: StructureType, val dimension: String, val box: Box, val variant: String?, val extra: ExtraShare? = null) {
        val name: String get() = extra?.names?.first() ?: type.displayName
    }

    private val extras: List<ExtraShare> get() = Addons.gather("What an add-on shares") { it.shares }

    /** What [extra] makes of [shared]; null when it fails. */
    private fun markerOf(extra: ExtraShare, shared: Shared): Marker? = HookErrors.ask("Reading what an add-on shared", null) { extra.marker(shared) }

    private const val NO_MARKER = "What was shared could not be made a waypoint; the log says more."

    /** The chat line for [marker]: its name, where it is and its corners, readable to everyone. */
    fun message(marker: Marker): String = line(marker.name, marker.dimension, marker.box, marker.y)

    fun line(name: String, dimension: String, b: Box, y: Int): String =
        "$name: ${b.centreX} $y ${b.centreZ} (${dimensionName(dimension) ?: "Overworld"})$BOX${b.minX} ${b.minY} ${b.minZ} to ${b.maxX} ${b.maxY} ${b.maxZ}"

    /** Where a code names the [ExtraShare] it is of, apart from a structure's own `t`, `d`, `b` and `v`. */
    private const val EXTRA = "x"

    /** The code the add button's command carries (it never goes into chat). */
    fun encode(shared: Shared): String {
        val json = JsonObject()
        json.addProperty("t", shared.type.id)
        json.addProperty("d", shared.dimension)
        shared.extra?.let { json.addProperty(EXTRA, it.code) }
        val b = shared.box
        json.add("b", JsonArray().also { a -> listOf(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ).forEach(a::add) })
        shared.variant?.let { json.addProperty("v", it) }
        return encoder.encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    }

    /** Longest names first, so "End City" is never read out of "End Gateway" or the like. */
    private val names by lazy { StructureType.entries.sortedByDescending { it.displayName.length } }

    private const val PATTERN = """(\S[^:]*): (-?\d+) (-?\d+) (-?\d+) \(([^)]+)\) · box (-?\d+) (-?\d+) (-?\d+) to (-?\d+) (-?\d+) (-?\d+)"""
    private val LINE = Regex("""$PATTERN\s*$""")
    /** For pasted text: anywhere in a line, with more after it (Discord's "(edited)", say). */
    private val ANYWHERE = Regex("""$PATTERN(?!\d)""")

    /** A shared structure in a readable line of chat, and the part to show, or null when there is none. */
    fun readLine(text: String): Pair<String, Shared>? {
        // Every line of chat comes through here: a long one is never one of ours, and is not
        // worth the pattern's time.
        if (text.length > MAX_LINE || BOX !in text) return null
        val m = LINE.find(text) ?: return null
        val shared = read(m) ?: return null
        return text.substringBefore(BOX).trim() to shared
    }

    /**
     * Every shared structure in pasted [text] (from Discord, say), whatever is round them, and how
     * many lines looked like one but could not be read.
     */
    fun readAll(text: String): Pair<List<Shared>, Int> {
        val found = ArrayList<Shared>()
        var unread = 0
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val before = found.size
            if (line.length <= MAX_LINE && BOX in line) ANYWHERE.findAll(line).mapNotNullTo(found, ::read)
            if (found.size == before) codeIn(line)?.let(::decode)?.let(found::add)
            if (found.size == before && (BOX.trim() in line || TAG in line)) unread++
        }
        return found to unread
    }

    private fun read(m: MatchResult): Shared? {
        val g = m.groupValues
        val named = g[1]
        // The longest name it ends in, whoever's: "End City" is not an add-on's "City".
        val kind = names.firstOrNull { named.endsWith(it.displayName) }
        val extra = extras.flatMap { share -> share.names.filter(named::endsWith).map { share to it.length } }.maxByOrNull { it.second }
            ?.takeIf { it.second > (kind?.displayName?.length ?: 0) }?.first
        val type = extra?.type ?: kind ?: return null
        val n = (6..11).map { g[it].toIntOrNull() ?: return null }
        val box = Box(n[0], n[1], n[2], n[3], n[4], n[5])
        val dimension = when (g[5]) {
            "Overworld" -> OVERWORLD
            "Nether" -> NETHER
            "End" -> END
            else -> g[5].let { if (':' in it) it else "minecraft:$it" }
        }
        return Shared(type, dimension, box, null, extra).takeIf(::isValid)
    }

    /**
     * Whether a structure from chat could really be one: a box the right way round, no bigger than
     * any structure and inside the world, in a dimension that is an id. Anything else is ignored.
     */
    private fun isValid(shared: Shared): Boolean {
        return shared.box.isPossible() &&
            isDimension(shared.dimension) && (shared.variant?.length ?: 0) <= MAX_VARIANT
    }

    /** Whether [text] is a dimension's id, as the game writes them. */
    fun isDimension(text: String): Boolean = DIMENSION.matches(text)

    /** A shared structure from a code, or null if it is not one of ours or is damaged. */
    fun decode(code: String): Shared? = try {
        require(code.length <= MAX_LINE)
        val json = JsonParser.parseString(String(decoder.decode(code.trim()), Charsets.UTF_8)).asJsonObject
        val b = json.getAsJsonArray("b").map { it.asInt }
        require(b.size == 6)
        Shared(
            type = StructureType.byId(json.get("t").asString) ?: error("unknown type"),
            dimension = json.get("d").asString,
            box = Box(b[0], b[1], b[2], b[3], b[4], b[5]),
            variant = json.get("v")?.asString,
            // Never a structure, so with its add-on gone it is nothing.
            extra = json.get(EXTRA)?.asString?.let { code -> extras.firstOrNull { it.code == code } ?: error("no add-on shares $code") },
        ).takeIf(::isValid)
    } catch (e: Exception) {
        null
    }

    /** The code in a line of chat, or null when there is none. */
    fun codeIn(text: String): String? {
        val start = text.indexOf(TAG)
        if (start < 0) return null
        return text.substring(start + TAG.length).trim().takeWhile { !it.isWhitespace() }.takeIf { it.isNotEmpty() }
    }

    /**
     * Called for every line of chat. A shared structure is shown as a tidy message with an add
     * button in place of the line; anything else is left alone.
     *
     * @return whether the original line should still be shown.
     */
    fun onChat(text: String): Boolean {
        val (said, shared) = readLine(text) ?: run {
            // An old line, with the code on the end: shown without it.
            val shared = codeIn(text)?.let(::decode) ?: return true
            text.substringBefore(TAG).trim().removeSuffix("·").trim() to shared
        }
        val code = encode(shared)
        val b = shared.box
        val extra = shared.extra?.let { it to (markerOf(it, shared) ?: return true) }
        Minecraft.getInstance().gui.chatListener().handleSystemMessage(
            Component.literal("$said  ").append(
                Component.literal(if (extra == null) "[Add to my map]" else "[Make a waypoint]").withStyle {
                    it.withColor(shared.type.colour and 0xFFFFFF).withBold(true)
                        .withClickEvent(ClickEvent.RunCommand("/$COMMAND $code"))
                        .withHoverEvent(HoverEvent.ShowText(Component.literal(
                            "${shared.name}\n${b.centreX} ${extra?.second?.y ?: waypointY(shared.type, b)} ${b.centreZ}\n" +
                                (if (extra == null) "${b.describeSize()}\n" else "") + "${dimensionName(shared.dimension)}\n" +
                                (extra?.first?.about ?: "Click to put it on your map")
                        )))
                }
            ),
            false,
        )
        return false
    }

    /** Adds a shared structure to your map, unless it is already there; an add-on's, as a waypoint. Run by the add button. */
    fun accept(code: String) {
        if (code == Menus.UNDO) return Menus.undo()
        val shared = decode(code) ?: return Menus.say("That structure code could not be read.")
        shared.extra?.let { extra -> return Menus.say(markerOf(extra, shared)?.let(Waypoints::make) ?: NO_MARKER) }
        whyNot()?.let { return Menus.say(it) }
        if (!add(shared)) return Menus.say("That ${shared.type.displayName} is already on your map.")
        Menus.say("Added the ${shared.type.displayName} to your ${dimensionName(shared.dimension)} map")
    }

    /**
     * Adds every shared structure on the clipboard (copied from Discord, say), as the add button
     * does each, and says how many were added, were there already, or could not be read. Sends
     * nothing to chat.
     */
    fun paste() {
        val text = try {
            Minecraft.getInstance().keyboardHandler.clipboard
        } catch (e: Throwable) {
            Log.error("Could not read the clipboard", e)
            return Menus.tell("Could not read the clipboard")
        }
        val (found, unread) = readAll(text)
        // A waypoint needs nothing of the structures file.
        val whyNot = whyNot()
        if (whyNot != null && found.none { it.extra != null }) return Menus.tell(whyNot)
        var added = 0
        var there = 0
        val waypoints = ArrayList<String>()
        for (shared in found) {
            val extra = shared.extra
            if (extra != null) waypoints += markerOf(extra, shared)?.let(Waypoints::make) ?: NO_MARKER
            else if (whyNot == null) { if (add(shared)) added++ else there++ }
        }
        Log.info("Pasted {} structure(s): {} added, {} there already, {} waypoint(s), {} not read", found.size, added, there, waypoints.size, unread)
        if (found.isEmpty() && unread == 0) return Menus.tell("No shared structures on the clipboard: copy a line like \"Village: 10 70 -20 (Overworld) · box -30 60 -60 to 50 90 20\"")
        val parts = ArrayList<String>()
        if (added > 0) parts += "added $added"
        if (there > 0) parts += "$there already on your map"
        if (unread > 0) parts += "$unread not understood"
        if (parts.isNotEmpty()) Menus.tell("From the clipboard: " + parts.joinToString(", "))
        if (whyNot != null && found.any { it.extra == null }) Menus.tell(whyNot)
        // Each says for itself what became of it.
        waypoints.forEach(Menus::tell)
    }

    /** Why nothing can be added just now; null if it can. */
    private fun whyNot(): String? = when {
        !StructureStore.isOpen -> "Join a world first."
        // Added now it would be gone again on leaving.
        StructureStore.locked -> "Your structures file could not be read, so nothing can be added to it; the log says more."
        !Worlds.settled -> "Still finding out which world this is: try again in a moment."
        else -> null
    }

    /** Puts [shared] on your map as found, unless it is there already: false then. */
    private fun add(shared: Shared): Boolean {
        val existing = StructureStore.inDimension(shared.dimension)
            .firstOrNull { it.type == shared.type && isThere(it, shared.box) }
        if (existing != null) return false
        // Adding it yourself undoes having deleted it.
        StructureStore.undelete(shared.type, shared.dimension, shared.box)
        val structure = Structure(UUID.randomUUID().toString(), shared.type, shared.dimension, shared.box, System.currentTimeMillis(), shared.variant, world = Worlds.of(shared.dimension))
        StructureStore.put(structure)
        // It may already be in view but not visited: it is the saved one now.
        Tracker.detections.filter { (it.storedId == null || it.storedId == Menus.DELETED) && it.type == shared.type && it.dimension == shared.dimension && it.box?.overlaps(shared.box) == true }
            .forEach { it.storedId = structure.id }
        Log.info("Added a shared {} at {}", shared.type.id, shared.box)
        return true
    }

    /**
     * Whether [saved] is the one shared, at [box]. Mineshafts cross into each other, so one near or
     * touching yours may well be another: only one that is mostly the same place is the same.
     */
    private fun isThere(saved: Structure, box: Box): Boolean {
        if (saved.type != StructureType.MINESHAFT) return Specs.sameStructure(saved.type, saved.box, box)
        fun area(b: Box) = b.sizeX.toLong() * b.sizeZ
        return saved.box.overlaps(box) && saved.box.overlapArea(box) * 2 >= minOf(area(saved.box), area(box))
    }

    /** Sends [marker] to everyone as a line of chat. Only called from the share screen, by a click. */
    fun shareWithEveryone(marker: Marker): Boolean {
        val connection = Minecraft.getInstance().connection ?: return false
        val line = message(marker)
        if (line.length > MAX_CHAT) return false.also { Menus.say("That structure is too long to share in one line of chat") }
        connection.sendChat(line)
        Log.info("Shared {} with everyone", marker.name)
        return true
    }

    /** Private messages still to send: (player, line), one every [SEND_EVERY] ticks. */
    private val waiting = ArrayDeque<Pair<String, String>>()

    /**
     * Sends [marker] privately to each of [players], with [Config.privateShareCommand]. They go one
     * at a time, because a burst of messages looks like spam to a server and can get you kicked.
     */
    fun shareWith(marker: Marker, players: List<String>): Boolean {
        if (Minecraft.getInstance().connection == null) return false
        val line = message(marker)
        for (player in players) waiting.addLast(player to line)
        return true
    }

    private var ticks = 0

    /** Called every client tick: sends the next waiting private message. */
    fun tick() {
        if (waiting.isEmpty()) return
        if (++ticks < SEND_EVERY) return
        ticks = 0
        val connection = Minecraft.getInstance().connection ?: return waiting.clear()
        val (player, line) = waiting.removeFirst()
        val command = "${Config.privateShareCommand} $player $line"
        if (command.length > MAX_CHAT) {
            Menus.say("That structure is too long to send privately")
            return waiting.clear()
        }
        connection.sendCommand(command)
        Log.info("Sent a structure to {}", player)
    }

    /** Nothing left to send when leaving a world. */
    fun clear() = waiting.clear()

    /** What a server will take in one line of chat, and in one command. */
    const val MAX_CHAT = 256
    private const val MAX_LINE = 512

    // Far beyond any structure or world, so only nonsense is turned away.
    private const val MAX_VARIANT = 64
    private val DIMENSION = Regex("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}")

    /** Ticks between private messages: half a second, which no server counts as spam. */
    private const val SEND_EVERY = 10
}
