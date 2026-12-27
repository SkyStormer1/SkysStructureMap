package com.skystormer.skysstructuremap

import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps an error in one part of this mod to that part. What it draws runs inside the maps' own
 * drawing, and the rest inside the game's tick, where an error nobody catches ends the game: on the
 * minimap, again right after each join.
 */
object HookErrors {

    private val off = ConcurrentHashMap.newKeySet<String>()
    private val logged = ConcurrentHashMap.newKeySet<String>()

    /** Whether [feature] failed, and is off until the next world is joined. */
    fun isOff(feature: String): Boolean = feature in off

    /** Everything is tried again. On leaving a world. */
    fun clear() = off.clear()

    /** Runs [action], part of drawing [feature]; [otherwise] when it fails, now and until the next world is joined. */
    inline fun <T> guard(feature: String, otherwise: T, action: () -> T): T {
        if (isOff(feature)) return otherwise
        return try {
            action()
        } catch (e: Throwable) {
            failed(feature, e)
            otherwise
        }
    }

    inline fun guard(feature: String, action: () -> Unit) = guard(feature, Unit, action)

    /** Runs [action], something done every tick or on leaving: tried again the next time, its error logged once. */
    inline fun step(what: String, action: () -> Unit) {
        try {
            action()
        } catch (e: Throwable) {
            log("$what failed", e)
        }
    }

    /** The answer of [action], asked while drawing or at any time: [otherwise] when it fails, asked again the next time. */
    inline fun <T> ask(what: String, otherwise: T, action: () -> T): T = try {
        action()
    } catch (e: Throwable) {
        log("$what failed", e)
        otherwise
    }

    @PublishedApi
    internal fun failed(feature: String, e: Throwable) {
        if (!off.add(feature)) return
        if (log("Could not draw $feature; it is off until you join again", e)) {
            Menus.tell("Sky's Structure Map could not draw $feature, and leaves it off until you join again; see the log")
        }
    }

    /** Whether it was logged: only the first of its kind is. */
    @PublishedApi
    internal fun log(what: String, e: Throwable): Boolean = logged.add(what).also { if (it) Log.error("$what (logged once)", e) }
}
