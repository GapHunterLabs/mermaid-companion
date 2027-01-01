package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.ui.EditorNotificationsImpl
import com.intellij.ui.HyperlinkLabel
import com.intellij.util.ui.UIUtil
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent

/** The line on top of a diagram with real files: when it is shown, what it says, and when it goes away. */
class StaleExportNoticeTest : HeavyPlatformTestCase() {
    private val old = "flowchart TD\n  A --> B\n"
    private val now = "flowchart TD\n  A --> C\n"
    private val license = ProGate.licenseCheck
    private val exportsTake = StaleExportNotice.exportsTakeMs
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        ProGate.licenseCheck = { true }
        dir = createTempDir("docs").canonicalFile.toPath()
    }

    override fun tearDown() {
        try {
            ProGate.licenseCheck = license
            StaleExportNotice.exportsTakeMs = exportsTake
        } finally {
            super.tearDown()
        }
    }

    private fun write(name: String, text: String): VirtualFile {
        Files.writeString(dir.resolve(name), text)
        val file = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir.resolve(name)))
        // A file the IDE already knew isn't read again by the line above.
        file.refresh(false, false)
        return file
    }

    private fun export(name: String, source: String?): VirtualFile = write(name, String(ExportStamp.svgFile("<svg></svg>", source)))

    /** The registered provider, as the IDE asks it. */
    private fun panel(file: VirtualFile): EditorNotificationPanel? {
        val provider = EditorNotificationProvider.EP_NAME.getExtensions(project).filterIsInstance<StaleExportNotice>().single()
        val editor = FileEditorManager.getInstance(project).openFile(file, false).first()
        return provider.collectNotificationData(project, file)?.apply(editor) as EditorNotificationPanel?
    }

    private fun link(panel: JComponent, text: String) = UIUtil.findComponentsOfType(panel, HyperlinkLabel::class.java).first { it.text == text }

    fun testItNamesTheFilesThatAreBehind() {
        val file = write("flow.mmd", now)
        export("flow.svg", old)
        assertEquals("flow.svg was exported from an earlier version of this diagram.", panel(file)!!.text)
        export("flow.svg", now)
        assertNull(panel(file))
    }

    fun testItIsSilentWithoutALicenseOrAFingerprint() {
        val file = write("flow.mmd", now)
        export("flow.svg", null)
        assertNull(panel(file))
        export("flow.svg", old)
        assertNotNull(panel(file))
        for (answer in listOf(false, null)) {
            ProGate.licenseCheck = { answer }
            assertNull(panel(file))
        }
    }

    /** What is being typed isn't compared until it is saved. */
    fun testItComparesTheSavedFile() {
        val file = write("flow.mmd", old)
        export("flow.svg", old)
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(now) }
        assertNull(panel(file))
        FileDocumentManager.getInstance().saveDocument(document)
        assertNotNull(panel(file))
    }

    fun testHideLastsUntilTheDiagramChanges() {
        val file = write("flow.mmd", now)
        export("flow.svg", old)
        link(panel(file)!!, "Hide").doClick()
        assertNull(panel(file))
        write("flow.mmd", now.replace("C", "D"))
        assertNotNull(panel(file))
    }

    fun testAMarkdownFileIsLookedAtBlockByBlock() {
        val file = write("README.md", "```mermaid\n$old```\n\n```mermaid\n$now```\n")
        export("README-mermaid-1.svg", old)
        export("README-mermaid-2.svg", old)
        assertEquals("README-mermaid-2.svg was exported from an earlier version of this diagram.", panel(file)!!.text)
        assertNull(panel(write("notes.txt", now)))
    }

    fun testTheMessageCountsThem() {
        assertEquals("a.svg and a.png were exported from an earlier version of this file.", StaleExportNotice.message(listOf("a.svg", "a.png")))
        assertEquals("a.svg and 2 more files were exported from an earlier version of this file.", StaleExportNotice.message(listOf("a.svg", "b", "c")))
    }

    /** The IDE shows and removes it by itself when the files change on disk, without the editor being reopened. */
    fun testItFollowsTheFilesOnDisk() {
        val file = write("flow.mmd", now)
        export("flow.svg", now)
        val editor = FileEditorManager.getInstance(project).openFile(file, true).first()
        assertFalse(shown(editor))
        export("flow.svg", old)
        PlatformTestUtil.waitWithEventsDispatching("the line didn't show", { shown(editor) }, 20)
        export("flow.svg", now)
        PlatformTestUtil.waitWithEventsDispatching("the line didn't go away", { !shown(editor) }, 20)
    }

    /** After "Export again" the line goes away by itself: the export is written behind the IDE's back. */
    fun testItGoesAwayAfterExportingAgain() {
        val file = write("flow.mmd", now)
        export("flow.svg", old)
        val editor = FileEditorManager.getInstance(project).openFile(file, true).first()
        PlatformTestUtil.waitWithEventsDispatching("the line didn't show", { shown(editor) }, 20)
        val plan = BatchExport.planAgain(StaleExportNotice.savedSource(file)!!, setOf(dir.resolve("flow.svg")))
        val exporter = DiagramExporter { text, _ -> java.util.concurrent.CompletableFuture.completedFuture(ExportResult.Svg("<svg></svg>", text)) }
        assertEquals(1, BatchExport.run(plan, exporter).written)
        BatchExportAction.tellTheIde(plan)
        PlatformTestUtil.waitWithEventsDispatching("the line didn't go away", { !shown(editor) }, 20)
    }

    /** What the IDE itself put on top of [editor]. */
    private fun shown(editor: FileEditor): Boolean =
        (EditorNotifications.getInstance(project) as EditorNotificationsImpl).getNotificationPanels(editor).keys.any { it == StaleExportNotice::class.java }

    /** With Export on Save on, the exports are on their way after a save: the line waits for them. */
    fun testItWaitsForExportOnSave() {
        val file = write("flow.mmd", old)
        export("flow.svg", old)
        project.service<AutoSyncSettings>().setEnabled(file.url, ExportFormat.SVG, true)
        StaleExportNotice.exportsTakeMs = 4_000
        val editor = FileEditorManager.getInstance(project).openFile(file, true).first()
        write("flow.mmd", now)
        // Whoever asks: the IDE looks again for reasons of its own too.
        EditorNotifications.getInstance(project).updateAllNotifications()
        val end = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertFalse("it flashed before the exports had time to arrive", shown(editor))
            Thread.sleep(20)
        }
        PlatformTestUtil.waitWithEventsDispatching("the exports never came and nothing was said", { shown(editor) }, 20)
    }
}
