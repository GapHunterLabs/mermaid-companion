package dev.gaphunter.mermaidcompanion.compare

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBSplitter
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.ui.JBUI
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import dev.gaphunter.mermaidcompanion.export.PreviewScripts
import dev.gaphunter.mermaidcompanion.preview.MermaidBundle
import dev.gaphunter.mermaidcompanion.preview.MermaidJsEscaper
import dev.gaphunter.mermaidcompanion.preview.NavigationGuard
import dev.gaphunter.mermaidcompanion.preview.PreviewPage
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.network.CefRequest
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Pro: two versions of a diagram drawn side by side with the preview's own settings; on the older one removed nodes
 * are outlined in red (dashed) and changed ones in amber, on the newer one added nodes in green and changed ones in
 * amber. Zoom and pan work in each pane. Read only.
 */
class CompareDiagramDialog(
    private val project: Project,
    private val before: String,
    private val after: String,
    private val beforeTitle: String,
    private val afterTitle: String,
) : DialogWrapper(project, true) {

    private val diff = DiagramDiff.compare(before, after)

    init {
        title = "Compare Diagram"
        isModal = false
        init()
        thisLogger().info("Mermaid Companion: compare: ${DiagramDiff.summary(diff)}")
    }

    override fun createActions(): Array<Action> = arrayOf(okAction.apply { putValue(Action.NAME, "Close") })

    override fun createCenterPanel(): JComponent {
        val splitter = JBSplitter(false, 0.5f).apply {
            firstComponent = pane(beforeTitle, before, DiagramDiff.beforeMarks(diff))
            secondComponent = pane(afterTitle, after, DiagramDiff.afterMarks(diff))
        }
        return JPanel(BorderLayout()).apply {
            preferredSize = Dimension(JBUI.scale(1100), JBUI.scale(650))
            add(JLabel(DiagramDiff.summary(diff)).apply { border = JBUI.Borders.empty(4, 6) }, BorderLayout.NORTH)
            add(splitter, BorderLayout.CENTER)
        }
    }

    private fun pane(title: String, text: String, marks: String): JComponent {
        val browser = JBCefBrowser()
        Disposer.register(disposable, browser)
        var loaded = false
        browser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(b: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean): Boolean = loaded
        }, browser.cefBrowser)
        browser.jbCefClient.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(b: CefBrowser?, frame: CefFrame?, targetUrl: String?, targetFrameName: String?): Boolean =
                NavigationGuard.cancelPopup(targetUrl)
        }, browser.cefBrowser)
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (!frame.isMain || loaded) return
                loaded = true
                val statements = PreviewScripts.settings(project) + listOf(
                    "window.gapHunterSetMarks(`${MermaidJsEscaper.escapeForTemplateLiteral(marks)}`);",
                    "window.gapHunterRender(`${MermaidJsEscaper.escapeForTemplateLiteral(text)}`);",
                )
                for (s in statements) cefBrowser.executeJavaScript(s, cefBrowser.url, 0)
            }
        }, browser.cefBrowser)
        ApplicationManager.getApplication().executeOnPooledThread {
            val html = PreviewPage.html(MermaidBundle.scriptContent, PreviewPage.companionScript)
            ApplicationManager.getApplication().invokeLater { if (!Disposer.isDisposed(disposable)) browser.loadHTML(html) }
        }
        return JPanel(BorderLayout()).apply {
            add(JLabel(title).apply { border = JBUI.Borders.empty(2, 6) }, BorderLayout.NORTH)
            add(browser.component, BorderLayout.CENTER)
        }
    }

    companion object {
        internal const val NO_JCEF = "Diagrams can't be compared: this IDE build doesn't support JCEF."

        /** Whether this IDE can draw the two diagrams; injectable, since the test IDE has no embedded browser. */
        @Volatile
        internal var jcefSupported: () -> Boolean = { DiagramRenderer.isSupported() }

        /** Shows the two versions side by side, or says why it can't where JCEF isn't available. */
        fun open(project: Project, before: String, after: String, beforeTitle: String, afterTitle: String) {
            if (!jcefSupported()) {
                thisLogger().info("Mermaid Companion: compare not opened, JCEF isn't supported")
                return notify(project, NO_JCEF)
            }
            CompareDiagramDialog(project, before, after, beforeTitle, afterTitle).show()
        }
    }
}
