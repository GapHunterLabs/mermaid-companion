package dev.gaphunter.mermaidcompanion.preview

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.project.guessProjectDir
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import com.intellij.util.Alarm
import dev.gaphunter.mermaidcompanion.licensing.CheckLicense
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.review.ReviewPrompt
import dev.gaphunter.mermaidcompanion.export.ExportOnSave
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ProjectExports
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import dev.gaphunter.mermaidcompanion.sync.SyncCoordinator
import dev.gaphunter.mermaidcompanion.sync.SyncStatus
import dev.gaphunter.mermaidcompanion.sync.SyncWriter
import dev.gaphunter.mermaidcompanion.sync.WriteResult
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.network.CefRequest
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import java.beans.PropertyChangeListener
import java.io.IOException
import java.nio.file.Files
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants

private const val DEBOUNCE_MS = 300
private const val ZOOM_STEP = 1.25
private const val SYNC_TIMEOUT_MS = 20_000

/**
 * A "Preview" tab next to the text editor (FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR,
 * same non-intrusive pattern as Spreadsheet Companion's XlsxViewerEditor
 * -- the text editor is never replaced). Renders via the real
 * mermaid.js (bundled, see MermaidBundle) inside JBCefBrowser, with zoom
 * and pan (Ctrl+wheel / drag / toolbar), a diagram theme chosen
 * independently of the editor theme, and SVG/PNG export -- the three
 * things reviewers of JetBrains's own Mermaid plugin keep asking for.
 *
 * Opens for any .mmd/.mermaid file by name, so it is also available when
 * the file is edited with JetBrains's bundled Mermaid editor instead of
 * this plugin's (see EditorOwnership).
 *
 * Gracefully degrades if JCEF isn't supported in this IDE build/
 * environment -- `JBCefApp.isSupported()` is checked once, the first time
 * the tab is shown, and logged, since this is genuinely environment-
 * dependent.
 */
class MermaidPreviewFileEditor(private val project: Project, private val file: VirtualFile) : UserDataHolderBase(), FileEditor {

    private val panel = JPanel(BorderLayout())
    private val document: Document? = FileDocumentManager.getInstance().getDocument(file)
    private val zoomLabel = JLabel("100%")
    private val syncLabel = JLabel("")
    private var browser: JBCefBrowser? = null

    // Pro: keep SVG/PNG exports in step with the diagram on every save.
    private val settings = project.service<AutoSyncSettings>()
    private val exportOnSave = project.service<ExportOnSave>()

    /** Whether a save is exported from here; until the page is up, [ExportOnSave] does it. */
    internal val exportsOnSave: Boolean get() = pageLoaded
    private var syncTimeout: Alarm? = null
    private val coordinator = SyncCoordinator(
        enabledFormats = { exportOnSave.formats(file) },
        licensed = { ProGate.isOpen() },
        requestRender = { token -> renderCurrentDocument(token) },
        requestExport = { format ->
            js(if (format == ExportFormat.SVG) "window.gapHunterExportSvg('sync');" else "window.gapHunterExportPng('sync', ${pngOptions().toJs()});")
        },
        requestWrite = { format, bytes -> writeSyncExport(format, bytes) },
        report = { status -> showSyncStatus(status) },
    )

    // loadHTML() is fire-and-forget -- the shell page (and the
    // window.gapHunterRender function it defines) isn't actually
    // loaded yet the instant loadHTML() returns. Calling
    // executeJavaScript() before onLoadEnd fires hits a ReferenceError
    // in the page (function not defined yet) with nothing visible on
    // either side -- the preview just stays blank. Confirmed by hitting
    // this exact blank-preview symptom in a real runIde sandbox.
    @Volatile
    private var pageLoaded = false

    private var initialized = false

    init {
        // Nothing heavy here: the platform builds every editor of a file on
        // the UI thread when the file opens, Text tab included. Starting
        // Chromium and reading the ~3 MB mermaid.js at that point froze the
        // UI for 17 s on IntelliJ IDEA 2026.2 (the IDE's freeze report named
        // this plugin). The browser is created the first time the Preview
        // tab is shown; the script is read on a background thread meanwhile.
        ApplicationManager.getApplication().executeOnPooledThread { MermaidBundle.scriptContent }
    }

