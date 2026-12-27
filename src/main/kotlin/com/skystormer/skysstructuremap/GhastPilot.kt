package com.skystormer.skysstructuremap

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.animal.equine.AbstractHorse
import net.minecraft.world.entity.animal.happyghast.HappyGhast
import net.minecraft.world.level.Level
import net.minecraft.world.level.border.WorldBorder
import org.joml.Matrix4f
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Flies the happy ghast you are riding over the chunks inside the border that Bobby has not saved,
 * so it saves them, along a route worked out before it sets off and drawn on Xaero's world map:
 * `/skysstructuremap ghast plan` to see it, `/skysstructuremap ghast` to fly it.
 *
 * The route is lanes side by side, each as wide as the strip the server sends round you, split
 * into runs that only cover what is missing ([lanes]); it ends with a loop round the round border
 * ([RoundBorders]), and the lanes leave out what that loop will see. After the runs, anything still
 * missing is planned and flown again before the loop.
 *
 * On a horse it goes the same route across the Nether's roof, round holes, portals and builds
 * ([RoofPath]), forward only (a horse gains nothing going sideways); should it end up off the roof,
 * you are disconnected at once. It steers the way you would, holding forward and left together (about 1.4 times as fast as
 * forward alone) with the view turned to suit, high above the ground (a ghast as high as the
 * Nether lets it, well over the roof), and waits while the server is still sending the chunks round you. It lets go at once
 * when you press back, right or sneak, get off, take damage, the ghast takes damage, or you change
 * dimension. If you are disconnected while it flies, you are asked whether to carry on when you
 * rejoin (within an hour) and are back on the ghast: it never starts by itself.
 */
object GhastPilot {

    @Volatile
    var active = false
        private set

    /** On a happy ghast, flying high, or on a horse, along the Nether's roof round what is built on it ([RoofPath]). */
    private var onHorse = false

    /** How fast what you ride goes, in blocks a second, for times. */
    private var speed = SPEED

    /** Ticks with no way on to the next point, before it is given up. */
    private var blockedTicks = 0

    /**
     * A planned route: block x, z pairs to fly through in turn, and what it is for. From point
     * [loopStart] on it is the loop round the round border, flown last.
     */
    class Route(val dimension: String, val points: DoubleArray, val lanes: Int, val missing: Int, val total: Int, val loopStart: Int) {
        val hasLoop: Boolean get() = loopStart < size
        val size: Int get() = points.size / 2
        fun x(i: Int) = points[i * 2]
        fun z(i: Int) = points[i * 2 + 1]
        val length: Double by lazy { (1 until size).sumOf { hypot(x(it) - x(it - 1), z(it) - z(it - 1)) } }
    }

    @Volatile
    var route: Route? = null
        private set

    /** The point of [route] being flown to. */
    @Volatile
    private var next = 0

    @Volatile
    private var planning = false

    /** Whether Bobby's files are wanted: while flying or planning. */
    val wantsBobby: Boolean get() = active || planning

    /** Whether the runs of the route being flown have been checked for what they left, before its loop. */
    private var checkedBeforeLoop = false

    /** Fly the route as soon as it is planned. */
    private var flyWhenPlanned = false

    /** What was still missing when the last route was planned, so a route that saves nothing more is not flown forever. */
    private var lastMissing = -1

    private var ticks = 0
    private var reportedAt = 0L
    private var health = 0f
    private var ghastHealth = 0f
    private var lastX = 0.0
    private var lastZ = 0.0
    private var stillTicks = 0
    private var climbTicks = 0
    private var yaw = 0f

    /** How far left of the way it is going the view is turned, as measured; starts at [DIAGONAL]. */
    private var slant = DIAGONAL

    /** The last second of where it was, which way the view faced, and whether it was going: for [slant]. */
    private val pastX = DoubleArray(STEADY_TICKS)
    private val pastZ = DoubleArray(STEADY_TICKS)
    private val pastYaw = FloatArray(STEADY_TICKS)
    private val pastGoing = BooleanArray(STEADY_TICKS)

    /** Works out the route and draws it on the map, without flying. */
    fun plan(): String {
        val minecraft = Minecraft.getInstance()
        check(minecraft)?.let { return it }
        flyWhenPlanned = false
        lastMissing = -1
        return startPlanning(minecraft)
    }

    /** Works out the route and flies it. */
    fun start(): String {
        val minecraft = Minecraft.getInstance()
        if (active) return "The ghast autopilot is already flying; /${StructureShare.COMMAND} ghast stop to stop it"
        check(minecraft)?.let { return it }
        val player = minecraft.player!!
        val level = minecraft.level!!
        when (val vehicle = player.vehicle) {
            is HappyGhast -> {
                if (level.dimension() == Level.NETHER && player.y < NETHER_ROOF) return "In the Nether, get above the bedrock roof first"
                onHorse = false
                speed = SPEED
            }
            is AbstractHorse -> {
                if (!RoofPath.on(level, player.y)) return "A horse only goes on the Nether's roof: ride it up there first"
                onHorse = true
                // The game's speed for a horse is in blocks a tick, before the drag that takes off most of it.
                speed = vehicle.getAttributeValue(Attributes.MOVEMENT_SPEED) * HORSE_BLOCKS_PER_SPEED
                RoofPath.reset()
            }
            else -> return "Ride a happy ghast (with a harness on), or a horse on the Nether's roof, first"
        }
        blockedTicks = 0
        active = true
        reportedAt = System.currentTimeMillis()
        health = player.health
        ghastHealth = (player.vehicle as LivingEntity).health
        stillTicks = 0
        climbTicks = 0
        yaw = player.yRot
        slant = DIAGONAL
        lastX = player.x
        lastZ = player.z
        lastMissing = -1
        Log.info("Ghast autopilot on")
        // A route planned here a moment ago is flown as it is.
        val planned = route
        if (planned != null && planned.dimension == dimensionOf(minecraft)) {
            next = 0
            checkedBeforeLoop = false
            return "Ghast autopilot on: flying the route shown on the map (${describe(planned)}). Press back, right or sneak to take over"
        }
        flyWhenPlanned = true
        return "Ghast autopilot on: planning the route first. " + startPlanning(minecraft)
    }

