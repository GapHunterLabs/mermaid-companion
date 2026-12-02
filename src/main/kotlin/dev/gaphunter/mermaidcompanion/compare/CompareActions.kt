package dev.gaphunter.mermaidcompanion.compare

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate

internal const val PRO_REASON = "Comparing diagram versions is part of Mermaid Companion Pro."

internal fun mermaidFile(e: AnActionEvent): VirtualFile? =
    e.getData(CommonDataKeys.VIRTUAL_FILE)?.takeIf { !it.isDirectory && MermaidFileDetector.isMermaidFile(it.name) }

internal fun textOf(file: VirtualFile): String? =
    FileDocumentManager.getInstance().getDocument(file)?.text

internal fun notify(project: Project, content: String) =
    NotificationGroupManager.getInstance().getNotificationGroup("Mermaid Companion")
        .createNotification("Mermaid Companion", content, NotificationType.INFORMATION).notify(project)

/** Two Mermaid files selected together (Project view), in the order the view lists them. */
internal fun selectedPair(e: AnActionEvent): Pair<VirtualFile, VirtualFile>? {
    val files = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList().orEmpty()
    if (files.size != 2 || files.any { it.isDirectory || !MermaidFileDetector.isMermaidFile(it.name) }) return null
    return files[0] to files[1]
}

/**
 * Pro: the diagram next to another Mermaid file. With two Mermaid files selected in the Project view they are
 * compared directly (the first as the older version); otherwise a file chooser asks for the other one.
 */
class CompareDiagramWithFileAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && (selectedPair(e) != null || mermaidFile(e) != null)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        if (!ProGate.isOpen()) return CheckLicense.requestLicense(PRO_REASON)
        selectedPair(e)?.let { (older, newer) ->
            val before = textOf(older) ?: return
            val after = textOf(newer) ?: return
            return CompareDiagramDialog(project, before, after, older.name, newer.name).show()
        }
        val file = mermaidFile(e) ?: return
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor()
            .withFileFilter { MermaidFileDetector.isMermaidFile(it.name) }
            .withTitle("Compare ${file.name} With")
        val other = FileChooser.chooseFile(descriptor, project, file.parent) ?: return
        if (other == file) return notify(project, "Choose a different file to compare with.")
        val before = textOf(other) ?: return
        val after = textOf(file) ?: return
        CompareDiagramDialog(project, before, after, other.name, file.name).show()
    }
}
