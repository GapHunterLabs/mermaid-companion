package dev.gaphunter.mermaidcompanion.problems

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel

/** The tool window of the list: hidden until the first check fills it. */
class DiagramProblemsWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean = false
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) = Unit
}

/** Shows the diagrams that can't be drawn in that window. */
object DiagramProblemsWindow {
    const val ID = "Mermaid Problems"

    fun show(project: Project, report: DiagramCheck.Report, notRead: List<String>) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID)
            ?: return thisLogger().error("Mermaid Companion: the tool window \"$ID\" isn't registered")
        window.setAvailable(true)
        val contents = window.contentManager
        contents.removeAllContents(true)
        val panel = DiagramProblemsPanel(project, report, notRead)
        val content = contents.factory.createContent(panel, null, false)
        content.setPreferredFocusableComponent(panel.list) // arrows and Enter work without a click first
        contents.addContent(content)
        window.activate(null)
    }
}

internal class DiagramProblemsPanel(private val project: Project, report: DiagramCheck.Report, notRead: List<String>) : SimpleToolWindowPanel(false, true) {
    val summary = JBLabel(DiagramCheck.summary(report, notRead)).apply { border = JBUI.Borders.empty(6, 8) }
    val list = JBList(report.problems)

    init {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.emptyText.text = "No diagram in the list"
        list.cellRenderer = object : ColoredListCellRenderer<DiagramCheck.Problem>() {
            override fun customizeCellRenderer(l: JList<out DiagramCheck.Problem>, value: DiagramCheck.Problem, index: Int, selected: Boolean, hasFocus: Boolean) {
                icon = AllIcons.General.Error
                append(place(value), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                append("  ${value.message}", SimpleTextAttributes.REGULAR_ATTRIBUTES)
            }
        }
        if (report.problems.isNotEmpty()) list.selectedIndex = 0
        list.registerKeyboardAction({ openSelected() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_FOCUSED)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = openSelected()
        }.installOn(list)
        val body = JPanel(BorderLayout())
        body.add(summary, BorderLayout.NORTH)
        body.add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)
        setContent(body)
        val again = object : DumbAwareAction("Check Again", "Draw the same diagrams again", AllIcons.Actions.Refresh) {
            override fun getActionUpdateThread() = ActionUpdateThread.BGT
            override fun actionPerformed(e: AnActionEvent) = project.service<DiagramCheckRunner>().checkAgain()
        }
        val bar = ActionManager.getInstance().createActionToolbar("MermaidCompanionProblems", DefaultActionGroup(again), false)
        bar.targetComponent = this
        toolbar = bar.component
    }

    /** `docs/orders.md:14`, from the project folder when the file is in it. */
    fun place(problem: DiagramCheck.Problem): String {
        val base = project.guessProjectDir()?.takeIf { it.isInLocalFileSystem }?.toNioPath()
        val path = if (base != null && problem.file.startsWith(base)) base.relativize(problem.file) else problem.file
        return "${path.toString().replace('\\', '/')}:${problem.line}"
    }

    fun openSelected(): Boolean {
        val problem = list.selectedValue ?: return false
        val file = LocalFileSystem.getInstance().findFileByNioFile(problem.file) ?: return false
        OpenFileDescriptor(project, file, problem.line - 1, 0).navigate(true)
        return true
    }
}
