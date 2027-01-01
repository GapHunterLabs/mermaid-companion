package dev.gaphunter.mermaidcompanion.export

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.ui.components.JBCheckBox
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import java.nio.file.Path
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Pro, Project view and Tools menu: "Export Mermaid Diagrams..." on files or folders. Runs in the background with
 * progress and cancel; ends with one notification that counts what was written, what was already up to date and
 * what failed, by file and line.
 */
class BatchExportAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && !e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY).isNullOrEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList().orEmpty()
        if (!ProGate.isOpen()) {
            CheckLicense.requestLicense("Exporting many diagrams at once is part of Mermaid Companion Pro.")
            return
        }
        if (!DiagramRenderer.isSupported()) {
            notify(project, "Diagrams can't be exported: this IDE build doesn't support JCEF.", NotificationType.WARNING)
            return
        }
        val dialog = OptionsDialog(project)
        if (!dialog.showAndGet()) return
        val options = dialog.options()
        FileDocumentManager.getInstance().saveAllDocuments()
        // Walking folders and loading documents takes a while in a big selection: off the UI thread, in a read action
        // that steps aside for a write (typing, say) and starts again, and that the progress bar can cancel.
        object : Task.Backgroundable(project, "Finding Mermaid diagrams", true) {
            private var found: Collected? = null

            override fun run(indicator: ProgressIndicator) {
                found = ReadAction.nonBlocking<Collected> { collect(project, selection) }
                    .wrapProgress(indicator)
                    .expireWith(project)
                    .executeSynchronously()
            }

            override fun onSuccess() {
                found?.let { export(project, it, options) }
            }
        }.queue()
    }

    /** Runs on the UI thread once the files are found: plans the export, then renders it in the background. */
    private fun export(project: Project, found: Collected, options: BatchExport.Options) {
        val leftOut = BatchExport.tooLargeNote(found.tooLarge)
        if (found.sources.isEmpty()) {
            notify(project, "No Mermaid files or Markdown files with ```mermaid blocks in the selection.$leftOut", NotificationType.INFORMATION)
            return
        }
        val plan = BatchExport.plan(found.sources, options)
        if (plan.jobs.isEmpty()) {
            notify(project, "No diagrams to export in the selection.$leftOut", NotificationType.INFORMATION)
            return
        }
        run(project, plan, leftOut, found.tooLarge.isNotEmpty())
    }

    private fun run(project: Project, plan: BatchExport.Plan, leftOut: String, incomplete: Boolean) {
        val renderer = startRenderer(project) { DiagramRenderer(project, project) } ?: return
        object : Task.Backgroundable(project, "Exporting Mermaid diagrams", true) {
            override fun run(indicator: ProgressIndicator) {
                if (!renderer.awaitReady(30)) {
                    com.intellij.openapi.diagnostic.Logger.getInstance(BatchExportAction::class.java)
                        .warn("Mermaid Companion: batch export: the hidden preview didn't start within 30 s")
                    notify(project, "Diagrams can't be exported: the hidden preview didn't start.", NotificationType.WARNING)
                    return
                }
                indicator.isIndeterminate = false
                val summary = BatchExport.run(plan, renderer, isCanceled = { indicator.isCanceled }) { i ->
                    indicator.fraction = i.toDouble() / plan.jobs.size
                    indicator.text2 = plan.jobs[i].origin
                }
                tellTheIde(plan)
                com.intellij.openapi.diagnostic.Logger.getInstance(BatchExportAction::class.java).info(
                    "Mermaid Companion: batch export: ${summary.written} written, ${summary.unchanged} unchanged, ${summary.failures.size} failed",
                )
                val type = if (summary.failures.isEmpty() && !incomplete) NotificationType.INFORMATION else NotificationType.WARNING
                notify(project, message(summary, indicator.isCanceled) + leftOut, type)
            }

            override fun onFinished() {
                Disposer.dispose(renderer)
            }
        }.queue()
    }

    private fun message(s: BatchExport.Summary, canceled: Boolean): String = buildString {
        append(if (canceled) "Export canceled. " else "Export done. ")
        append("${s.written} written, ${s.unchanged} already up to date")
        if (s.failures.isNotEmpty()) append(", ${s.failures.size} failed:<br>" + s.failures.take(10).joinToString("<br>") { escape(it) })
        if (s.failures.size > 10) append("<br>and ${s.failures.size - 10} more")
        if (s.cut > 0) append("<br>${s.cut} diagram(s) left out: at most ${BatchExport.MAX_DIAGRAMS} per export.")
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


    private class OptionsDialog(project: Project) : DialogWrapper(project) {
        // The choices of the last export, remembered IDE-wide (SVG only the first time).
        private val svg = JBCheckBox("SVG", BatchExportChoices.svg)
        private val png = JBCheckBox("PNG", BatchExportChoices.png)
        private val copies = JBCheckBox("Markdown copies with images (<file>.rendered.md)", BatchExportChoices.markdownCopies)

        init {
            title = "Export Mermaid Diagrams"
            init()
        }

        override fun doOKAction() {
            BatchExportChoices.svg = svg.isSelected
            BatchExportChoices.png = png.isSelected
            BatchExportChoices.markdownCopies = copies.isSelected
            super.doOKAction()
        }

        fun options() = BatchExport.Options(
            buildSet {
                if (svg.isSelected) add(ExportFormat.SVG)
                if (png.isSelected) add(ExportFormat.PNG)
            },
            copies.isSelected,
        )

        override fun createCenterPanel(): JComponent = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(JLabel("Each .mmd file exports next to itself; each ```mermaid block of a Markdown file as <file>-mermaid-<n>."))
            add(svg)
            add(png)
            add(copies)
        }

        override fun doValidate(): com.intellij.openapi.ui.ValidationInfo? =
            if (!svg.isSelected && !png.isSelected && !copies.isSelected) com.intellij.openapi.ui.ValidationInfo("Choose at least one", svg) else null
    }

    companion object {
        /** The files a batch export found: those it exports, and the names of those it left out for their size. */
        internal class Collected(val sources: List<BatchExport.Source>, val tooLarge: List<String>)

        /** Mermaid and Markdown files in the selection, folders walked; excluded and ignored folders are skipped. */
        internal fun collect(project: Project, selection: List<VirtualFile>): Collected {
            val index = ProjectFileIndex.getInstance(project)
            val out = LinkedHashMap<String, BatchExport.Source>()
            val tooLarge = LinkedHashMap<String, String>()
            for (root in selection) {
                VfsUtilCore.visitChildrenRecursively(root, object : VirtualFileVisitor<Unit>() {
                    override fun visitFile(file: VirtualFile): Boolean {
                        ProgressManager.checkCanceled()
                        if (file.isDirectory) return file == root || !(index.isExcluded(file) || index.isUnderIgnored(file))
                        when (BatchExport.pick(file.name, file.isInLocalFileSystem) { file.length }) {
                            BatchExport.Pick.SKIP -> Unit
                            BatchExport.Pick.TOO_LARGE -> tooLarge.putIfAbsent(file.path, file.name)
                            BatchExport.Pick.EXPORT -> {
                                val text = FileDocumentManager.getInstance().getDocument(file)?.text ?: return true
                                val dir = file.parent?.toNioPath() ?: return true
                                out.putIfAbsent(file.path, BatchExport.Source(dir, file.name, text))
                            }
                        }
                        return true
                    }
                })
            }
            return Collected(out.values.toList(), tooLarge.values.toList())
        }

        /** Exports only [files], exports of [source] that exist already, with progress and one notification at the end. */
        internal fun exportAgain(project: Project, source: BatchExport.Source, files: Set<java.nio.file.Path>) {
            if (!ProGate.isOpen()) {
                CheckLicense.requestLicense("Keeping exports up to date is part of Mermaid Companion Pro.")
                return
            }
            if (!DiagramRenderer.isSupported()) {
                notify(project, "Diagrams can't be exported: this IDE build doesn't support JCEF.", NotificationType.WARNING)
                return
            }
            BatchExportAction().run(project, BatchExport.planAgain(source, files), "", false)
        }

        /** The files were written outside the IDE's file system: it looks at their folders again. */
        internal fun tellTheIde(plan: BatchExport.Plan) {
            val dirs = (plan.jobs.flatMap { it.targets.values } + plan.markdownCopies.keys).mapNotNull { it.parent }.toSet()
            LocalFileSystem.getInstance().refreshNioFiles(dirs, true, false, null)
        }

        const val CANT_CREATE = "Diagrams can't be exported: the hidden preview couldn't be created."

        /** The hidden renderer, or null after logging and telling the user why it couldn't be built (never a silent stop). */
        internal fun <T> startRenderer(project: Project, create: () -> T): T? = try {
            create()
        } catch (e: RuntimeException) {
            com.intellij.openapi.diagnostic.Logger.getInstance(BatchExportAction::class.java)
                .warn("Mermaid Companion: batch export: the hidden preview couldn't be created", e)
            notify(project, CANT_CREATE, NotificationType.WARNING)
            null
        }

        private fun notify(project: Project, content: String, type: NotificationType) {
            ApplicationManager.getApplication().invokeLater {
                NotificationGroupManager.getInstance().getNotificationGroup("Mermaid Companion").createNotification("Mermaid Companion", content, type).notify(project)
            }
        }
    }
}

/** The last choices of "Export Mermaid Diagrams", remembered IDE-wide. */
object BatchExportChoices {
    private const val PREFIX = "dev.gaphunter.mermaidcompanion.batch."
    private fun props() = com.intellij.ide.util.PropertiesComponent.getInstance()

    var svg: Boolean
        get() = props().getBoolean(PREFIX + "svg", true)
        set(value) = props().setValue(PREFIX + "svg", value, true)
    var png: Boolean
        get() = props().getBoolean(PREFIX + "png", false)
        set(value) = props().setValue(PREFIX + "png", value, false)
    var markdownCopies: Boolean
        get() = props().getBoolean(PREFIX + "markdownCopies", false)
        set(value) = props().setValue(PREFIX + "markdownCopies", value, false)
}