    override fun selectNotify() {
        if (initialized) return
        initialized = true
        val supported = jcefAvailable()
        thisLogger().info("Mermaid Companion preview: JBCefApp.isSupported()=$supported")
        if (supported) {
            setUpBrowser()
        } else {
            panel.add(
                JLabel("Diagram preview isn't available: this IDE build doesn't support JCEF.", SwingConstants.CENTER),
                BorderLayout.CENTER,
            )
        }
        panel.revalidate()
    }

    /**
     * Also false when JCEF's classes can't be reached from this plugin at
     * all -- a LinkageError, as on IntelliJ IDEA 2026.2 before JCEF was
     * declared as a dependency -- so the tab shows the message below
     * instead of failing to open.
     */
    private fun jcefAvailable(): Boolean = try {
        JBCefApp.isSupported()
    } catch (e: LinkageError) {
        thisLogger().warn("Mermaid Companion preview: JCEF classes aren't available to this plugin", e)
        false
    }

    private fun setUpBrowser() {
        val newBrowser = JBCefBrowser()
        browser = newBrowser

        // Messages from the page (exports, zoom level). JBCefJSQuery has to
        // exist before Chromium starts, and Chromium starts as soon as the
        // browser's component joins a visible panel -- which the Preview tab
        // already is by now -- so the component is added last, below.
        // (Adding it first left window.cefQuery_* undefined in the page.)
        val bridge = JBCefJSQuery.create(newBrowser as JBCefBrowserBase)
        bridge.addHandler { payload ->
            BridgeMessage.parse(payload)?.let { message ->
                ApplicationManager.getApplication().invokeLater { if (!project.isDisposed) handle(message) }
            }
            null
        }

        // Debounced re-render, never on every keystroke -- same "heavy
        // work never blocks typing" principle applied catalog-wide,
        // applied here to a JS render call instead of a pooled thread.
        val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, newBrowser)
        document?.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                alarm.cancelAllRequests()
                alarm.addRequest({ renderCurrentDocument() }, DEBOUNCE_MS)
            }
        }, newBrowser)

        syncTimeout = Alarm(Alarm.ThreadToUse.SWING_THREAD, newBrowser)

        // Pro: a project theme applies as soon as its file is saved, created or deleted.
        project.messageBus.connect(newBrowser).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (events.any { it.path.substringAfterLast('/') == ProjectTheme.FILE_NAME }) {
                    ApplicationManager.getApplication().invokeLater { if (!project.isDisposed) applyProjectTheme() }
                }
            }
        })

        // Pro: a save of this file syncs its exports. Runs after the save has
        // been handed off, never inside it, and does nothing unless the
        // preview page is up (nothing to export from before that).
        ApplicationManager.getApplication().messageBus.connect(newBrowser)
            .subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
                override fun beforeDocumentSaving(savedDocument: Document) {
                    if (savedDocument !== document || !pageLoaded) return
                    ApplicationManager.getApplication().invokeLater { if (!project.isDisposed) coordinator.onSave() }
                }
            })

        // The preview never navigates away from its page or opens windows (see NavigationGuard).
        newBrowser.jbCefClient.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean,
            ): Boolean = NavigationGuard.cancelNavigation(frame?.isMain == true, pageLoaded).also { cancel ->
                // never the address: it comes from the diagram, and the log only needs to show the guard held
                if (cancel) thisLogger().info("Mermaid Companion preview: blocked a navigation away from the preview")
            }
        }, newBrowser.cefBrowser)
        newBrowser.jbCefClient.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            override fun onBeforePopup(browser: CefBrowser?, frame: CefFrame?, targetUrl: String?, targetFrameName: String?): Boolean =
                NavigationGuard.cancelPopup(targetUrl).also { cancel ->
                    if (cancel) thisLogger().info("Mermaid Companion preview: blocked a new window")
                }
        }, newBrowser.cefBrowser)

        newBrowser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (!frame.isMain) return
                pageLoaded = true
                thisLogger().info("Mermaid Companion preview: page loaded")
                js("window.gapHunterBridge = function(p) { ${bridge.inject("p")} };")
                js("window.gapHunterSetLook('${lookIdForPageLoad()}');")
                js("window.gapHunterSetTheme('${themeIdForPageLoad()}');")
                applyRenderSettings()
                renderCurrentDocument()
            }
        }, newBrowser.cefBrowser)

        panel.add(createToolbar(), BorderLayout.NORTH)
        panel.add(newBrowser.component, BorderLayout.CENTER)

        // The page inlines mermaid.js; build it off the UI thread (the
        // script may still be loading) and hand it to the browser after.
        ApplicationManager.getApplication().executeOnPooledThread {
            val html = PreviewPage.html(MermaidBundle.scriptContent, PreviewPage.companionScript)
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed && browser === newBrowser) newBrowser.loadHTML(html)
            }
        }
    }

    /** Pro settings that shape the render, sent before each page's first render; their defaults without a license. */
    private fun applyRenderSettings() {
        try {
            js("window.gapHunterSetLayout('${DiagramLayout.effective().id}');")
            js("window.gapHunterSetLimits(${RenderLimits.effective().toJs()});")
        } catch (e: RuntimeException) {
            thisLogger().warn("Mermaid Companion preview: couldn't read the layout or size limits, using the defaults", e)
        }
        applyProjectTheme()
    }

    private var lastProjectThemeProblem: String? = null

    private fun applyProjectTheme() {
        val loaded = try {
            ProjectTheme.effective(project)
        } catch (e: IOException) {
            ProjectTheme.Loaded(null, "${ProjectTheme.FILE_NAME} can't be read and is ignored")
        }
        js("window.gapHunterSetProjectTheme(`${MermaidJsEscaper.escapeForTemplateLiteral(loaded.json ?: "")}`);")
        // Say what's wrong once per change, never the file's content.
        val exportsProblem = if (ProGate.isOpen()) project.service<ProjectExports>().load().problem else null
        val problem = listOfNotNull(loaded.problem, exportsProblem).joinToString("; ").ifEmpty { null }
        if (problem != null && problem != lastProjectThemeProblem) notify(problem, NotificationType.WARNING)
        lastProjectThemeProblem = problem
    }

    private fun js(code: String) {
        if (!pageLoaded) return
        val cefBrowser = browser?.cefBrowser ?: return
        cefBrowser.executeJavaScript(code, cefBrowser.url, 0)
    }

    /** [token] marks a render the sync flow asked for; its outcome is reported back under it. */
    private fun renderCurrentDocument(token: Int? = null) {
        if (!pageLoaded) return
        val text = document?.text ?: return
        val tokenArgument = if (token != null) ", $token" else ""
        js("window.gapHunterRender(`${MermaidJsEscaper.escapeForTemplateLiteral(text)}`$tokenArgument);")
    }

    private fun handle(message: BridgeMessage) {
        if (!BridgeGate.allows(message)) return
        when (message) {
            // The page says "shown" only when a new diagram is on screen, so a render that fails doesn't count.
            BridgeMessage.Shown -> ReviewPrompt.recordHit(project)
            is BridgeMessage.Zoom -> zoomLabel.text = "${message.percent}%"
            is BridgeMessage.Svg -> save("svg", ExportStamp.svgFile(message.markup, message.source))
            is BridgeMessage.Png -> save("png", ExportStamp.pngFile(message.bytes, message.source))
            is BridgeMessage.Failure -> notify(message.message, NotificationType.WARNING)
            is BridgeMessage.Rendered -> coordinator.onRendered(message.token)
            is BridgeMessage.RenderFailed -> coordinator.onRenderFailed(message.token, message.message)
            is BridgeMessage.RenderSuperseded -> coordinator.onRenderSuperseded(message.token)
            is BridgeMessage.SyncSvg -> coordinator.onExport(ExportFormat.SVG, ExportStamp.svgFile(message.markup, message.source))
            is BridgeMessage.SyncPng -> coordinator.onExport(ExportFormat.PNG, ExportStamp.pngFile(message.bytes, message.source))
            is BridgeMessage.SyncFailure -> coordinator.onExportFailed(message.message)
            is BridgeMessage.CopySvg -> copyText(message.markup, "SVG markup copied to the clipboard.")
            is BridgeMessage.CopyPng -> copyPng(message.bytes)
            is BridgeMessage.CopyFailure -> notify(message.message, NotificationType.WARNING)
            is BridgeMessage.GoToName -> goTo(document?.let { SourceLocator.offsetOfName(it.charsSequence, message.name) }, message.name)
            is BridgeMessage.GoToMindmapNode -> goTo(document?.let { SourceLocator.offsetOfMindmapNode(it.charsSequence, message.index) }, "node ${message.index + 1}")
        }
    }

    /**
     * Writes one export next to the source file, off the UI thread, then hands
     * the outcome back to the sync flow on the UI thread.
     */
    private fun writeSyncExport(format: ExportFormat, bytes: ByteArray) {
        val dir = try {
            file.parent?.toNioPath()
        } catch (e: UnsupportedOperationException) {
            null
        }
        val target = dir?.let { SyncWriter.targetFor(it, file.name, format) }
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = if (target == null) {
                WriteResult.Failed("This file isn't on the local disk, so its exports can't be written next to it.")
            } else {
                exportOnSave.refusal(file, format, target)?.let { WriteResult.Failed(it) } ?: SyncWriter.write(target, bytes)
            }
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                if (result is WriteResult.Written) LocalFileSystem.getInstance().refreshAndFindFileByNioFile(result.path)
                coordinator.onWritten(format, result)
            }
        }
    }

    private fun showSyncStatus(status: SyncStatus) {
        // A sync that never hears back from the page must not stay "syncing" forever.
        syncTimeout?.cancelAllRequests()
        if (status is SyncStatus.Syncing) syncTimeout?.addRequest({ coordinator.onTimeout() }, SYNC_TIMEOUT_MS)

        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        when (status) {
            SyncStatus.Idle -> setSyncLabel("", null)
            SyncStatus.Syncing -> setSyncLabel("Syncing exports...", null)
            is SyncStatus.Synced -> setSyncLabel(
                "Exports synced $time",
                if (status.written.isEmpty()) "Already up to date." else "Wrote: " + status.written.joinToString(", ") { it.fileName.toString() },
            )
            is SyncStatus.RenderFailed -> setSyncLabel("Exports not updated (diagram doesn't render)", status.message)
            is SyncStatus.Failed -> {
                setSyncLabel("Export failed", status.message)
                notify(status.message, NotificationType.WARNING)
            }
            SyncStatus.NeedsLicense -> setSyncLabel("Pro feature", "Export on Save is part of Mermaid Companion Pro.")
            SyncStatus.NothingEnabled -> setSyncLabel("Turn on SVG or PNG first", "Use Export on Save (Pro) in this toolbar.")
        }
    }

    private fun setSyncLabel(text: String, tooltip: String?) {
        syncLabel.text = text
        syncLabel.toolTipText = tooltip
    }

    private fun save(extension: String, bytes: ByteArray) {
        // Spread on purpose: 2024.3 only has the vararg constructor, and
        // without it Kotlin binds the (String, String, String) overload that
        // 2025.2 added -- a NoSuchMethodError on 2024.3 (caught by verifyPlugin).
        val descriptor = FileSaverDescriptor("Export Diagram", "Save the rendered diagram as .$extension", *arrayOf(extension))
        // toNioPath() throws for a file that isn't on the local disk (remote
        // development, in-memory files) -- the dialog then just opens at its
        // default location.
        val startDir = try {
            file.parent?.toNioPath()
        } catch (e: UnsupportedOperationException) {
            null
        }
        val target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(startDir, ExportFiles.suggestedName(file.name, extension))
            ?.file?.toPath() ?: return
        try {
            Files.write(target, bytes)
        } catch (e: IOException) {
            notify("Couldn't write ${target.fileName}: ${e.message}", NotificationType.ERROR)
            return
        }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)
        notify("Diagram exported to ${target.fileName}", NotificationType.INFORMATION)
    }

    /**
     * Moves the caret to [offset] in the text editor of this file. A name the text no longer holds
     * (the diagram changed since it rendered) is reported in the status bar, not in a balloon, so
     * clicking around never piles up notifications.
     */
    private fun goTo(offset: Int?, what: String) {
        val length = document?.textLength ?: 0
        if (offset == null || offset < 0 || offset > length) {
            StatusBar.Info.set("Mermaid Companion: couldn't find ${what.take(80)} in the diagram's text.", project)
            thisLogger().info("Mermaid Companion preview: a clicked name was not found in the text")
            return
        }
        OpenFileDescriptor(project, file, offset).navigate(true)
        val line = document?.getLineNumber(offset)?.plus(1)
        thisLogger().info("Mermaid Companion preview: moved the caret to line $line")
    }

    private fun copyText(text: String, confirmation: String) {
        CopyPasteManager.getInstance().setContents(StringSelection(text))
        thisLogger().info("Mermaid Companion preview: copied ${text.length} characters of text")
        notify(confirmation, NotificationType.INFORMATION)
    }

    private fun copyPng(bytes: ByteArray) {
        when (val result = ClipboardImage.fromPng(bytes)) {
            is ClipboardImage.Result.Ready -> {
                CopyPasteManager.getInstance().setContents(result.image)
                thisLogger().info("Mermaid Companion preview: copied a PNG of ${result.image.image.width}x${result.image.image.height}")
                notify("PNG copied to the clipboard (${result.image.image.width} x ${result.image.image.height} px).", NotificationType.INFORMATION)
            }
            is ClipboardImage.Result.TooLarge -> notify(
                "This PNG is too large to copy (${result.width} x ${result.height} px): use a smaller scale, or export it to a file.",
                NotificationType.WARNING,
            )
            ClipboardImage.Result.NotAnImage -> notify("The PNG could not be copied: it did not decode as an image.", NotificationType.WARNING)
        }
    }

    private fun notify(content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("Mermaid Companion")
            .createNotification(content, type)
            .notify(project)
    }

    private fun createToolbar(): JComponent {
        val group = DefaultActionGroup().apply {
            add(jsAction("Zoom Out", AllIcons.General.ZoomOut, "window.gapHunterZoom(${1 / ZOOM_STEP});"))
            add(jsAction("Zoom In", AllIcons.General.ZoomIn, "window.gapHunterZoom($ZOOM_STEP);"))
            add(jsAction("Fit Diagram", AllIcons.General.FitContent, "window.gapHunterFit();"))
            add(jsAction("Actual Size (100%)", AllIcons.General.ActualZoom, "window.gapHunterActualSize();"))
            addSeparator()
            add(DefaultActionGroup("Diagram Theme (Pro)", true).apply {
                templatePresentation.icon = AllIcons.Actions.Colors
                PreviewTheme.entries.forEach { add(ThemeAction(it)) }
                addSeparator("Look")
                DiagramLook.entries.forEach { add(LookAction(it)) }
                addSeparator("Project")
                add(ProjectThemeAction())
            })
            add(DefaultActionGroup("Layout and Limits (Pro)", true).apply {
                templatePresentation.icon = AllIcons.Graph.Layout
                DiagramLayout.entries.forEach { add(LayoutAction(it)) }
                addSeparator()
                add(LimitsAction())
            })
            add(SvgExportAction())
            add(PngExportAction())
            add(DefaultActionGroup("Copy", true).apply {
                templatePresentation.icon = AllIcons.Actions.Copy
                PngOptions.SCALES.forEach { add(CopyPngAction(it)) }
                add(CopySvgAction())
                add(CopyMarkdownAction())
            })
            add(DefaultActionGroup("PNG Options", true).apply {
                templatePresentation.icon = AllIcons.General.Settings
                PngOptions.SCALES.forEach { add(PngScaleAction(it)) }
                addSeparator()
                add(TransparentBackgroundAction())
            })
            addSeparator()
            add(DefaultActionGroup("Export on Save (Pro)", true).apply {
                templatePresentation.icon = AllIcons.Actions.MenuSaveall
                ExportFormat.entries.forEach { add(ExportOnSaveAction(it)) }
                addSeparator()
                add(SyncNowAction())
            })
        }
        val toolbar = ActionManager.getInstance().createActionToolbar("MermaidCompanionPreview", group, true)
        toolbar.targetComponent = panel
        return JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.CENTER)
            add(
                JPanel().apply {
                    layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.X_AXIS)
                    isOpaque = false
                    add(syncLabel.apply { border = javax.swing.BorderFactory.createEmptyBorder(0, 8, 0, 8) })
                    add(zoomLabel.apply { border = javax.swing.BorderFactory.createEmptyBorder(0, 8, 0, 8) })
                },
                BorderLayout.EAST,
            )
        }
    }

    private fun jsAction(text: String, icon: javax.swing.Icon, code: String): AnAction =
        object : DumbAwareAction(text, null, icon) {
            override fun actionPerformed(e: AnActionEvent) = js(code)
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = pageLoaded
            }
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        }

    /**
     * One "keep this export up to date on every save" switch. Turning it on
     * needs the Pro license; without one the license dialog opens and the
     * switch stays off. If the export file already exists it asks before it
     * starts overwriting it on every save.
     */
    private inner class ExportOnSaveAction(private val format: ExportFormat) : ToggleAction(format.label) {
        override fun isSelected(e: AnActionEvent): Boolean = format in exportOnSave.formats(file)

        override fun update(e: AnActionEvent) {
            super.update(e)
            // What the project asks for is changed in its file, not here.
            val fromProject = !settings.isEnabled(file.url, format) && isSelected(e)
            e.presentation.isEnabled = !fromProject
            e.presentation.text = if (fromProject) "${format.label} (from ${ProjectTheme.FILE_NAME})" else format.label
        }

        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (state) {
                if (!ProGate.isOpen()) {
                    showSyncStatus(SyncStatus.NeedsLicense)
                    CheckLicense.requestLicense("Export on Save keeps the ${format.label} export in step with your diagram every time you save. It is part of Mermaid Companion Pro.")
                    return
                }
                if (!confirmOverwrite()) return
            }
            settings.setEnabled(file.url, format, state)
            // Whatever the toolbar said about an earlier attempt ("Turn on SVG or PNG
            // first", "Pro feature") is out of date now; a sync in progress keeps its own.
            if (!coordinator.isBusy) showSyncStatus(SyncStatus.Idle)
        }

        private fun confirmOverwrite(): Boolean {
            val dir = try {
                file.parent?.toNioPath()
            } catch (e: UnsupportedOperationException) {
                null
            } ?: return true
            val target = SyncWriter.targetFor(dir, file.name, format) ?: return true
            if (!Files.exists(target)) return true
            return Messages.showYesNoDialog(
                project,
                "${target.fileName} already exists next to this diagram. Overwrite it every time you save?",
                "Export on Save",
                Messages.getQuestionIcon(),
            ) == Messages.YES
        }

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class SyncNowAction : DumbAwareAction("Sync Now", "Update the enabled exports now", AllIcons.Actions.Refresh) {
        override fun actionPerformed(e: AnActionEvent) = coordinator.onSyncNow()
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = pageLoaded && !coordinator.isBusy
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    /** The saved theme with Pro (or a legacy installation); the default theme otherwise. */
    private fun effectiveTheme(): PreviewTheme =
        if (ProGate.allowsThemes()) PreviewTheme.current else PreviewTheme.DEFAULT

    /**
     * The theme for the page's first render. Runs on JCEF's thread inside onLoadEnd, where an
     * exception would end the handler before the first render (the preview would stay blank
     * until the next edit). A failed license or settings read falls back to the default theme
     * instead, and is logged.
     */
    private fun themeIdForPageLoad(): String = try {
        effectiveTheme().id
    } catch (e: Exception) {
        thisLogger().warn("Mermaid Companion preview: couldn't read the diagram theme, using the default", e)
        PreviewTheme.DEFAULT.id
    } catch (e: LinkageError) {
        thisLogger().warn("Mermaid Companion preview: couldn't read the diagram theme, using the default", e)
        PreviewTheme.DEFAULT.id
    }

    /** The saved look with Pro (or a legacy installation that kept themes); classic otherwise. */
    private fun effectiveLook(): DiagramLook =
        if (ProGate.allowsThemes()) DiagramLook.current else DiagramLook.CLASSIC

    /** Like themeIdForPageLoad: never lets a settings or license failure end the first render. */
    private fun lookIdForPageLoad(): String = try {
        effectiveLook().id
    } catch (e: Exception) {
        thisLogger().warn("Mermaid Companion preview: couldn't read the diagram look, using classic", e)
        DiagramLook.CLASSIC.id
    } catch (e: LinkageError) {
        thisLogger().warn("Mermaid Companion preview: couldn't read the diagram look, using classic", e)
        DiagramLook.CLASSIC.id
    }

    private inner class LookAction(private val look: DiagramLook) : ToggleAction(look.displayName) {
        override fun isSelected(e: AnActionEvent): Boolean = effectiveLook() == look
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (!state) return
            if (!ProGate.allowsThemes()) {
                CheckLicense.requestLicense("Diagram looks are part of Mermaid Companion Pro, with the diagram themes.")
                return
            }
            DiagramLook.current = look
            js("window.gapHunterSetLook('${look.id}');")
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class ThemeAction(private val theme: PreviewTheme) : ToggleAction(theme.displayName) {
        override fun isSelected(e: AnActionEvent): Boolean = effectiveTheme() == theme
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (!state) return
            if (!ProGate.allowsThemes()) {
                CheckLicense.requestLicense("Diagram themes are part of Mermaid Companion Pro.")
                return
            }
            PreviewTheme.current = theme
            js("window.gapHunterSetTheme('${theme.id}');")
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class LayoutAction(private val layout: DiagramLayout) : ToggleAction(layout.displayName) {
        override fun isSelected(e: AnActionEvent): Boolean = DiagramLayout.effective() == layout
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (!state) return
            if (!ProGate.isOpen()) {
                CheckLicense.requestLicense("Choosing the layout engine is part of Mermaid Companion Pro.")
                return
            }
            DiagramLayout.current = layout
            js("window.gapHunterSetLayout('${layout.id}');")
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    /** Pro: mermaid.js's size limits, IDE-wide. Higher limits let bigger diagrams render, and take longer. */
    private inner class LimitsAction : DumbAwareAction("Size Limits...") {
        override fun actionPerformed(e: AnActionEvent) {
            if (!ProGate.isOpen()) {
                CheckLicense.requestLicense("Raising the size limits is part of Mermaid Companion Pro.")
                return
            }
            val now = RenderLimits.current
            val edges = Messages.showInputDialog(
                project,
                "Maximum edges (${RenderLimits.EDGES_RANGE.first} to ${RenderLimits.EDGES_RANGE.last}; mermaid's default is " +
                    "${RenderLimits.DEFAULT.maxEdges}). A diagram near 500 edges already takes several seconds to draw.",
                "Size Limits", null, now.maxEdges.toString(), limitValidator("Maximum edges", RenderLimits.EDGES_RANGE),
            ) ?: return
            val text = Messages.showInputDialog(
                project,
                "Maximum diagram length in characters (${RenderLimits.TEXT_RANGE.first} to ${RenderLimits.TEXT_RANGE.last}; " +
                    "mermaid's default is ${RenderLimits.DEFAULT.maxTextSize}).",
                "Size Limits", null, now.maxTextSize.toString(), limitValidator("Maximum length", RenderLimits.TEXT_RANGE),
            ) ?: return
            val next = RenderLimits(text.trim().toInt(), edges.trim().toInt())
            RenderLimits.current = next
            js("window.gapHunterSetLimits(${next.toJs()});")
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private fun limitValidator(name: String, range: IntRange) = object : com.intellij.openapi.ui.InputValidatorEx {
        override fun getErrorText(inputString: String): String? = RenderLimits.problem(name, inputString, range)
        override fun checkInput(inputString: String): Boolean = getErrorText(inputString) == null
        override fun canClose(inputString: String): Boolean = checkInput(inputString)
    }

    /** Pro: opens the project's `.mermaid-theme.json`, creating a starter one when there is none. */
    private inner class ProjectThemeAction : DumbAwareAction("Project Theme...") {
        override fun actionPerformed(e: AnActionEvent) {
            if (!ProGate.isOpen()) {
                CheckLicense.requestLicense("A project theme is part of Mermaid Companion Pro.")
                return
            }
            val existing = ProjectTheme.find(project)
            val target = existing ?: run {
                val dir = project.guessProjectDir() ?: return notify("Open a project folder to create a project theme.", NotificationType.WARNING)
                com.intellij.openapi.command.WriteCommandAction.writeCommandAction(project).withName("Create Project Theme")
                    .compute<VirtualFile, IOException> {
                        dir.createChildData(this, ProjectTheme.FILE_NAME).also {
                            com.intellij.openapi.vfs.VfsUtil.saveText(it, ProjectTheme.STARTER)
                        }
                    }
            }
            OpenFileDescriptor(project, target).navigate(true)
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class PngExportAction : DumbAwareAction("Export as PNG", null, AllIcons.FileTypes.Image) {
        override fun actionPerformed(e: AnActionEvent) = js("window.gapHunterExportPng(undefined, ${pngOptions().toJs()});")
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = pageLoaded
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    /**
     * The PNG options every export and copy sends to the page: the stored choice (or [scale] for a
     * copy at a named scale), cut down to what the license allows.
     */
    private fun pngOptions(scale: Int? = null): PngOptions {
        val stored = PngOptions.current
        return (if (scale == null) stored else stored.copy(scale = scale)).forTier(ProGate.allowsProPng())
    }

    private fun proPngLabel(scale: Int): String = if (scale > PngOptions.FREE_MAX_SCALE) "${scale}x, Pro" else "${scale}x"

    /** Copies at the scale it names, with the transparent-background choice of PNG Options. */
    private inner class CopyPngAction(private val scale: Int) : DumbAwareAction("Copy as PNG (${proPngLabel(scale)})") {
        override fun actionPerformed(e: AnActionEvent) {
            if (scale > PngOptions.FREE_MAX_SCALE && !ProGate.allowsProPng()) {
                CheckLicense.requestLicense("PNG at ${scale}x is part of Mermaid Companion Pro. 1x and 2x stay free.")
                return
            }
            js("window.gapHunterExportPng('copy', ${pngOptions(scale).toJs()});")
        }
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = pageLoaded
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class CopySvgAction : DumbAwareAction("Copy SVG Markup (Pro)") {
        override fun actionPerformed(e: AnActionEvent) {
            if (!ProGate.allowsSvgExport()) {
                CheckLicense.requestLicense("Copying SVG is part of Mermaid Companion Pro, like SVG export. PNG stays free.")
                return
            }
            js("window.gapHunterExportSvg('copy');")
        }
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = pageLoaded
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class CopyMarkdownAction : DumbAwareAction("Copy as Markdown Code Block") {
        override fun actionPerformed(e: AnActionEvent) {
            val text = document?.text
            if (text == null) {
                notify("This file's text isn't available, so there is nothing to copy.", NotificationType.WARNING)
                return
            }
            copyText(MarkdownFence.wrap(text), "Markdown code block copied to the clipboard.")
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class PngScaleAction(private val scale: Int) : ToggleAction("PNG Scale ${proPngLabel(scale)}") {
        override fun isSelected(e: AnActionEvent): Boolean = pngOptions().scale == scale
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (!state) return
            if (scale > PngOptions.FREE_MAX_SCALE && !ProGate.allowsProPng()) {
                CheckLicense.requestLicense("PNG at ${scale}x is part of Mermaid Companion Pro. 1x and 2x stay free.")
                return
            }
            PngOptions.current = PngOptions.current.copy(scale = scale)
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class TransparentBackgroundAction : ToggleAction("Transparent Background (Pro)") {
        override fun isSelected(e: AnActionEvent): Boolean = pngOptions().transparent
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (state && !ProGate.allowsProPng()) {
                CheckLicense.requestLicense("A transparent PNG background is part of Mermaid Companion Pro.")
                return
            }
            PngOptions.current = PngOptions.current.copy(transparent = state)
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private inner class SvgExportAction : DumbAwareAction("Export as SVG (Pro)", null, AllIcons.ToolbarDecorator.Export) {
        override fun actionPerformed(e: AnActionEvent) {
            if (!ProGate.allowsSvgExport()) {
                CheckLicense.requestLicense("SVG export is part of Mermaid Companion Pro. PNG export stays free.")
                return
            }
            js("window.gapHunterExportSvg();")
        }
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = pageLoaded
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    override fun getComponent(): JComponent = panel
    override fun getPreferredFocusedComponent(): JComponent = panel
    override fun getName(): String = "Preview"
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = file

    // A JBCefBrowser has a native Chromium process behind it -- not
    // disposing it here leaks that process every time a preview tab
    // closes, not just a cosmetic issue. The JS query is disposed with it
    // (JBCefJSQuery registers itself as a child of the browser).
    override fun dispose() {
        browser?.dispose()
        browser = null
    }
}
