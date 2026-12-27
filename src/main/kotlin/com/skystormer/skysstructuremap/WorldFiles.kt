package com.skystormer.skysstructuremap

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** What this mod's files for a server or a world on this computer are named after. */
object WorldFiles {

    fun ofServer(address: String): String = safe(address)

    /**
     * The key of the world on this computer in the save folder [folder]. By its folder and not its
     * name in the list, which two worlds can share. A name with anything no file name here keeps
     * gets a few digits of its own, or `世界` and `生存` would both be `__`, and `New World` and `New_World` the same. So
     * does one that ends in a dot and a word, as what is kept beside another's structures does: `Castle.borders`'s would be the
     * borders of `Castle`. Any word, as which ones add-ons use changes with the add-ons, and a world's key must not.
     */
    fun ofSave(folder: String): String {
        val plain = safe(folder)
        val lost = folder.any { !SAFE.matches(it.toString()) } || ENDS_IN_WORD.containsMatchIn(plain)
        return "singleplayer-$plain" + if (lost) "-%08x".format(folder.hashCode()) else ""
    }

    /** What [ofSave] was before it went by the folder: the world's name in the list. */
    fun ofSaveBefore(name: String): String = "singleplayer-${safe(name)}"

    /**
     * Gives the world with [key] the files kept in [folder] under its name in the list ([before]),
     * once: when it has none, and no other world of [saves] (their folders' names) goes by that key.
     * Another's are left alone: which of the two a structure in them is from is not known.
     */
    fun takeOver(folder: Path, key: String, before: String, saves: List<String>) {
        val old = folder.resolve("$before.json")
        if (key == before || Files.exists(folder.resolve("$key.json")) || !Files.isDirectory(folder)) return
        // By their folders with and without the digits: a world called as another's folder never gets that one's.
        val others = saves.filter { ofSave(it) != key }.flatMap { listOf(ofSave(it), ofSaveBefore(it)) }
        // (Without structures yet there can still be a border.)
        if (before in others || endsBeside.replace(before, "").let { it != before && it in others }) {
            if (Files.exists(old)) Log.info("{} stays with the world whose folder has that name; this one starts its own, {}.json", old, key)
            return
        }
        // What this mod keeps beside it goes along. Not all that starts the same: `Test.21.json` is a world's called Test.21.
        val longer = others.filter { it.startsWith("$before.") }
        val beside = beside
        val files = Files.list(folder).use { all ->
            all.filter { Files.isRegularFile(it) && (it == old || beside.matches(it.name.removePrefix(before)) && it.name.startsWith("$before.") && longer.none { other -> it.name.startsWith("$other.") }) }.toList()
        }
        if (files.isEmpty()) return
        // The structures last: until they are there, this is tried again.
        for (file in files.sortedBy { it == old }) {
            val to = folder.resolve(key + file.name.removePrefix(before))
            // One kept beside it that is there already must not keep the structures from coming.
            if (file == old || !Files.exists(to)) Files.move(file, to)
        }
        Log.info("Took over {} file(s) kept as {} for this world, now {}", files.size, before, key)
    }

    /** How the names of the files kept beside a world's structures go on after its key; `sync` is an add-on's. */
    private val besideNames get() = (listOf("borders", "sync") + Addons.gather("Naming an add-on's files") { it.fileNames }).joinToString("|")
    private val beside get() = Regex("""\.(($besideNames)\.)?(json|bin)""")
    private val endsBeside get() = Regex("""\.($besideNames)$""", RegexOption.IGNORE_CASE)

    private val ENDS_IN_WORD = Regex("""\.[a-z][a-z-]*$""", RegexOption.IGNORE_CASE)

    private val SAFE = Regex("[A-Za-z0-9._-]")
    private val UNSAFE = Regex("[^A-Za-z0-9._-]")

    fun safe(text: String): String = text.replace(UNSAFE, "_").ifEmpty { "_" }
}
