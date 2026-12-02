package dev.gaphunter.mermaidcompanion.compare

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.ChangeListManager
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate

/** Pro, with version control: the diagram as last committed next to the diagram as it is now. */
class CompareDiagramWithCommittedAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && mermaidFile(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = mermaidFile(e) ?: return
        if (!ProGate.isOpen()) return CheckLicense.requestLicense(PRO_REASON)
        FileDocumentManager.getInstance().saveDocument(FileDocumentManager.getInstance().getDocument(file) ?: return)
        val change = ChangeListManager.getInstance(project).getChange(file)
            ?: return notify(project, "${file.name} has no uncommitted changes, or isn't under version control.")
        val revision = change.beforeRevision
            ?: return notify(project, "${file.name} is new: there is no committed version to compare with.")
        val before = try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously<String?, VcsException>(
                { revision.content }, "Reading the Committed Version", true, project,
            )
        } catch (ex: VcsException) {
            return notify(project, "The committed version of ${file.name} can't be read.")
        } ?: return notify(project, "The committed version of ${file.name} can't be read.")
        val after = textOf(file) ?: return
        CompareDiagramDialog(project, before, after, "${file.name} (last commit)", "${file.name} (now)").show()
    }
}
