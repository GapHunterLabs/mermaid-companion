package dev.gaphunter.mermaidcompanion.sync

import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.preview.ExportFiles
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFileAttributeView
import java.util.UUID

sealed interface WriteResult {
    data class Written(val path: Path) : WriteResult
    data class Unchanged(val path: Path) : WriteResult
    data class Failed(val message: String) : WriteResult
}

/**
 * Writes an export next to its source file: `order-flow.mmd` ->
 * `order-flow.svg`, the same name the manual export suggests. Only touches
 * the disk when the content actually changed (so an unchanged diagram leaves
 * the file, and version control, alone), and never leaves a half-written
 * file: the bytes go to a temp file in the same folder and are moved over
 * the target. The temp file is created like any new file of the folder, and
 * takes the permissions of the export it replaces, so on Linux and macOS a
 * new export is readable like its neighbors and a rewritten one keeps its
 * mode.
 */
object SyncWriter {

    /**
     * Another Mermaid file in the folder of [target] whose export is [target] too (`flow.mermaid` next to
     * `flow.mmd`), or null. Export on Save of either would overwrite the other's export, so it writes neither and
     * says why. Names are compared without regard to case, since the file systems of Windows and macOS ignore it.
     */
    fun conflictingSource(target: Path, sourceName: String, format: ExportFormat): String? {
        val dir = target.parent ?: return null
        val wanted = target.fileName.toString()
        return try {
            Files.newDirectoryStream(dir).use { entries ->
                entries.asSequence()
                    .filter { other ->
                        val name = other.fileName.toString()
                        name != sourceName && MermaidFileDetector.isMermaidFile(name) &&
                            ExportFiles.suggestedName(name, format.extension).equals(wanted, ignoreCase = true) &&
                            Files.isRegularFile(other)
                    }
                    .map { it.fileName.toString() }
                    .sorted()
                    .firstOrNull()
            }
        } catch (e: IOException) {
            null
        }
    }

    fun targetFor(sourceDir: Path, sourceName: String, format: ExportFormat): Path? {
        val name = ExportFiles.suggestedName(sourceName, format.extension)
        // A file name never carries a separator; if it somehow does, refuse
        // rather than write outside the source folder.
        if (name.contains('/') || name.contains('\\') || name == "." || name == "..") return null
        return sourceDir.resolve(name)
    }

    fun write(target: Path, bytes: ByteArray): WriteResult {
        return try {
            if (Files.isRegularFile(target) && Files.size(target) == bytes.size.toLong() && Files.readAllBytes(target).contentEquals(bytes)) {
                return WriteResult.Unchanged(target)
            }
            val parent = target.parent ?: return WriteResult.Failed("No folder to write ${target.fileName} into.")
            // Not createTempFile: on Linux and macOS it makes an owner-only file, and the move would keep that mode.
            val temp = parent.resolve(".mermaid-sync-${UUID.randomUUID()}.tmp")
            try {
                Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { it.write(bytes) }
                keepPermissions(target, temp)
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: AtomicMoveNotSupportedException) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
            WriteResult.Written(target)
        } catch (e: IOException) {
            WriteResult.Failed("Couldn't write ${target.fileName}: ${e.message}")
        }
    }

    /** The export being replaced keeps its POSIX permissions; without POSIX permissions there's nothing to copy. */
    private fun keepPermissions(target: Path, temp: Path) {
        if (!Files.isRegularFile(target)) return
        val view = Files.getFileAttributeView(target, PosixFileAttributeView::class.java) ?: return
        Files.setPosixFilePermissions(temp, view.readAttributes().permissions())
    }
}