    /** The command to stop: what it is doing, or would do next, is off. Says what came of it. */
    fun stopAll() {
        val waiting = resumeOn != null
        resumeOn = null
        val busy = planning
        dropPlan()
        when {
            active -> stop("Ghast autopilot off")
            busy -> Menus.tell("Stopped working out the ghast route")
            waiting -> Menus.tell("Ghast autopilot: it will not ask to carry on")
            else -> Menus.tell("The ghast autopilot is not flying")
        }
    }

    /** Raised to let go of a route still being worked out: it is for a server since left, or not wanted any more. */
    @Volatile
    private var planRound = 0

    private fun dropPlan() {
        planRound++
        planning = false
        flyWhenPlanned = false
    }

    fun stop(reason: String?) {
        if (!active) return
        active = false
        dropPlan()
        Minecraft.getInstance().options.let {
            it.keyUp.setDown(false)
            it.keyLeft.setDown(false)
            it.keyJump.setDown(false)
        }
        Log.info("Ghast autopilot off: {}", reason ?: "left the world")
        reason?.let(Menus::tell)
    }

    /** Takes the route off the map (and stops flying it). */
    fun clear() {
        stop(null)
        dropPlan()
        resumeOn = null
        route = null
    }

    /** Another world of the server: a route keeps to the border of the one it was planned in, so it is let go of. */
    fun worldChanged() {
        if (route == null && !active && !planning) return
        stop(if (active) "This is another world of the server now: autopilot off" else null)
        dropPlan()
        route = null
    }

    /** The server it was flying on when you were disconnected, to carry on there; null when it was not flying. */
    private var resumeOn: String? = null
    private var resumeUntil = 0L
    private var joinedTicks = 0

    /** You left the server: if it was flying, you are asked whether to carry on when you come back (see [tickResume]). */
    fun disconnected() {
        val flying = active
        val asked = resumeOn
        clear()
        if (!flying) {
            // Left again before being back on the ghast.
            resumeOn = asked
        } else {
            resumeOn = serverOf(Minecraft.getInstance())
            resumeUntil = System.currentTimeMillis() + RESUME_WITHIN_MILLIS
            Log.info("Ghast autopilot: disconnected while flying; will offer to carry on on rejoining {}", resumeOn)
        }
    }

    /** You joined a server: counts the time since, for [tickResume]. */
    fun joined() {
        joinedTicks = 0
    }

    private fun serverOf(minecraft: Minecraft): String? = minecraft.currentServer?.ip?.trim()?.lowercase()

    /**
     * Each tick after rejoining the server it was flying on: once you are back on the ghast and the
     * world has had a moment to load, asks whether to fly on. Never by itself: you may have left on
     * purpose, or be on the ghast to go somewhere else.
     */
    private fun tickResume(minecraft: Minecraft) {
        val server = resumeOn ?: return
        val player = minecraft.player ?: return
        if (System.currentTimeMillis() > resumeUntil) {
            resumeOn = null
            return
        }
        if (serverOf(minecraft) != server) return
        if (++joinedTicks < RESUME_AFTER_TICKS) return
        if (player.vehicle !is HappyGhast) {
            if (joinedTicks == RESUME_AFTER_TICKS) Menus.tell("Ghast autopilot: get back on the ghast to carry on")
            return
        }
        resumeOn = null
        player.sendSystemMessage(
            Component.literal("The ghast autopilot was flying when you left.  ").withStyle { it.withColor(0xAAAAAA) }.append(
                Component.literal("[Carry on]").withStyle {
                    it.withColor(COLOUR).withBold(true).withClickEvent(ClickEvent.RunCommand("/${StructureShare.COMMAND} ghast"))
                }
            )
        )
    }

    private fun check(minecraft: Minecraft): String? {
        minecraft.player ?: return "Join a world first"
        val level = minecraft.level ?: return "Join a world first"
        if (!BobbyCoverage.available) return "Bobby is not installed, and this flies to what Bobby has not saved"
        BobbyCache.locate(minecraft, level).exceptionOrNull()?.let { return "Cannot find Bobby's saved chunks for this world: ${it.message}" }
        if (planning) return "Still planning the route"
        RoundBorders.notKnownYet(dimensionOf(minecraft))?.let { return it }
        return tooBig(level.worldBorder, RoundBorders.of(dimensionOf(minecraft)))
    }

    /** Why nothing inside [round], or without one the game's own [border], can be swept; null when it can. */
    private fun tooBig(border: WorldBorder, round: RoundBorders.Border?): String? {
        if (round != null && round.radius * 2 > MAX_BORDER) {
            return "The round border here is ${round.radius.toInt()} blocks to each side, too big to sweep: ${(MAX_BORDER / 2).toInt()} at most"
        }
        if (round == null && (border.maxX - border.minX > MAX_BORDER || border.maxZ - border.minZ > MAX_BORDER)) {
            return "The border here is ${(border.maxX - border.minX).toInt()} blocks across, too big to sweep; " +
                "if the server's border is round, set it: /${StructureShare.COMMAND} ghast border <radius> [<x> <z>]"
        }
        return null
    }

    private fun dimensionOf(minecraft: Minecraft): String? = minecraft.level?.let { dimensionId(it) }

    private fun describe(route: Route): String {
        val minutes = (route.length / speed / 60).toInt()
        return "${route.lanes} runs${if (route.hasLoop) " then a loop round the border" else ""}, ${"%.1f".format(route.length / 1000)} km, about ${minutes / 60} h ${minutes % 60} min; " +
            "${route.missing} of ${route.total} chunks inside the border still to save"
    }

    // ---- Planning ----

