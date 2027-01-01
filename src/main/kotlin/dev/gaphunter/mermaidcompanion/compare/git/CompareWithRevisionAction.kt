package dev.gaphunter.mermaidcompanion.compare.git

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.compare.CompareDiagramDialog
import dev.gaphunter.mermaidcompanion.compare.GitRevisionSource
import dev.gaphunter.mermaidcompanion.compare.PRO_REASON
import dev.gaphunter.mermaidcompanion.compare.Revision
import dev.gaphunter.mermaidcompanion.compare.mermaidFile
import dev.gaphunter.mermaidcompanion.compare.notify
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate

/** Pro, with Git: the diagram in any branch, tag or commit next to the diagram as it is now. */
class CompareDiagramWithRevisionAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && mermaidFile(e)?.isInLocalFileSystem == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = mermaidFile(e) ?: return
        if (!ProGate.isOpen()) return CheckLicense.requestLicense(PRO_REASON)
        val name = StringUtil.escapeXmlEntities(file.name)
        var source: GitRevisionSource? = null
        val revisions = try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously<List<Revision>, RuntimeException>(
                { sourceFor(project, file).also { source = it }?.list().orEmpty() }, "Reading Branches", true, project,
            )
        } catch (_: ProcessCanceledException) {
            return
        }
        val from = source ?: return notify(project, "$name isn't in a Git repository of this project.")
        if (revisions.isEmpty()) return notify(project, "Git couldn't read the repository of $name, or it has no commits yet.")
        CompareDiagramDialog.open(project, file, from, revisions)
    }

    companion object {
        /** Null when the file isn't under Git in this project, which includes a project opened in Safe Mode. */
        internal fun sourceFor(project: Project, file: VirtualFile): GitRevisionSource? {
            val manager = ProjectLevelVcsManager.getInstance(project)
            if (manager.getVcsFor(file)?.name != "Git") return null
            val root = manager.getVcsRootFor(file) ?: return null
            val path = VfsUtilCore.getRelativePath(file, root, '/')?.takeIf { it.isNotEmpty() } ?: return null
            return GitRevisionSource(IdeGitRunner(project, root), path, file.charset)
        }
    }
}
