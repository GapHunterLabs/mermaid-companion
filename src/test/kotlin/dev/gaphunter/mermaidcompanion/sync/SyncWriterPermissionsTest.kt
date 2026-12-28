package dev.gaphunter.mermaidcompanion.sync

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * The permissions of an export on Linux and macOS. The bytes go to a temporary file that is then moved over the
 * export, so the export takes the temporary file's permissions: a new one must get what any new file in its folder
 * gets, and a rewritten one must keep what it had. Skipped where the file system has no POSIX permissions.
 */
class SyncWriterPermissionsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dir: Path get() = folder.root.toPath()

    @Before
    fun posixOnly() {
        assumeTrue("POSIX permissions", FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
    }

    private fun mode(path: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

    @Test
    fun `a new export gets the permissions of any new file in its folder`() {
        val reference = Files.createFile(dir.resolve("reference.txt"))
        val target = dir.resolve("order-flow.svg")

        assertEquals(WriteResult.Written(target), SyncWriter.write(target, "<svg/>".toByteArray()))
        assertEquals(mode(reference), mode(target))
    }

    @Test
    fun `a rewritten export keeps the permissions it had`() {
        for (before in listOf("rw-r-----", "rw-rw-r--", "rwxr-xr-x", "r--r--r--")) {
            val target = dir.resolve("export-$before.svg")
            Files.writeString(target, "<svg>old</svg>")
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString(before))

            assertEquals(before, WriteResult.Written(target), SyncWriter.write(target, "<svg>new</svg>".toByteArray()))
            assertEquals(before, before, mode(target))
            assertEquals(before, "<svg>new</svg>", Files.readString(target))
        }
    }

    @Test
    fun `an unchanged export keeps its permissions too`() {
        val target = dir.resolve("order-flow.svg")
        Files.writeString(target, "<svg/>")
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r-----"))

        assertEquals(WriteResult.Unchanged(target), SyncWriter.write(target, "<svg/>".toByteArray()))
        assertEquals("rw-r-----", mode(target))
    }
}