    /** Reads Bobby's files and works out the route on a thread of its own. Says what is happening. */
    private fun startPlanning(minecraft: Minecraft): String {
        val level = minecraft.level ?: return "Join a world first"
        val player = minecraft.player ?: return "Join a world first"
        val dimension = dimensionOf(minecraft) ?: return "Join a world first"
        val border = level.worldBorder
        val round = RoundBorders.of(dimension)
        // The very border it is planned for: an add-on may know another one now than when it was [check]ed.
        tooBig(border, round)?.let { why ->
            stop(why)
            return why
        }
        planning = true
        val plan = ++planRound
        val wanted = { plan == planRound }
        BobbyCoverage.readSoon()
        val bounds = intArrayOf(Mth.floor(border.minX), Mth.ceil(border.maxX), Mth.floor(border.minZ), Mth.ceil(border.maxZ))
        val reach = serverReach(minecraft)
        val fromX = player.x
        val fromZ = player.z
        // Read after this moment, so chunks saved since the last read count.
        val asked = System.currentTimeMillis()
        Thread({
            try {
                var saved: Map<Long, IntArray>? = null
                for (i in 0 until PLAN_WAIT_TRIES) {
                    if (!wanted()) return@Thread
                    Thread.sleep(PLAN_WAIT_MILLIS)
                    if (BobbyCoverage.readAt > asked) {
                        saved = BobbyCoverage.saved(dimension)
                        break
                    }
                }
                val planned = (saved ?: BobbyCoverage.saved(dimension))?.let { lanes(dimension, it, bounds, round, reach, fromX, fromZ, wanted) }
                Minecraft.getInstance().execute { if (wanted()) planned(planned) }
            } catch (e: CancellationException) {
                Log.info("Ghast route no longer wanted; let go of")
            } catch (e: Throwable) {
                Log.error("Ghast autopilot could not plan a route", e)
                Minecraft.getInstance().execute { if (wanted()) planned(null) }
            }
        }, "Sky's Structure Map ghast route").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
        return "Working out the shortest route from Bobby's saved chunks (about half a minute)..."
    }

    /** The route is ready (or could not be made). Client thread. */
    private fun planned(planned: Route?) {
        planning = false
        if (planned == null) {
            if (active) stop("Could not read Bobby's saved chunks to plan a route") else Menus.tell("Could not read Bobby's saved chunks to plan a route")
            return
        }
        if (planned.size == 0) {
            route = null
            if (active) stop("Bobby has every chunk inside the border here: autopilot off") else Menus.tell("Bobby has every chunk inside the border here; nothing to fly")
            return
        }
        // Planned again with nothing more saved since, or nothing left: only the loop round the border to go.
        if (active && !flyWhenPlanned && (planned.lanes == 0 || (lastMissing >= 0 && planned.missing >= lastMissing))) {
            route = planned
            next = planned.loopStart
            checkedBeforeLoop = true
            if (!planned.hasLoop) {
                stop("The route is flown; ${planned.missing} chunks are still missing that flying again would not save: autopilot off")
            } else {
                Menus.tell("The runs are done (${planned.missing} chunks Bobby will not keep are left); now the loop round the border")
            }
            return
        }
        lastMissing = planned.missing
        route = planned
        next = 0
        checkedBeforeLoop = false
        Log.info("Ghast route: {} points, {}", planned.size, describe(planned))
        if (active) {
            flyWhenPlanned = false
            Menus.tell("Ghast route planned and shown on the map: ${describe(planned)}")
        } else {
            Menus.tell("Ghast route shown on the map: ${describe(planned)}. Ride the ghast and /${StructureShare.COMMAND} ghast to fly it")
        }
    }

    /**
     * Lanes across everything inside the border that Bobby lacks. The server sends the chunks
     * within its view distance of the one you are in, and one ring more (vanilla's rule, see
     * [seenAcross]), so a lane takes in [reach] + 1 rows each side and lanes lie side by side with no
     * overlap. Inside a round border the loop round it is flown last anyway, so what it will see is
     * left out first. A lane is split into runs where it crosses more than a view of what you have,
     * each run stops as soon as its last chunks are in view, and the runs are ordered nearest first,
     * then shortened. Lanes east to west and north to south, each shifted a few ways, are all tried
     * and the shortest route kept. Given up ([CancellationException]) once it is no longer [wanted].
     */
    internal fun lanes(
        dimension: String, saved: Map<Long, IntArray>, bounds: IntArray, round: RoundBorders.Border?, reach: Int, fromX: Double, fromZ: Double,
        wanted: () -> Boolean = { true },
    ): Route {
        fun check() { if (!wanted()) throw CancellationException() }
        var minX = Math.floorDiv(bounds[0], 16)
        var maxX = Math.floorDiv(bounds[1] - 1, 16)
        var minZ = Math.floorDiv(bounds[2], 16)
        var maxZ = Math.floorDiv(bounds[3] - 1, 16)
        if (round != null) {
            val chunks = ((round.radius + EDGE) / 16).toInt() + 1
            minX = maxOf(minX, (Mth.floor(round.x) shr 4) - chunks)
            maxX = minOf(maxX, (Mth.floor(round.x) shr 4) + chunks)
            minZ = maxOf(minZ, (Mth.floor(round.z) shr 4) - chunks)
            maxZ = minOf(maxZ, (Mth.floor(round.z) shr 4) + chunks)
        }
        val width = maxX - minX + 1
        val depth = maxZ - minZ + 1
        val missingAt = java.util.BitSet(width * depth)
        var missing = 0
        var total = 0
        for (z in minZ..maxZ) {
            check()
            for (x in minX..maxX) {
                if (round != null && round.outside(x, z, EDGE)) continue
                total++
                if ((saved[cellKey(x shr 5, z shr 5)]?.get((x and 31) + (z and 31) * 32) ?: 0) != 0) continue
                missing++
                missingAt.set((z - minZ) * width + (x - minX))
            }
        }
        fun isMissing(x: Int, z: Int) = x in minX..maxX && z in minZ..maxZ && missingAt.get((z - minZ) * width + (x - minX))

        // The loop round the border, and what it will see: left out of the lanes.
        val loop = round?.let { loopPoints(it, fromX, fromZ) }
        if (loop != null) {
            forEachChunkAlong(loop) { cx, cz ->
                for (dx in -reach - 2..reach + 2) for (dz in -reach - 2..reach + 2) {
                    val x = cx + dx
                    val z = cz + dz
                    if (seenAcross(dx, dz, reach) && x in minX..maxX && z in minZ..maxZ) missingAt.clear((z - minZ) * width + (x - minX))
                }
            }
        }

        var best: MutableList<DoubleArray>? = null
        var bestLength = Double.MAX_VALUE
        for (northSouth in listOf(false, true)) {
            for (shift in 0 until 2 * (reach + 1) + 1 step PHASE_STEP) {
                check()
                val runs = runs(northSouth, shift, reach, minX, maxX, minZ, maxZ, bounds, round, ::isMissing)
                val order = nearestFirst(runs, fromX, fromZ)
                shorten(order, fromX, fromZ)
                val length = lengthOf(order, fromX, fromZ)
                if (length < bestLength) {
                    bestLength = length
                    best = order
                }
            }
        }
        val order = best ?: ArrayList()
        search(order, fromX, fromZ, wanted)
        check()
        val points = ArrayList<Double>(order.size * 4)
        order.forEach { run -> run.forEach { points += it } }
        val loopStart = points.size / 2
        if (round != null) {
            // Last, once round, from the point of the loop nearest where the runs end.
            val endX = order.lastOrNull()?.get(2) ?: fromX
            val endZ = order.lastOrNull()?.get(3) ?: fromZ
            loopPoints(round, endX, endZ).forEach { points += it }
        }
        return Route(dimension, points.toDoubleArray(), order.size, missing, total, loopStart)
    }

