package dev.gaphunter.mermaidcompanion.export

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.MermaidPreviewFileEditor
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportCheck
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ProjectExports
import dev.gaphunter.mermaidcompanion.sync.SyncWriter
import java.nio.file.Files
import java.nio.file.Path

/**
 * Pro: which formats each diagram exports on save, and the export itself when no Preview of the diagram is up to do
 * it. It draws with the hidden renderer, one diagram at a time, and only what its fingerprint says is behind: a save
 * that doesn't change the diagram starts no browser. A diagram that doesn't render leaves its exports as they are,
 * and the line on top of it says so.
 */
@Service(Service.Level.PROJECT)
class ExportOnSave(private val project: Project) : Disposable {
    /** The last text saved of each file that waits for its turn; guarded by itself, like [working]. */
    private val waiting = LinkedHashMap<VirtualFile, String>()
    private var working = false

    /** What each file was last told, so that the same problem isn't repeated on every save. */
    private val told = HashMap<VirtualFile, String>()

    /** Creates what draws the diagrams, or says why it can't; replaced in tests. */
    internal var newExporter: () -> DiagramExporter? = ::hiddenRenderer

    fun formats(file: VirtualFile): Set<ExportFormat> =
        project.service<AutoSyncSettings>().enabledFormats(file.url) + project.service<ProjectExports>().formatsFor(file)

    /**
     * Why [target] isn't written, or null when it can be. Whoever turns a format on for a file is asked before an
     * image that was there is overwritten; the project's profile asks nobody, so it only replaces exports of ours.
     */
    fun refusal(file: VirtualFile, format: ExportFormat, target: Path): String? {
        SyncWriter.conflictingSource(target, file.name, format)?.let {
            return "$it exports to ${target.fileName} too. Rename one of the two to keep Export on Save writing it."
        }
        if (project.service<AutoSyncSettings>().isEnabled(file.url, format) || !Files.exists(target) || ExportCheck.stampOf(target, format) != null) return null
        return "${target.fileName} doesn't say that Mermaid Companion exported it, so it wasn't overwritten. " +
            "To keep it up to date from now on, export it once with Export Mermaid Diagrams."
    }

    /** [file] was saved with [text] and no Preview exports it. */
    fun onSaved(file: VirtualFile, text: String) {
        synchronized(waiting) {
            waiting[file] = text
            if (working) return
            working = true
        }
        ApplicationManager.getApplication().executeOnPooledThread(::work)
    }

    private fun work() {
        var exporter: DiagramExporter? = null
        try {
            while (true) {
                val (file, text) = synchronized(waiting) {
                    val next = if (project.isDisposed) null else waiting.entries.firstOrNull()?.toPair()
                    if (next == null) working = false else waiting.remove(next.first)
                    next
                } ?: return
                try {
                    export(file, text) { exporter ?: newExporter().also { exporter = it } }
                } catch (e: RuntimeException) {
                    // One diagram that can't be exported doesn't stop the others.
                    thisLogger().warn("Mermaid Companion: export on save failed", e)
                }
            }
        } finally {
            (exporter as? Disposable)?.let { Disposer.dispose(it) }
        }
    }

    private fun export(file: VirtualFile, text: String, exporter: () -> DiagramExporter?) {
        val dir = file.parent?.toNioPath() ?: return
        if (!ProGate.isOpen() || text.length > BatchExport.MAX_FILE_BYTES) return
        val current = ExportCheck.check(dir, file.name, text).filter { it.state == ExportCheck.State.CURRENT }.map { it.file }.toSet()
        val problems = LinkedHashSet<String>()
        val targets = formats(file).mapNotNullTo(LinkedHashSet()) { format ->
            val target = SyncWriter.targetFor(dir, file.name, format)?.takeIf { it !in current } ?: return@mapNotNullTo null
            val refusal = refusal(file, format, target)
            if (refusal != null) problems += refusal
            target.takeIf { refusal == null }
        }
        if (targets.isNotEmpty()) {
            val plan = BatchExport.planAgain(BatchExport.Source(dir, file.name, text), targets)
            val summary = BatchExport.run(plan, exporter() ?: return, isCanceled = { project.isDisposed || !ProGate.isOpen() })
            problems += summary.notWritten
            thisLogger().info("Mermaid Companion: export on save without a preview: ${summary.written} written, ${summary.failures.size} failed")
            BatchExportAction.tellTheIde(plan)
        }
        tell(file, problems.joinToString(" "))
    }

    private fun tell(file: VirtualFile, problem: String) {
        val before = if (problem.isEmpty()) told.remove(file) else told.put(file, problem)
        if (problem.isNotEmpty() && problem != before) notify(problem)
    }

    private fun notify(text: String) = ApplicationManager.getApplication().invokeLater({
        NotificationGroupManager.getInstance().getNotificationGroup("Mermaid Companion")
            .createNotification("Mermaid Companion", text, NotificationType.WARNING).notify(project)
    }, project.disposed)

    private fun hiddenRenderer(): DiagramExporter? {
        if (!DiagramRenderer.isSupported()) return null.also { notify("Exports can't be updated on save: this IDE build doesn't support JCEF.") }
        var renderer: DiagramRenderer? = null
        ApplicationManager.getApplication().invokeAndWait {
            if (!project.isDisposed) renderer = BatchExportAction.startRenderer(project) { DiagramRenderer(project, this) }
        }
        return renderer?.takeIf {
            it.awaitReady(30).also { ready ->
                if (!ready) {
                    Disposer.dispose(it)
                    notify("Exports weren't updated: the hidden preview didn't start.")
                }
            }
        }
    }

    override fun dispose() = synchronized(waiting) { waiting.clear() }
}

/** Every save of a diagram that exports on save and has no Preview up. */
class ExportOnSaveListener : FileDocumentManagerListener {
    override fun beforeDocumentSaving(document: Document) {
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        if (!MermaidFileDetector.isMermaidFile(file.name) || !file.isInLocalFileSystem) return
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed || !ProGate.isOpen()) continue
            val service = project.service<ExportOnSave>()
            if (service.formats(file).isEmpty() || previewIsUp(project, file)) continue
            // After the save has been handed off, never inside it, like the Preview does.
            ApplicationManager.getApplication().invokeLater({ service.onSaved(file, document.text) }, project.disposed)
        }
    }

    private fun previewIsUp(project: Project, file: VirtualFile): Boolean =
        FileEditorManager.getInstance(project).getAllEditors(file).any { it is MermaidPreviewFileEditor && it.exportsOnSave }
}
