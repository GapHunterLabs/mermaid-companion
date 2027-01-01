package dev.gaphunter.mermaidcompanion.compare

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.ComboboxSpeedSearch
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.Action
import javax.swing.DefaultComboBoxModel
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel

/**
 * Pro: two versions of a diagram drawn side by side with the preview's own settings; on the older one removed nodes
 * are outlined in red (dashed) and changed ones in amber, on the newer one added nodes in green and changed ones in
 * amber. Zoom and pan work in each pane. Read only. With [revisions], a list on top changes the older version without
 * closing the dialog.
 */
class CompareDiagramDialog private constructor(
    private val project: Project,
    private val first: ComparisonView?,
    private val afterTitle: String,
    private val revisions: Revisions?,
) : DialogWrapper(project, true) {

    /** The versions of [file] that can be picked. */
    private class Revisions(val file: VirtualFile, val source: GitRevisionSource, val list: List<Revision>)

    private val status = plain(JBLabel())
    private val beforePane = DiagramPane(project, disposable)
    private val afterPane = DiagramPane(project, disposable)
    private val comparison = revisions?.let { r ->
        RevisionComparison(r.file.name, r.source::read, { textOf(r.file).orEmpty() }, ::background, ::ui, ::show)
    }

    init {
        title = "Compare Diagram"
        isModal = false
        init()
        if (first != null) show(first)
        val initial = revisions?.let { GitRevisionSource.initial(it.list) }
        if (initial != null) comparison?.select(initial)
    }

    override fun createActions(): Array<Action> = arrayOf(okAction.apply { putValue(Action.NAME, "Close") })

    override fun createCenterPanel(): JComponent {
        val splitter = JBSplitter(false, 0.5f).apply {
            firstComponent = beforePane
            secondComponent = afterPane
        }
        return JPanel(BorderLayout()).apply {
            preferredSize = Dimension(JBUI.scale(1100), JBUI.scale(650))
            add(top(), BorderLayout.NORTH)
            add(splitter, BorderLayout.CENTER)
        }
    }

    private fun top(): JComponent {
        status.border = JBUI.Borders.empty(4, 6)
        if (revisions == null) return status
        val model = DefaultComboBoxModel(revisions.list.toTypedArray())
        model.selectedItem = GitRevisionSource.initial(revisions.list)
        val combo = ComboBox(model).apply {
            renderer = RevisionRenderer()
            maximumRowCount = 20
            accessibleContext.accessibleName = "Compare with"
        }
        ComboboxSpeedSearch.installSpeedSearch(combo) { it.label }
        combo.addActionListener { (combo.selectedItem as? Revision)?.let { comparison?.select(it) } }
        // Git may take long to find the commits of a file in a large repository: they join the list when they arrive.
        background {
            val commits = revisions.source.history()
            ui { commits.forEach { if (model.getIndexOf(it) < 0) model.addElement(it) } }
        }
        val other = ActionLink("Other Revision...") {
            askForRevision { found ->
                if (model.getIndexOf(found) < 0) model.insertElementAt(found, 0)
                combo.selectedItem = found
            }
        }
        return JPanel(FlowLayout(FlowLayout.LEADING, JBUI.scale(8), JBUI.scale(2))).apply {
            add(JBLabel("Compare with:").apply { labelFor = combo })
            add(combo)
            add(other)
            add(status)
        }
    }

    private fun askForRevision(found: (Revision) -> Unit) {
        val source = revisions?.source ?: return
        val typed = Messages.showInputDialog(
            project, "Branch, tag or commit (for example v1.2 or HEAD~3):", "Compare with Revision", null, "",
            object : InputValidatorEx {
                override fun getErrorText(inputString: String): String? = GitRevisionSource.problemWith(inputString.trim())
            },
        ) ?: return
        background {
            val revision = source.find(typed)
            ui {
                if (revision != null) found(revision)
                else status.text = "This repository has no branch, tag or commit with that name."
            }
        }
    }

    private fun show(view: ComparisonView) {
        status.text = view.status
        when (view) {
            is ComparisonView.Reading -> Unit
            is ComparisonView.Diagrams -> {
                beforePane.diagram(view.beforeTitle, view.before, DiagramDiff.beforeMarks(view.diff))
                afterPane.diagram(afterTitle, view.after, DiagramDiff.afterMarks(view.diff))
            }
            is ComparisonView.OnlyAfter -> {
                beforePane.message(view.beforeTitle, view.message)
                afterPane.diagram(afterTitle, view.after, DiagramDiff.afterMarks(view.diff))
            }
        }
        if (view !is ComparisonView.Reading) thisLogger().info("Mermaid Companion: compare: ${view.status}")
    }

    private fun background(work: () -> Unit) {
        BackgroundTaskUtil.executeOnPooledThread(disposable) { work() }
    }

    private fun ui(work: () -> Unit) = ApplicationManager.getApplication().invokeLater(
        { if (!isDisposed) work() }, ModalityState.any(),
    )

    private class RevisionRenderer : ColoredListCellRenderer<Revision>() {
        override fun customizeCellRenderer(list: JList<out Revision>, value: Revision?, index: Int, selected: Boolean, hasFocus: Boolean) {
            if (value == null) return
            icon = when (value.kind) {
                Revision.Kind.LAST_COMMIT, Revision.Kind.COMMIT -> AllIcons.Vcs.CommitNode
                Revision.Kind.BRANCH, Revision.Kind.REMOTE_BRANCH -> AllIcons.Vcs.Branch
                Revision.Kind.TAG -> AllIcons.Nodes.Bookmark
            }
            append(StringUtil.shortenTextWithEllipsis(value.label, 60, 20))
            val detail = if (value.current) "current branch" else value.detail
            if (detail.isNotEmpty()) append("  " + StringUtil.shortenTextWithEllipsis(detail, 60, 0), SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }

    companion object {
        internal const val NO_JCEF = "Diagrams can't be compared: this IDE build doesn't support JCEF."

        /** Whether this IDE can draw the two diagrams; injectable, since the test IDE has no embedded browser. */
        @Volatile
        internal var jcefSupported: () -> Boolean = { DiagramRenderer.isSupported() }

        /** Shows the two versions side by side, or says why it can't where JCEF isn't available. */
        fun open(project: Project, before: String, after: String, beforeTitle: String, afterTitle: String) {
            if (!canDraw(project)) return
            val diff = DiagramDiff.compare(before, after)
            val view = ComparisonView.Diagrams(DiagramDiff.summary(diff), beforeTitle, before, after, diff)
            CompareDiagramDialog(project, view, afterTitle, null).show()
        }

        /** Shows [file] as it is now next to a version of it that is picked in the dialog. */
        fun open(project: Project, file: VirtualFile, source: GitRevisionSource, revisions: List<Revision>) {
            if (!canDraw(project)) return
            CompareDiagramDialog(project, null, "${file.name} (now)", Revisions(file, source, revisions)).show()
        }

        private fun canDraw(project: Project): Boolean {
            if (jcefSupported()) return true
            thisLogger().info("Mermaid Companion: compare not opened, JCEF isn't supported")
            notify(project, NO_JCEF)
            return false
        }
    }
}
