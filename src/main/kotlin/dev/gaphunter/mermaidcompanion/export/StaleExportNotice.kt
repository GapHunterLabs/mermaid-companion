package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.util.concurrency.AppExecutorUtil
import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportCheck
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.function.Function
import javax.swing.JComponent

/**
 * Pro: a line on top of a diagram whose exports were drawn from an earlier version of it, with a link that exports
 * them again. It compares the saved file, not what is being typed, and says nothing about an export that carries no
 * fingerprint.
 */
class StaleExportNotice : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        val source = savedSource(file) ?: return null
        val stale = ExportCheck.stale(source.dir, source.name, source.text)
        if (stale.isEmpty() || file.getUserData(HIDDEN_FOR) == ExportStamp.of(source.text)) return null
        val wait = waitForExports(project, file)
        if (wait > 0) {
            AppExecutorUtil.getAppScheduledExecutorService().schedule({ lookAgain(project, file) }, wait, TimeUnit.MILLISECONDS)
            return null
        }
        return Function { editor -> panel(project, file, editor, source, stale.map { it.file }) }
    }

    private fun panel(project: Project, file: VirtualFile, editor: FileEditor, source: BatchExport.Source, stale: List<Path>): EditorNotificationPanel {
        val panel = EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning)
        panel.text = message(stale.map { it.fileName.toString() })
        panel.createActionLabel("Export again") {
            FileDocumentManager.getInstance().getCachedDocument(file)?.let { FileDocumentManager.getInstance().saveDocument(it) }
            BatchExportAction.exportAgain(project, savedSource(file) ?: source, stale.toSet())
        }
        panel.createActionLabel("Hide") {
            // Until the diagram changes again.
            file.putUserData(HIDDEN_FOR, ExportStamp.of(source.text))
            EditorNotifications.getInstance(project).updateNotifications(file)
        }
        return panel
    }

    companion object {
        private val HIDDEN_FOR = Key.create<String>("dev.gaphunter.mermaidcompanion.staleExports.hiddenFor")

        /** How long Export on Save may take to write the exports of a file just saved. */
        @Volatile
        internal var exportsTakeMs = 10_000L

        /**
         * Right after a save, Export on Save is still writing the exports: the line would only flash. It is shown if
         * they don't arrive. Zero when there is nothing to wait for.
         */
        private fun waitForExports(project: Project, file: VirtualFile): Long {
            if (project.service<AutoSyncSettings>().enabledFormats(file.url).isEmpty()) return 0
            val age = System.currentTimeMillis() - file.timeStamp
            return if (age in 0 until exportsTakeMs) exportsTakeMs - age else 0
        }

        internal fun lookAgain(project: Project, file: VirtualFile) {
            if (!project.isDisposed && file.isValid) EditorNotifications.getInstance(project).updateNotifications(file)
        }

        internal fun concerns(name: String): Boolean = MermaidFileDetector.isMermaidFile(name) || BatchExport.isMarkdown(name)

        internal fun message(names: List<String>): String = when (names.size) {
            1 -> "${names[0]} was exported from an earlier version of this diagram."
            2 -> "${names[0]} and ${names[1]} were exported from an earlier version of this file."
            else -> "${names[0]} and ${names.size - 1} more files were exported from an earlier version of this file."
        }

        /** The file as it is on disk, or null when it has no exports to compare: not a diagram, not local, too big, no license. */
        internal fun savedSource(file: VirtualFile): BatchExport.Source? {
            if (!concerns(file.name) || !file.isValid || file.isDirectory || !file.isInLocalFileSystem) return null
            if (file.length > BatchExport.MAX_FILE_BYTES || !ProGate.isOpen()) return null
            val dir = file.parent?.toNioPath() ?: return null
            return BatchExport.Source(dir, file.name, LoadTextUtil.loadText(file).toString())
        }
    }
}

/** Looks again when a diagram or one of its exports changes on disk: a save, an export, a switch of branch. */
class StaleExportListener : BulkFileListener {

    override fun after(events: List<VFileEvent>) {
        val folders = HashSet<String>()
        for (event in events) {
            val name = event.path.substringAfterLast('/')
            if (StaleExportNotice.concerns(name) || name.endsWith(".svg", ignoreCase = true) || name.endsWith(".png", ignoreCase = true)) {
                folders += event.path.substringBeforeLast('/', "")
            }
        }
        if (folders.isEmpty()) return
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            for (file in FileEditorManager.getInstance(project).openFiles) {
                if (file.parent?.path in folders && StaleExportNotice.concerns(file.name)) StaleExportNotice.lookAgain(project, file)
            }
        }
    }
}