    /**
     * One way of laying the lanes: across [northSouth] or not, the first [shift] rows in. Each run as
     * block x, z of its two ends.
     */
    private fun runs(
        northSouth: Boolean, shift: Int, reach: Int, minX: Int, maxX: Int, minZ: Int, maxZ: Int, bounds: IntArray, round: RoundBorders.Border?,
        isMissing: (Int, Int) -> Boolean,
    ): ArrayList<DoubleArray> {
        val half = reach + 1
        val spacing = 2 * half + 1
        // Along the lane is u, across it v.
        val minU = if (northSouth) minZ else minX
        val maxU = if (northSouth) maxZ else maxX
        val minV = if (northSouth) minX else minZ
        val maxV = if (northSouth) maxX else maxZ
        fun missingAt(u: Int, v: Int) = if (northSouth) isMissing(v, u) else isMissing(u, v)
        val out = ArrayList<DoubleArray>()
        var middle = minV + half - shift
        while (middle - half <= maxV) {
            // A run so far: where a ghast must start and end to have every chunk of it in view.
            var start = Int.MAX_VALUE
            var end = Int.MIN_VALUE
            var lastU = Int.MIN_VALUE
            fun close() {
                if (lastU == Int.MIN_VALUE) return
                val a = minOf(start, end)
                val b = maxOf(start, end)
                val across = middle * 16 + 8.0
                val p = if (northSouth) clampInside(bounds, round, across, a * 16 + 8.0) else clampInside(bounds, round, a * 16 + 8.0, across)
                val q = if (northSouth) clampInside(bounds, round, across, b * 16 + 8.0) else clampInside(bounds, round, b * 16 + 8.0, across)
                out += doubleArrayOf(p.first, p.second, q.first, q.second)
                start = Int.MAX_VALUE
                end = Int.MIN_VALUE
                lastU = Int.MIN_VALUE
            }
            for (u in minU..maxU) {
                for (dv in -half..half) {
                    if (!missingAt(u, middle + dv)) continue
                    if (lastU != Int.MIN_VALUE && u - lastU > spacing) close()
                    val reachAlong = alongAt(dv, reach)
                    start = minOf(start, u + reachAlong)
                    end = maxOf(end, u - reachAlong)
                    lastU = u
                }
            }
            close()
            middle += spacing
        }
        return out
    }

    /**
     * Whether the server sends the chunk [dx], [dz] chunks from the one you are in, with a view
     * distance of [reach]: vanilla's rule, counting the ring just outside the view too.
     */
    private fun seenAcross(dx: Int, dz: Int, reach: Int): Boolean {
        val a = maxOf(0, abs(dx) - 2).toLong()
        val b = maxOf(0, abs(dz) - 2).toLong()
        return a * a + b * b < reach.toLong() * reach
    }

    /** How far along a lane a chunk [dv] rows off it is still sent. */
    private fun alongAt(dv: Int, reach: Int): Int {
        val a = maxOf(0, abs(dv) - 2)
        return 2 + kotlin.math.ceil(sqrt((reach * reach - a * a).toDouble().coerceAtLeast(0.0))).toInt() - 1
    }

    /** [x], [z] moved [BORDER_MARGIN] inside the game's border ([bounds]), and straight in towards the round one's middle, if it is not. */
    private fun clampInside(bounds: IntArray, round: RoundBorders.Border?, atX: Double, atZ: Double): Pair<Double, Double> {
        fun between(at: Double, from: Int, to: Int) = if (to - from <= 2 * BORDER_MARGIN) (from + to) / 2.0 else at.coerceIn(from + BORDER_MARGIN, to - BORDER_MARGIN)
        val x = between(atX, bounds[0], bounds[1])
        val z = between(atZ, bounds[2], bounds[3])
        if (round == null) return x to z
        val room = round.radius - BORDER_MARGIN
        val out = hypot(x - round.x, z - round.z)
        return if (out <= room) x to z else (round.x + (x - round.x) * room / out) to (round.z + (z - round.z) * room / out)
    }

