package com.skystormer.skysstructuremap

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Writing a file so that a crash or a full disk part-way through never leaves it half written: the
 * new contents go to a file beside it, which is then moved over it in one step.
 */
object SafeFiles {

    fun write(path: Path, bytes: ByteArray) {
        Files.createDirectories(path.parent)
        val temporary = path.resolveSibling(path.fileName.toString() + ".tmp")
        FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) out.write(buffer)
            // On the disk before it takes the old one's place, or a power cut could leave neither.
            out.force(true)
        }
        // Windows refuses while something else has the file open (a virus scanner, a backup): over in a moment.
        for (tries in 1..MOVE_TRIES) {
            try {
                return move(temporary, path)
            } catch (e: IOException) {
                if (tries == MOVE_TRIES) throw e
                Thread.sleep(MOVE_WAIT)
            }
        }
    }

    private fun move(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun writeString(path: Path, text: String) = write(path, text.toByteArray(Charsets.UTF_8))

    /**
     * Keeps a copy beside a file that could not be read, as `<name>.unreadable`, before the next save
     * goes over it; never over a copy kept before.
     */
    fun keepUnreadable(path: Path) {
        try {
            if (!Files.exists(path)) return
            var copy = path.resolveSibling("${path.fileName}.unreadable")
            var n = 1
            while (Files.exists(copy)) {
                if (Files.mismatch(copy, path) == -1L) return
                copy = path.resolveSibling("${path.fileName}.unreadable${++n}")
            }
            Files.copy(path, copy)
            Log.warn("{} could not be read; it is kept as {}", path, copy.fileName)
        } catch (e: Exception) {
            Log.error("Could not keep a copy of $path", e)
        }
    }

    private const val MOVE_TRIES = 5
    private const val MOVE_WAIT = 100L
}
