package dev.gaphunter.mermaidcompanion.compare

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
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
import java.awt.CardLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * One side of the compare dialog: a title over a diagram, or over a message where there is no diagram to draw. Zoom
 * and pan work in it, and another version can be drawn in it without loading the page again. Used on the UI thread.
 */
internal class DiagramPane(private val project: Project, private val parent: Disposable) : JPanel(BorderLayout()) {
    private val title = plain(JBLabel())
    private val message = plain(JBLabel("", SwingConstants.CENTER)).apply { foreground = UIUtil.getContextHelpForeground() }
    private val cards = CardLayout()
    private val body = JPanel(cards)
    private val browser = newBrowser()
    private val script = PaneScript()
    private var loaded = false

    /** Set once the page is loaded: from then on no link of a diagram takes the browser somewhere else. */
    @Volatile
    private var closed = false

    init {
        Disposer.register(parent, browser)
        title.border = JBUI.Borders.empty(2, 6)
        message.border = JBUI.Borders.empty(12)
        body.add(browser.component, DIAGRAM)
        body.add(message, MESSAGE)
        add(title, BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)
        load()
    }

    fun diagram(title: String, text: String, marks: String) {
        this.title.text = title
        run(script.draw(text, marks))
        cards.show(body, DIAGRAM)
    }

    fun message(title: String, message: String) {
        this.title.text = title
        this.message.text = message
        run(script.clear())
        cards.show(body, MESSAGE)
    }

    private fun run(statements: List<String>) {
        if (!loaded) return // onLoadEnd runs the last state
        for (s in statements) browser.cefBrowser.executeJavaScript(s, browser.cefBrowser.url, 0)
    }

    private fun load() {
        browser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(b: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean): Boolean = closed
        }, browser.cefBrowser)
        browser.jbCefClient.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(b: CefBrowser?, frame: CefFrame?, targetUrl: String?, targetFrameName: String?): Boolean =
                NavigationGuard.cancelPopup(targetUrl)
        }, browser.cefBrowser)
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (!frame.isMain || closed) return
                closed = true
                ApplicationManager.getApplication().invokeLater({
                    if (!browser.isDisposed) {
                        loaded = true
                        run(PreviewScripts.settings(project) + script.again())
                    }
                }, ModalityState.any())
            }
        }, browser.cefBrowser)
        ApplicationManager.getApplication().executeOnPooledThread {
            val html = page()
            ApplicationManager.getApplication().invokeLater({ if (!browser.isDisposed) browser.loadHTML(html) }, ModalityState.any())
        }
    }

    companion object {
        private const val DIAGRAM = "diagram"
        private const val MESSAGE = "message"

        /** Injectable: a test has no window, and a browser is only started when it is shown in one. */
        @Volatile
        internal var newBrowser: () -> JBCefBrowser = { JBCefBrowser() }

        @Volatile
        internal var page: () -> String = { PreviewPage.html(MermaidBundle.scriptContent, PreviewPage.companionScript) }
    }
}

/** A label that shows its text as it is: a file, a branch or a commit can be called `<html>...`. */
internal fun <T : JLabel> plain(label: T): T = label.apply { putClientProperty("html.disable", true) }

/**
 * The statements that put a version of a diagram on a preview page. The page keeps the last diagram on screen when a
 * new one fails to draw, which is right while typing and wrong here: it is emptied before another version is drawn,
 * so a version that doesn't draw never leaves the previous one under its title.
 */
internal class PaneScript {
    private var text: String? = null
    private var marks = ""

    fun draw(text: String, marks: String): List<String> {
        val sameText = text == this.text
        this.text = text
        this.marks = marks
        // Setting the marks draws the diagram on the page again.
        return if (sameText) listOf(setMarks()) else listOf(CLEAR) + again()
    }

    fun clear(): List<String> {
        text = null
        marks = ""
        return listOf(CLEAR)
    }

    /** For a page that has just loaded: the last state asked for. */
    fun again(): List<String> = text?.let { listOf(setMarks(), "window.gapHunterRender(`${MermaidJsEscaper.escapeForTemplateLiteral(it)}`);") }.orEmpty()

    private fun setMarks() = "window.gapHunterSetMarks(`${MermaidJsEscaper.escapeForTemplateLiteral(marks)}`);"

    companion object {
        const val CLEAR = "window.gapHunterClear();"
    }
}