    /** The loop round the round border, [LOOP_MARGIN] in, from the point of it nearest [x], [z], as x, z pairs. */
    private fun loopPoints(round: RoundBorders.Border, x: Double, z: Double): DoubleArray {
        val radius = round.radius - LOOP_MARGIN
        val from = atan2(z - round.z, x - round.x)
        val steps = kotlin.math.ceil(2 * Math.PI * radius / LOOP_STEP).toInt()
        val out = DoubleArray((steps + 1) * 2)
        for (k in 0..steps) {
            val angle = from + 2 * Math.PI * k / steps
            out[k * 2] = round.x + radius * kotlin.math.cos(angle)
            out[k * 2 + 1] = round.z + radius * kotlin.math.sin(angle)
        }
        return out
    }

    /** Each chunk passed through along [points] (x, z pairs), looked at every few blocks. */
    private inline fun forEachChunkAlong(points: DoubleArray, action: (Int, Int) -> Unit) {
        var lastX = Int.MIN_VALUE
        var lastZ = Int.MIN_VALUE
        for (i in 0 until points.size / 2 - 1) {
            val x1 = points[i * 2]
            val z1 = points[i * 2 + 1]
            val x2 = points[i * 2 + 2]
            val z2 = points[i * 2 + 3]
            val steps = maxOf(1, (hypot(x2 - x1, z2 - z1) / 4).toInt())
            for (k in 0..steps) {
                val cx = Mth.floor(x1 + (x2 - x1) * k / steps) shr 4
                val cz = Mth.floor(z1 + (z2 - z1) * k / steps) shr 4
                if (cx == lastX && cz == lastZ) continue
                lastX = cx
                lastZ = cz
                action(cx, cz)
            }
        }
    }

    /** The runs in the order of each next one's nearest end from where the last finished, each turned to start there. */
    private fun nearestFirst(runs: List<DoubleArray>, fromX: Double, fromZ: Double): MutableList<DoubleArray> {
        val left = runs.toMutableList()
        val out = ArrayList<DoubleArray>(runs.size)
        var x = fromX
        var z = fromZ
        while (left.isNotEmpty()) {
            var best = 0
            var flip = false
            var bestDistance = Double.MAX_VALUE
            for ((i, run) in left.withIndex()) {
                val toStart = hypot(run[0] - x, run[1] - z)
                val toEnd = hypot(run[2] - x, run[3] - z)
                if (toStart < bestDistance) {
                    bestDistance = toStart
                    best = i
                    flip = false
                }
                if (toEnd < bestDistance) {
                    bestDistance = toEnd
                    best = i
                    flip = true
                }
            }
            val run = left.removeAt(best)
            val taken = if (flip) doubleArrayOf(run[2], run[3], run[0], run[1]) else run
            out += taken
            x = taken[2]
            z = taken[3]
        }
        return out
    }

    /**
     * Makes the hops between runs shorter until nothing more helps, two ways in turn: turning round
     * any stretch of [order] (each run in it turned too), and taking out a few runs together and
     * putting them back wherever (either way round) costs least. The runs are flown either way, so
     * only the hops change.
     */
    private fun shorten(order: MutableList<DoubleArray>, fromX: Double, fromZ: Double) {
        var rounds = 0
        while (rounds++ < SHORTEN_PASSES) {
            val turned = turnStretches(order, fromX, fromZ)
            val moved = moveChains(order, fromX, fromZ)
            if (!turned && !moved) return
        }
    }

    private fun turned(run: DoubleArray) = doubleArrayOf(run[2], run[3], run[0], run[1])

    /** How far [order] flies, hops and runs, from [fromX], [fromZ]. */
    private fun lengthOf(order: List<DoubleArray>, fromX: Double, fromZ: Double): Double {
        var length = 0.0
        var x = fromX
        var z = fromZ
        for (run in order) {
            length += hypot(run[0] - x, run[1] - z) + hypot(run[2] - run[0], run[3] - run[1])
            x = run[2]
            z = run[3]
        }
        return length
    }

    /**
     * Looks further for a shorter order for up to [SEARCH_MILLIS]: shuffles three stretches of the
     * best one so far, shortens that, and keeps it when it comes out shorter. Each try gets out of
     * what [shorten] alone cannot.
     */
    private fun search(order: MutableList<DoubleArray>, fromX: Double, fromZ: Double, wanted: () -> Boolean) {
        if (order.size < 8) return
        val random = java.util.Random(order.size.toLong())
        var best = order.toMutableList()
        var bestLength = lengthOf(best, fromX, fromZ)
        val until = System.currentTimeMillis() + SEARCH_MILLIS
        while (System.currentTimeMillis() < until && wanted()) {
            val cuts = IntArray(3) { 1 + random.nextInt(best.size - 1) }.sorted()
            if (cuts[0] == cuts[1] || cuts[1] == cuts[2]) continue
            val tried = ArrayList<DoubleArray>(best.size)
            tried.addAll(best.subList(0, cuts[0]))
            tried.addAll(best.subList(cuts[1], cuts[2]))
            tried.addAll(best.subList(cuts[0], cuts[1]))
            tried.addAll(best.subList(cuts[2], best.size))
            shorten(tried, fromX, fromZ)
            val length = lengthOf(tried, fromX, fromZ)
            if (length < bestLength - 1) {
                best = tried
                bestLength = length
            }
        }
        order.clear()
        order.addAll(best)
    }

    /** Turns round each stretch that makes its hops in and out shorter; says whether any did. */
    private fun turnStretches(order: MutableList<DoubleArray>, fromX: Double, fromZ: Double): Boolean {
        var any = false
        var better = true
        var passes = 0
        while (better && passes++ < SHORTEN_PASSES) {
            better = false
            for (i in 0 until order.size - 1) {
                val beforeX = if (i > 0) order[i - 1][2] else fromX
                val beforeZ = if (i > 0) order[i - 1][3] else fromZ
                for (j in i + 1 until order.size) {
                    val first = order[i]
                    val last = order[j]
                    val after = order.getOrNull(j + 1)
                    val now = hypot(first[0] - beforeX, first[1] - beforeZ) + (after?.let { hypot(it[0] - last[2], it[1] - last[3]) } ?: 0.0)
                    val then = hypot(last[2] - beforeX, last[3] - beforeZ) + (after?.let { hypot(it[0] - first[0], it[1] - first[1]) } ?: 0.0)
                    if (then < now - 1) {
                        val stretch = order.subList(i, j + 1).map(::turned).reversed()
                        for (k in stretch.indices) order[i + k] = stretch[k]
                        better = true
                        any = true
                    }
                }
            }
        }
        return any
    }

