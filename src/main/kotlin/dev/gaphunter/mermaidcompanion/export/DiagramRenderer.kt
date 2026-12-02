package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.BridgeMessage
import dev.gaphunter.mermaidcompanion.preview.DiagramLayout
import dev.gaphunter.mermaidcompanion.preview.DiagramLook
import dev.gaphunter.mermaidcompanion.preview.MermaidBundle
import dev.gaphunter.mermaidcompanion.preview.MermaidJsEscaper
import dev.gaphunter.mermaidcompanion.preview.PngOptions
import dev.gaphunter.mermaidcompanion.preview.PreviewPage
import dev.gaphunter.mermaidcompanion.preview.PreviewTheme
import dev.gaphunter.mermaidcompanion.preview.ProjectTheme
import dev.gaphunter.mermaidcompanion.preview.RenderLimits
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.network.CefRequest
import java.util.concurrent.CompletableFuture

/**
 * A hidden copy of the preview page (off-screen JCEF) that renders and exports diagrams without a Preview tab:
 * same bundled mermaid.js, same theme, look, layout, limits and project theme as the preview, so a batch export
 * gives the files Export on Save would. One diagram at a time; never navigates and never opens windows.
 */
class DiagramRenderer(private val project: Project, parent: Disposable) : DiagramExporter, Disposable {

    private val browser: JBCefBrowser = JBCefBrowser.createBuilder().setOffScreenRendering(true).build()
    private val bridge = JBCefJSQuery.create(browser as JBCefBrowserBase)
    private val loaded = CompletableFuture<Unit>()
    private val lock = Any()
    private var chain: CompletableFuture<*> = loaded
    private var token = 0

    /** The request in flight: its token, format, and the future it completes. */
    private class Pending(val token: Int, val format: ExportFormat, val result: CompletableFuture<ExportResult>)

    @Volatile
    private var pending: Pending? = null

    init {
        Disposer.register(parent, this)
        Disposer.register(this, browser)
        bridge.addHandler { payload ->
            BridgeMessage.parse(payload)?.let { handle(it) }
            null
        }
        browser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(b: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean): Boolean =
                loaded.isDone // the page itself loads once; nothing after that
        }, browser.cefBrowser)
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (!frame.isMain || loaded.isDone) return
                js("window.gapHunterBridge = function(p) { ${bridge.inject("p")} };")
                for (statement in settingsScript()) js(statement)
                loaded.complete(Unit)
            }
        }, browser.cefBrowser)
        ApplicationManager.getApplication().executeOnPooledThread {
            val html = PreviewPage.html(MermaidBundle.scriptContent, PreviewPage.companionScript)
            ApplicationManager.getApplication().invokeLater { if (!Disposer.isDisposed(this)) browser.loadHTML(html) }
        }
    }

    /** The preview's own settings, with the same license rules. */
    private fun settingsScript(): List<String> {
        val theme = if (ProGate.allowsThemes()) PreviewTheme.current else PreviewTheme.DEFAULT
        val look = if (ProGate.allowsThemes()) DiagramLook.current else DiagramLook.CLASSIC
        val projectTheme = ProjectTheme.effective(project).json ?: ""
        return listOf(
            "window.gapHunterSetLook('${look.id}');",
            "window.gapHunterSetTheme('${theme.id}');",
            "window.gapHunterSetLayout('${DiagramLayout.effective().id}');",
            "window.gapHunterSetLimits(${RenderLimits.effective().toJs()});",
            "window.gapHunterSetProjectTheme(`${MermaidJsEscaper.escapeForTemplateLiteral(projectTheme)}`);",
        )
    }

    /** Waits until the hidden page is up; false when it doesn't load in time (no JCEF, or JCEF failing). */
    fun awaitReady(seconds: Long): Boolean = try {
        loaded.get(seconds, java.util.concurrent.TimeUnit.SECONDS)
        true
    } catch (e: Exception) {
        false
    }

    override fun export(text: String, format: ExportFormat): CompletableFuture<ExportResult> {
        val result = CompletableFuture<ExportResult>()
        synchronized(lock) {
            // Queued behind the previous request: the page renders one diagram at a time.
            chain = chain.handle { _, _ -> null }.thenCompose {
                val next = Pending(++token, format, result)
                pending = next
                js("window.gapHunterRender(`${MermaidJsEscaper.escapeForTemplateLiteral(text)}`, ${next.token});")
                result.handle { _, _ -> null }
            }
        }
        return result
    }

    private fun handle(message: BridgeMessage) {
        val current = pending ?: return
        when (message) {
            is BridgeMessage.Rendered -> if (message.token == current.token) {
                val options = PngOptions.current.forTier(ProGate.allowsProPng()).toJs()
                js(if (current.format == ExportFormat.SVG) "window.gapHunterExportSvg('sync');" else "window.gapHunterExportPng('sync', $options);")
            }
            is BridgeMessage.RenderFailed -> if (message.token == current.token) finish(current, ExportResult.Failed(message.message))
            is BridgeMessage.RenderSuperseded -> if (message.token == current.token) finish(current, ExportResult.Failed("render superseded"))
            is BridgeMessage.SyncSvg -> finish(current, ExportResult.Svg(message.markup))
            is BridgeMessage.SyncPng -> finish(current, ExportResult.Png(message.bytes))
            is BridgeMessage.SyncFailure -> finish(current, ExportResult.Failed(message.message))
            else -> Unit
        }
    }

    private fun finish(current: Pending, result: ExportResult) {
        if (pending === current) pending = null
        current.result.complete(result)
    }

    private fun js(code: String) {
        browser.cefBrowser.executeJavaScript(code, browser.cefBrowser.url, 0)
    }

    override fun dispose() {
        pending?.result?.complete(ExportResult.Failed("the export was closed"))
        if (!loaded.isDone) loaded.completeExceptionally(IllegalStateException("closed before the page loaded"))
        thisLogger().info("Mermaid Companion: hidden renderer closed")
    }

    companion object {
        fun isSupported(): Boolean = try {
            JBCefApp.isSupported()
        } catch (e: LinkageError) {
            false
        }
    }
}
