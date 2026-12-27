package com.skystormer.skysstructuremap

import com.google.gson.JsonObject
import net.fabricmc.loader.api.FabricLoader
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Where add-ons plug in, inside this mod. Add-on mods call [api.StructureMapApi], never this: it
 * may change from one version to the next. A mod built on top of this one is an [Extension]. With no
 * add-on installed none of this does anything.
 */
object Addons {

    /** The name of the entrypoint an [Extension] is found by. */
    const val ENTRYPOINT = "skysstructuremap:extension"

    /** The mods built on this one, found by [load]. */
    var extensions: List<Extension> = emptyList()
        internal set

    /** Finds the [extensions]. First of all as the game starts: they have settings to be read too. */
    fun load() {
        extensions = FabricLoader.getInstance().getEntrypointContainers(ENTRYPOINT, Extension::class.java).mapNotNull { found ->
            try {
                found.entrypoint.also { names[it] = found.provider.metadata.name }
            } catch (e: Throwable) {
                Log.error("${found.provider.metadata.id} could not be added on: it may be made for another version of this mod", e)
                null
            }
        }
    }

    /** The mod [extension] is, as a person knows it; with a number where another before it is called the same, so no two share one. */
    fun nameOf(extension: Extension): String {
        val taken = HashSet<String>()
        var name = ""
        for (each in extensions + extension) {
            val plain = names[each] ?: each.javaClass.simpleName
            name = plain
            var number = 2
            while (!taken.add(name)) name = "$plain (${number++})"
            if (each === extension) break
        }
        return name
    }
    private val names = HashMap<Extension, String>()

    /** Asks every extension in turn; [what] is being done, for the log should one fail. */
    inline fun each(what: String, action: (Extension) -> Unit) {
        for (extension in extensions) HookErrors.step(what) { action(extension) }
    }

    /** What every extension answers, one after the other: nothing from one that fails, and all from the rest. */
    inline fun <T> gather(what: String, question: (Extension) -> List<T>): List<T> =
        if (extensions.isEmpty()) emptyList() else extensions.flatMap { HookErrors.ask(what, emptyList()) { question(it) } }

    /** The settings of every extension that could say them. One that fails halfway has none here, so what was saved of it stays. */
    fun settings(): JsonObject {
        val all = JsonObject()
        each("Saving an add-on's settings") { extension ->
            val own = JsonObject().also(extension::writeSettings)
            for ((name, value) in own.entrySet()) if (!all.has(name)) all.add(name, value)
        }
        return all
    }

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