    /** Moves each chain of up to [CHAIN] runs to wherever it costs least, if that is less; says whether any moved. */
    private fun moveChains(order: MutableList<DoubleArray>, fromX: Double, fromZ: Double): Boolean {
        var any = false
        for (length in 1..CHAIN) {
            var i = 0
            while (i + length <= order.size) {
                val chain = order.subList(i, i + length).toList()
                val beforeX = if (i > 0) order[i - 1][2] else fromX
                val beforeZ = if (i > 0) order[i - 1][3] else fromZ
                val after = order.getOrNull(i + length)
                // What taking it out saves.
                val saved = hypot(chain.first()[0] - beforeX, chain.first()[1] - beforeZ) +
                    (after?.let { hypot(it[0] - chain.last()[2], it[1] - chain.last()[3]) } ?: 0.0) -
                    (after?.let { hypot(it[0] - beforeX, it[1] - beforeZ) } ?: 0.0)
                val rest = ArrayList<DoubleArray>(order.size - length)
                for (k in order.indices) if (k < i || k >= i + length) rest += order[k]
                val back = chain.map(::turned).reversed()
                var bestAt = -1
                var bestWay: List<DoubleArray>? = null
                var bestCost = saved - 1
                for (at in 0..rest.size) {
                    val ax = if (at > 0) rest[at - 1][2] else fromX
                    val az = if (at > 0) rest[at - 1][3] else fromZ
                    val next = rest.getOrNull(at)
                    for (way in listOf(chain, back)) {
                        val cost = hypot(way.first()[0] - ax, way.first()[1] - az) +
                            (next?.let { hypot(it[0] - way.last()[2], it[1] - way.last()[3]) } ?: 0.0) -
                            (next?.let { hypot(it[0] - ax, it[1] - az) } ?: 0.0)
                        if (cost < bestCost) {
                            bestCost = cost
                            bestAt = at
                            bestWay = way
                        }
                    }
                }
                if (bestWay != null) {
                    rest.addAll(bestAt, bestWay)
                    order.clear()
                    order.addAll(rest)
                    any = true
                }
                i++
            }
        }
        return any
    }

    // ---- Flying ----

