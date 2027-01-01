package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.MermaidPreviewFileEditor
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** Export on Save with the real browser (JCEF): left out of the CI job, like DiagramRendererTest. */
class ExportOnSaveBrowserTest : HeavyPlatformTestCase() {
    private val license = ProGate.licenseCheck
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        ProGate.licenseCheck = { true }
        dir = createTempDir("docs").canonicalFile.toPath()
    }

    override fun tearDown() {
        try {
            ProGate.licenseCheck = license
        } finally {
            super.tearDown()
        }
    }

    private fun diagram(text: String): VirtualFile {
        Files.writeString(dir.resolve("flow.mmd"), text)
        val file = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir.resolve("flow.mmd")))
        ExportFormat.entries.forEach { project.service<AutoSyncSettings>().setEnabled(file.url, it, true) }
        return file
    }

    private fun save(file: VirtualFile, text: String) {
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
        FileDocumentManager.getInstance().saveDocument(document)
    }

    private fun exported(text: String): Boolean {
        val svg = dir.resolve("flow.svg")
        val png = dir.resolve("flow.png")
        return Files.exists(svg) && Files.exists(png) && ExportStamp.readSvg(Files.readString(svg)) == ExportStamp.of(text) &&
            ExportStamp.readPng(Files.readAllBytes(png)) == ExportStamp.of(text)
    }

    fun testWithoutAPreviewTheHiddenRendererExports() {
        val file = diagram("flowchart TD\n  A --> B\n")
        save(file, "flowchart TD\n  start[Start] --> done[Done]\n")
        PlatformTestUtil.waitWithEventsDispatching("not exported", { exported("flowchart TD\n  start[Start] --> done[Done]\n") }, 60)
        assertTrue(Files.readString(dir.resolve("flow.svg")).contains("Start"))
    }

    /**
     * One save, one export: the hidden renderer leaves a file to its Preview, but only while the page of that Preview
     * is up. A browser without a window never loads its page, so the test says when it is.
     */
    fun testTheHiddenRendererLeavesTheFileToAPreviewThatIsUp() {
        val hidden = AtomicInteger()
        project.service<ExportOnSave>().newExporter = { hidden.incrementAndGet(); null }
        val file = diagram("flowchart TD\n  A --> B\n")
        // The editor manager of the tests only opens the text tab: this one is the IDE's.
        val manager = FileEditorManagerImpl(project, (project as ComponentManagerEx).getCoroutineScope())
        project.replaceService(FileEditorManager::class.java, manager, testRootDisposable)
        manager.openFile(file, true)
        val preview = manager.getAllEditors(file).filterIsInstance<MermaidPreviewFileEditor>().single()

        assertFalse(preview.exportsOnSave)
        save(file, "flowchart TD\n  A --> C\n")
        PlatformTestUtil.waitWithEventsDispatching("a Preview that isn't up kept the export", { hidden.get() == 1 }, 20)

        MermaidPreviewFileEditor::class.java.getDeclaredField("pageLoaded").apply { isAccessible = true }.setBoolean(preview, true)
        save(file, "flowchart TD\n  A --> D\n")
        val end = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(10)
        }
        assertEquals("exported twice", 1, hidden.get())

        manager.closeFile(file)
        assertEquals(0, manager.getAllEditors(file).size)
        save(file, "flowchart TD\n  A --> E\n")
        PlatformTestUtil.waitWithEventsDispatching("nobody exported after the Preview was closed", { hidden.get() == 2 }, 20)
    }
}
