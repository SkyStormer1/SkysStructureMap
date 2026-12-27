package com.skystormer.skysstructuremap

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.name

/**
 * Writing a file so that a crash or a full disk part-way through never leaves it half written: the
 * new contents go to a file beside it, which is then moved over it in one step.
 */
object SafeFiles {

    /** Saves [bytes] as [path], putting the file in place in up to [tries] tries: once will do for a save that is tried again later anyway. */
    fun write(path: Path, bytes: ByteArray, tries: Int = MOVE_TRIES) {
        Files.createDirectories(path.parent)
        val temporary = path.resolveSibling(path.fileName.toString() + ".tmp")
        FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) out.write(buffer)
            // On the disk before it takes the old one's place, or a power cut could leave neither.
            out.force(true)
        }
        patiently(tries) { move(temporary, path) }
    }

    /** [action], tried again for a moment: Windows refuses while something else has the file open (a virus scanner, a backup). */
    fun <T> patiently(tries: Int = MOVE_TRIES, action: () -> T): T {
        for (i in 1 until tries) try { return action() } catch (e: IOException) { Thread.sleep(MOVE_WAIT) }
        return action()
    }

    private fun move(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun writeString(path: Path, text: String, tries: Int = MOVE_TRIES) = write(path, text.toByteArray(Charsets.UTF_8), tries)

    /**
     * Copies [path] beside itself, named for when, so nothing in it is lost once it is written over.
     * Answers the copy (an earlier one, when that holds the same), or null when it could not be made:
     * then the file must not be written over.
     */
    fun keepAside(path: Path): Path? = try {
        val beginning = "${path.fileName}.unreadable-"
        val earlier = Files.list(path.toAbsolutePath().parent).use { all -> all.filter { it.name.startsWith(beginning) }.toList() }
            .firstOrNull { Files.mismatch(it, path) == -1L }
        earlier ?: path.resolveSibling(beginning + System.currentTimeMillis()).also {
            Files.copy(path, it)
            Log.warn("Kept a copy of {} as {}", path.fileName, it.fileName)
        }
    } catch (e: Exception) {
        Log.error("Could not keep a copy of $path", e)
        null
    }

    private const val MOVE_TRIES = 5
    private const val MOVE_WAIT = 100L
}