    /** Every client tick. */
    fun tick(minecraft: Minecraft) {
        tickResume(minecraft)
        if (!active) return
        // Between worlds: left to [disconnected], which knows whether to carry on after.
        val player = minecraft.player ?: return
        val level = minecraft.level ?: return
        val options = minecraft.options
        val ghast = (if (onHorse) player.vehicle as? AbstractHorse else player.vehicle as? HappyGhast)
            ?: return stop("Off the ${if (onHorse) "horse" else "ghast"}: autopilot off")
        if (onHorse && !RoofPath.on(level, player.y)) {
            // Fallen through: out of the game at once, before the fall or the lava below does the rest.
            val where = "${player.blockX} ${player.blockY} ${player.blockZ}"
            stop(null)
            Log.warn("Autopilot: off the Nether's roof at {}; disconnecting", where)
            minecraft.disconnectFromWorld(Component.literal("Sky's Structure Map: fell off the Nether's roof at $where, so you were taken out of the game"))
            return
        }
        if (options.keyDown.isDown || options.keyRight.isDown || options.keyShift.isDown) {
            return stop("You took over: autopilot off")
        }
        if (player.health < health) return stop("You took damage at ${player.blockX} ${player.blockY} ${player.blockZ}: autopilot off")
        if (ghast.health < ghastHealth) return stop("The ${if (onHorse) "horse" else "ghast"} took damage at ${player.blockX} ${player.blockY} ${player.blockZ}: autopilot off")
        health = player.health
        ghastHealth = ghast.health
        ticks++

        val route = route
        if (route == null || planning) {
            options.keyUp.setDown(false)
            options.keyLeft.setDown(false)
            options.keyJump.setDown(false)
            return
        }
        if (route.dimension != dimensionOf(minecraft)) return stop("Changed dimension: autopilot off")
        if (next >= route.size && route.hasLoop) {
            return stop("Ghast route flown, ending with the loop round the border: autopilot off")
        }
        if (next >= route.size || (next == route.loopStart && !checkedBeforeLoop)) {
            // The runs are done: what is still missing is planned again, before the loop.
            checkedBeforeLoop = true
            options.keyUp.setDown(false)
            options.keyLeft.setDown(false)
            options.keyJump.setDown(false)
            Menus.say("Ghast runs flown; planning again for what is still missing")
            startPlanning(minecraft)
            return
        }
        val dx = route.x(next) - player.x
        val dz = route.z(next) - player.z
        if (hypot(dx, dz) < REACHED) {
            next++
            return
        }

        // Kept on the line, not just headed for its end: aimed at a point a little ahead of where
        // you are along it, so any drift sideways is steered back out.
        val fromX = if (next > 0) route.x(next - 1) else player.x
        val fromZ = if (next > 0) route.z(next - 1) else player.z
        val lineX = route.x(next) - fromX
        val lineZ = route.z(next) - fromZ
        val lineLength = hypot(lineX, lineZ)
        var aimX = route.x(next)
        var aimZ = route.z(next)
        if (lineLength > 1) {
            val along = (((player.x - fromX) * lineX + (player.z - fromZ) * lineZ) / lineLength).coerceIn(0.0, lineLength)
            val ahead = (along + LOOK_AHEAD).coerceAtMost(lineLength)
            aimX = fromX + lineX / lineLength * ahead
            aimZ = fromZ + lineZ / lineLength * ahead
        }
        if (onHorse) {
            // Round holes and builds: the way across the roof to the point on the line.
            val way = RoofPath.steer(level, player.x, player.z, aimX, aimZ, ticks)
            if (way == null) {
                options.keyUp.setDown(false)
                if (++blockedTicks > BLOCKED_TICKS) {
                    Log.info("Autopilot: no way across the roof to point {} ({} {}); skipped", next + 1, route.x(next).toInt(), route.z(next).toInt())
                    next++
                    blockedTicks = 0
                    RoofPath.reset()
                }
                return
            }
            blockedTicks = 0
            aimX = way.first
            aimZ = way.second
        }
        val heading = Math.toDegrees(atan2(-(aimX - player.x), aimZ - player.z)).toFloat()

        // Forward and left together: the ghast adds the two without capping them, so it goes
        // about 1.4 times as fast as forward alone, roughly half a right angle left of the view.
        // How far left it really goes is measured, only while the view has held steady for a
        // second, from where it went over that second: the ghast turns behind the view, so what it
        // does in any one tick says little. The line is kept to by aiming ahead along it, not by
        // this, so the two never chase each other.
        if (onHorse) {
            slant = 0f
        } else {
            val slot = ticks % STEADY_TICKS
            pastX[slot] = player.x
            pastZ[slot] = player.z
            pastYaw[slot] = yaw
            pastGoing[slot] = options.keyUp.isDown
            val oldest = (ticks + 1) % STEADY_TICKS
            val steady = ticks >= STEADY_TICKS && pastGoing.all { it } &&
                pastYaw.all { abs(wrap(it - pastYaw[oldest])) < STEADY_DEGREES }
            val goneX = player.x - pastX[oldest]
            val goneZ = player.z - pastZ[oldest]
            if (steady && hypot(goneX, goneZ) > MEASURE_DISTANCE) {
                val going = Math.toDegrees(atan2(-goneX, goneZ)).toFloat()
                val measured = wrap(yaw - going).coerceIn(DIAGONAL - SLANT_RANGE, DIAGONAL + SLANT_RANGE)
                slant += (measured - slant) * SLANT_GAIN
            }
        }
        val wanted = heading + slant
        // Small differences are let be, and turns made gently, so it does not weave.
        val turn = wrap(wanted - yaw)
        if (abs(turn) > DEAD_DEGREES) yaw += (turn * TURN_SHARE).coerceIn(-TURN_PER_TICK, TURN_PER_TICK)
        player.yRot = yaw

        // Height: level, rising with jump, sinking by looking down a little (which costs only forward speed).
        val cruise = cruiseY(level).coerceAtMost(level.maxY - 8.0)
        val moved = hypot(player.x - lastX, player.z - lastZ)
        lastX = player.x
        lastZ = player.z
        stillTicks = if (options.keyUp.isDown && moved < STUCK_SPEED) stillTicks + 1 else 0
        if (stillTicks > STUCK_TICKS) {
            climbTicks = CLIMB_TICKS
            stillTicks = 0
        }
        if (onHorse) {
            // Stuck against something the way did not see: found again.
            if (climbTicks > 0) RoofPath.reset()
            climbTicks = 0
            player.xRot = 0f
        } else {
            val climbing = climbTicks-- > 0
            player.xRot = if (climbing) -60f else if (player.y > cruise + HEIGHT_SLACK) 20f else 0f
            options.keyJump.setDown(climbing || player.y < cruise - HEIGHT_SLACK)
        }

        // Waits while the server is still sending the chunks round you: going on would leave them behind.
        val reach = serverReach(minecraft)
        val waiting = missingAround(level, player.blockX shr 4, player.blockZ shr 4, reach - 2)
        val go = waiting <= WAIT_FOR_CHUNKS
        options.keyUp.setDown(go)
        options.keyLeft.setDown(go && !onHorse)
        if (ticks % LOG_TICKS == 0) {
            Log.info("Ghast autopilot: at {} {} {}, point {} of {}, {} blocks to it, slant {}, {} chunks still to come round you{}",
                player.blockX, player.blockY, player.blockZ, next + 1, route.size, hypot(dx, dz).toInt(), "%.1f".format(slant), waiting,
                if (waiting > WAIT_FOR_CHUNKS) " (waiting)" else "")
        }
        val now = System.currentTimeMillis()
        if (now - reportedAt > REPORT_MILLIS) {
            reportedAt = now
            var left = hypot(dx, dz)
            for (i in next + 1 until route.size) left += hypot(route.x(i) - route.x(i - 1), route.z(i) - route.z(i - 1))
            Menus.say("Autopilot: point ${next + 1} of ${route.size}, ${"%.1f".format(left / 1000)} km to go (about ${(left / speed / 60).toInt()} min)")
        }
    }

    // ---- The map ----

    /**
     * Draws the route on Xaero's world map: what is still to fly bright, what is flown faint, and
     * the leg being flown now from the ghast. [half] is half a line's width, in blocks.
     */
    fun drawWorldMap(dimension: String, buffer: VertexConsumer, matrix: Matrix4f, originX: Int, originZ: Int, half: Double) {
        val route = route ?: return
        if (route.dimension != dimension || route.size == 0) return
        val at = next.coerceAtMost(route.size)
        for (i in 1 until route.size) {
            val alpha = if (i < at) DONE_ALPHA else AHEAD_ALPHA
            segment(buffer, matrix, route.x(i - 1), route.z(i - 1), route.x(i), route.z(i), half, originX, originZ, alpha)
        }
        val player = Minecraft.getInstance().player
        if (active && player != null && at < route.size) {
            segment(buffer, matrix, player.x, player.z, route.x(at), route.z(at), half, originX, originZ, AHEAD_ALPHA)
        }
    }

