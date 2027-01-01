package dev.gaphunter.mermaidcompanion.problems

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.export.BatchExportAction
import dev.gaphunter.mermaidcompanion.export.DiagramExporter
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import java.util.concurrent.atomic.AtomicBoolean

/** Pro: "Check Mermaid Diagrams", on the selection in the Project view and on the whole project anywhere else. */
class CheckDiagramsAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val selection = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)
        e.presentation.isEnabledAndVisible = e.project != null && !(e.isFromContextMenu && selection.isNullOrEmpty())
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selection = if (e.isFromContextMenu) e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList().orEmpty() else null
        project.service<DiagramCheckRunner>().check(selection)
    }
}

/** Runs one check at a time and hands its result to the list. */
@Service(Service.Level.PROJECT)
class DiagramCheckRunner(private val project: Project) {
    private val running = AtomicBoolean()

    /** What the last check looked at, for "Check Again"; null is the whole project. */
    private var last: List<VirtualFile>? = null

    internal var newDrawer: () -> DiagramCheck.Drawer? = { hiddenPage() }
    internal var show: (DiagramCheck.Report, List<String>) -> Unit = { report, notRead -> DiagramProblemsWindow.show(project, report, notRead) }

    fun checkAgain() = check(last)

    /** Checks the files in [selection] and under it, or the whole project when it is null. The open editors' text counts. */
    fun check(selection: List<VirtualFile>?) {
        if (!ProGate.isOpen()) {
            CheckLicense.requestLicense("Checking every diagram of a project is part of Mermaid Companion Pro.")
            return
        }
        if (!DiagramRenderer.isSupported()) {
            tell("Diagrams can't be checked: this IDE build doesn't support JCEF.", NotificationType.WARNING)
            return
        }
        if (!running.compareAndSet(false, true)) {
            tell("The diagrams are being checked already.", NotificationType.INFORMATION)
            return
        }
        last = selection
        object : Task.Backgroundable(project, "Checking Mermaid diagrams", true) {
            override fun run(indicator: ProgressIndicator) {
                val found = ReadAction.nonBlocking<BatchExportAction.Companion.Collected> {
                    BatchExportAction.collect(project, selection?.filter { it.isValid } ?: roots())
                }.wrapProgress(indicator).expireWith(project).executeSynchronously()
                val diagrams = DiagramCheck.diagrams(found.sources)
                if (diagrams.isEmpty() && found.tooLarge.isEmpty()) {
                    tell("No Mermaid diagrams found.", NotificationType.INFORMATION)
                    return
                }
                indicator.isIndeterminate = false
                val report = DiagramCheck.run(diagrams, isCanceled = { indicator.isCanceled }, progress = { i ->
                    indicator.fraction = i.toDouble() / diagrams.size
                    indicator.text2 = diagrams[i].file.fileName.toString()
                }, newDrawer = { newDrawer() })
                thisLogger().info("Mermaid Companion: ${report.checked} diagrams checked, ${report.problems.size} can't be drawn, ${report.left} left")
                ApplicationManager.getApplication().invokeLater({ show(report, found.tooLarge) }, project.disposed)
            }

            override fun onFinished() = running.set(false)
        }.queue()
    }

    private fun roots(): List<VirtualFile> =
        ProjectRootManager.getInstance(project).contentRoots.toList().ifEmpty { listOfNotNull(project.guessProjectDir()) }

    /** The preview page, hidden. Created and closed on the UI thread, like any other browser of the IDE. */
    private fun hiddenPage(): DiagramCheck.Drawer? {
        var page: DiagramRenderer? = null
        ApplicationManager.getApplication().invokeAndWait {
            if (!project.isDisposed) {
                page = try {
                    DiagramRenderer(project, project)
                } catch (e: RuntimeException) {
                    thisLogger().warn("Mermaid Companion: check: the hidden preview couldn't be created", e)
                    null
                }
            }
        }
        val renderer = page ?: return null
        return object : DiagramCheck.Drawer, DiagramExporter by renderer {
            override fun awaitReady(): Boolean = renderer.awaitReady(30)
            override fun close() = ApplicationManager.getApplication().invokeLater { Disposer.dispose(renderer) }
        }
    }

    private fun tell(content: String, type: NotificationType) = ApplicationManager.getApplication().invokeLater({
        NotificationGroupManager.getInstance().getNotificationGroup("Mermaid Companion")
            .createNotification("Mermaid Companion", content, type).notify(project)
    }, project.disposed)
}
