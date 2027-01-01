package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import java.io.IOException
import java.nio.file.Files

/**
 * Pro, Tools menu: saves `check_mermaid_exports.py` in the project and opens it. The script compares the same
 * fingerprints as [StaleExportNotice] with Python alone, so a CI job needs neither Node nor an IDE.
 */
class AddExportCheckAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        if (!ProGate.isOpen()) return CheckLicense.requestLicense("Checking exports in CI is part of Mermaid Companion Pro.")
        // Spread on purpose: 2024.3 only has the vararg constructor (see MermaidPreviewFileEditor.save).
        val descriptor = FileSaverDescriptor(
            "Add Mermaid Export Check", "A script that fails when an exported diagram is behind its source. It needs only Python 3.", *arrayOf("py"),
        )
        val projectDir = project.guessProjectDir()
        val target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(projectDir?.takeIf { it.isInLocalFileSystem }?.toNioPath(), FILE_NAME)?.file?.toPath() ?: return
        try {
            Files.write(target, script())
        } catch (e: IOException) {
            return Messages.showErrorDialog(project, "Couldn't write ${target.fileName}: ${e.message}", "Add Mermaid Export Check")
        }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)?.let { OpenFileDescriptor(project, it).navigate(true) }
    }

    companion object {
        const val FILE_NAME = "check_mermaid_exports.py"

        /** With the line breaks a Linux runner expects, whatever system the plugin was built on. */
        internal fun script(): ByteArray {
            val text = requireNotNull(AddExportCheckAction::class.java.getResourceAsStream("/ci/$FILE_NAME")) { "$FILE_NAME is not in the plugin" }
                .use { String(it.readAllBytes(), Charsets.UTF_8) }
            return text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
        }
    }
}