    private fun segment(buffer: VertexConsumer, matrix: Matrix4f, x1: Double, z1: Double, x2: Double, z2: Double, half: Double, originX: Int, originZ: Int, alpha: Float) {
        val length = hypot(x2 - x1, z2 - z1)
        if (length < 1e-6) return
        // Across the line, [half] each way.
        val nx = -(z2 - z1) / length * half
        val nz = (x2 - x1) / length * half
        val red = ((COLOUR shr 16) and 0xFF) / 255f
        val green = ((COLOUR shr 8) and 0xFF) / 255f
        val blue = (COLOUR and 0xFF) / 255f
        fun vertex(x: Double, z: Double) {
            buffer.addVertex(matrix, (x - originX).toFloat(), (z - originZ).toFloat(), 0f).setColor(red, green, blue, alpha)
        }
        vertex(x1 + nx, z1 + nz)
        vertex(x1 - nx, z1 - nz)
        vertex(x2 - nx, z2 - nz)
        vertex(x2 + nx, z2 + nz)
    }

    // ---- Helpers ----

    private var radiusField: java.lang.reflect.Field? = null

    /**
     * How many chunks out the server sends round you. The game's "effective" render distance is
     * only capped by the server in single player, so on a server this asks the connection what
     * the server said; failing that, your own render distance.
     */
    private fun serverReach(minecraft: Minecraft): Int {
        val own = minecraft.options.effectiveRenderDistance
        val server = try {
            val connection = minecraft.connection ?: return own
            val field = radiusField ?: connection.javaClass.getDeclaredField("serverChunkRadius").also { it.isAccessible = true; radiusField = it }
            field.getInt(connection)
        } catch (e: Exception) {
            0
        }
        return if (server > 0) minOf(own, server) else own
    }

    /** How many chunks within [radius] of the one you are in the server has not sent yet. */
    private fun missingAround(level: Level, chunkX: Int, chunkZ: Int, radius: Int): Int {
        var missing = 0
        for (x in chunkX - radius..chunkX + radius) {
            for (z in chunkZ - radius..chunkZ + radius) {
                if (!level.chunkSource.hasChunk(x, z)) missing++
            }
        }
        return missing
    }

    private fun cruiseY(level: Level): Double = when (level.dimension()) {
        Level.NETHER -> NETHER_CRUISE
        Level.END -> END_CRUISE
        else -> OVERWORLD_CRUISE
    }

    private fun wrap(degrees: Float): Float = ((degrees % 360f) + 540f) % 360f - 180f

    private const val LOG_TICKS = 100
    /** After rejoining, how long to let the world load before flying on, in ticks. */
    private const val RESUME_AFTER_TICKS = 100
    /** How long after a disconnect rejoining still carries on, in milliseconds. */
    private const val RESUME_WITHIN_MILLIS = 60 * 60_000L
    private const val SHORTEN_PASSES = 50
    /** The most runs moved together when shortening the route. */
    private const val CHAIN = 3
    /** How long the route is searched for something shorter, once the best way of laying it is picked. */
    private const val SEARCH_MILLIS = 30_000L
    private const val REPORT_MILLIS = 60_000L
    private const val PLAN_WAIT_TRIES = 40
    private const val PLAN_WAIT_MILLIS = 250L
    /** How near a route point counts as reached, in blocks. */
    private const val REACHED = 12.0
    /** The ghast's speed ridden forward and sideways at once, in blocks a second, for times. */
    private const val SPEED = 20.0
    /** A horse's speed setting times this is about how many blocks a second it runs. */
    private const val HORSE_BLOCKS_PER_SPEED = 43.17
    /** How long to look for a way on across the roof before giving up on a point, in ticks. */
    private const val BLOCKED_TICKS = 60
    /** How far left of the way it is going the view is turned, in degrees, for forward and left together. */
    private const val DIAGONAL = 45f
    /** How far the measured slant may stray from [DIAGONAL], in degrees. */
    private const val SLANT_RANGE = 30f
    /** How much of each new measure of the slant is taken. */
    private const val SLANT_GAIN = 0.2f
    /** How long the view must hold steady to measure the slant, in ticks. */
    private const val STEADY_TICKS = 20
    /** How little the view may turn in that time and still count as steady, in degrees. */
    private const val STEADY_DEGREES = 2f
    /** Below this many blocks in that time, it has gone too little to tell which way. */
    private const val MEASURE_DISTANCE = 4.0
    /** Turns smaller than this are let be, in degrees. */
    private const val DEAD_DEGREES = 0.5f
    /** How much of the turn still to make is made each tick. */
    private const val TURN_SHARE = 0.3f
    /** How far ahead along the line it aims, in blocks: far enough that it eases back onto it. */
    private const val LOOK_AHEAD = 64.0
    /** How far off its height it may drift before rising or sinking, in blocks. */
    private const val HEIGHT_SLACK = 3.0
    /** The lanes are tried shifted this many rows apart. */
    private const val PHASE_STEP = 3
    private const val TURN_PER_TICK = 6f
    private const val BORDER_MARGIN = 8.0
    /**
     * How far inside the round border the last loop goes, in blocks: the ghast is 4 wide and a
     * circle this big bends less than a block between points, so a little over half its width.
     */
    private const val LOOP_MARGIN = 3.0
    /** The loop's points, this far apart along it, in blocks. */
    private const val LOOP_STEP = 64.0
    /**
     * A chunk counts while any of it is inside the round border: its middle up to half a chunk's
     * diagonal past it. The server sends those too, so the route takes the border's edge whole.
     */
    private const val EDGE = 12.0
    private const val STUCK_SPEED = 0.03
    private const val STUCK_TICKS = 60
    private const val CLIMB_TICKS = 40
    /** Chunks round you still to come before it holds still for them. */
    private const val WAIT_FOR_CHUNKS = 6
    private const val OVERWORLD_CRUISE = 260.0
    // As high as the Nether lets a ghast go (8 under its top, y 247), well clear of what is built on
    // the roof; a horse keeps to the roof itself and has no height of its own.
    private const val NETHER_CRUISE = 260.0
    private const val END_CRUISE = 120.0
    private const val NETHER_ROOF = 128.0
    /** A border wider than this (in blocks), and the route would take far too long to work out. */
    private const val MAX_BORDER = 40_000.0
    /** The route's colour: a bright yellow, clear over land and sea. */
    private const val COLOUR = 0xFFE040
    private const val AHEAD_ALPHA = 0.9f
    private const val DONE_ALPHA = 0.3f
}
