package dev.gaphunter.mermaidcompanion.problems

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.replaceService
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import dev.gaphunter.mermaidcompanion.export.ExportResult
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import org.junit.Assume
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CompletableFuture

/** What "Check Mermaid Diagrams" looks at in a real project, and what its list does; only the drawing is fake. */
class DiagramCheckRunnerTest : HeavyPlatformTestCase() {
    private val license = ProGate.licenseCheck
    private lateinit var root: Path
    private lateinit var runner: DiagramCheckRunner
    private val drawn = Collections.synchronizedList(ArrayList<String>())
    private val told = Collections.synchronizedList(ArrayList<String>())
    private val shown = Collections.synchronizedList(ArrayList<Pair<DiagramCheck.Report, List<String>>>())

    private inner class Fake : DiagramCheck.Drawer {
        override fun awaitReady() = true
        override fun close() = Unit
        override fun export(text: String, format: ExportFormat): CompletableFuture<ExportResult> {
            drawn += text.trim()
            return CompletableFuture.completedFuture(if ("bad" in text) ExportResult.Failed("Parse error on line 2: nope") else ExportResult.Svg("<svg/>"))
        }
    }

    override fun setUp() {
        super.setUp()
        Assume.assumeTrue("JCEF is not available here", DiagramRenderer.isSupported())
        ProGate.licenseCheck = { true }
        root = Files.createTempDirectory("mermaid-check").toRealPath()
        runner = project.service()
        runner.newDrawer = { Fake() }
        runner.show = { report, notRead -> shown += report to notRead }
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "Mermaid Companion") told += notification.content
            }
        })
    }

    override fun tearDown() {
        try {
            ProGate.licenseCheck = license
        } finally {
            super.tearDown()
        }
    }

    private fun file(name: String, text: String): VirtualFile {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    private fun rootFile() = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < end)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    fun testTheWholeProjectWithoutItsExcludedFolders() {
        file("docs/a.mmd", "pie a")
        file("docs/README.md", "```mermaid\npie b\n```\n")
        file("docs/README.rendered.md", "```mermaid\npie copy\n```\n")
        file("build/c.mmd", "pie excluded")
        file("docs/big.md", "x".repeat(1_000_001))
        PsiTestUtil.addContentRoot(module, rootFile())
        PsiTestUtil.addExcludedRoot(module, rootFile().findChild("build")!!)
        runner.check(null)
        waitUntil("nothing shown") { shown.size == 1 }
        assertEquals(setOf("pie a", "pie b"), drawn.toSet())
        assertEquals(listOf("big.md"), shown[0].second)
    }

    fun testOnlyTheSelectionAndTheTextOfTheEditor() {
        val a = file("a.mmd", "pie a")
        file("b.mmd", "pie b")
        WriteAction.run<RuntimeException> { FileDocumentManager.getInstance().getDocument(a)!!.setText("pie not saved") }
        runner.check(listOf(a))
        waitUntil("nothing shown") { shown.size == 1 }
        runner.checkAgain()
        waitUntil("not checked again") { shown.size == 2 }
        assertEquals(listOf("pie not saved", "pie not saved"), drawn.toList())
    }

    fun testASelectionThatWasDeletedIsNotCheckedAgain() {
        val a = file("a.mmd", "pie a")
        runner.check(listOf(a))
        waitUntil("nothing shown") { shown.size == 1 }
        WriteAction.run<Exception> { a.delete(this) }
        runner.checkAgain()
        waitUntil("nothing said") { told.isNotEmpty() }
        assertEquals(listOf("No Mermaid diagrams found."), told.toList())
    }

    fun testNothingIsReadWithoutALicense() {
        val a = file("a.mmd", "pie a")
        ProGate.licenseCheck = { false }
        try {
            runner.check(listOf(a))
        } catch (e: Throwable) {
            // The license dialog can't open in a test.
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertTrue(drawn.isEmpty() && shown.isEmpty())
    }

    fun testAProblemOpensItsLine() {
        val md = file("a.md", "# A\n\n```mermaid\npie\nbad\n```\n")
        runner.check(listOf(md))
        waitUntil("nothing shown") { shown.size == 1 }
        val panel = DiagramProblemsPanel(project, shown[0].first, shown[0].second)
        assertEquals("1 diagram checked, 1 can't be drawn.", panel.summary.text)
        assertTrue(panel.place(panel.list.selectedValue), panel.place(panel.list.selectedValue).endsWith("/a.md:5"))
        assertTrue(panel.openSelected())
        val editor = FileEditorManager.getInstance(project).selectedTextEditor!!
        assertEquals(4, editor.caretModel.logicalPosition.line)
        FileEditorManager.getInstance(project).closeFile(md)
        WriteAction.run<Exception> { md.delete(this) }
        assertFalse(panel.openSelected())
        assertFalse(DiagramProblemsPanel(project, DiagramCheck.Report(1, emptyList()), emptyList()).openSelected())
    }

    fun testThePlatformWindowTakesTheList() {
        val declared = ToolWindowEP.EP_NAME.extensionList.single { it.id == DiagramProblemsWindow.ID }
        val factory = declared.getToolWindowFactory(declared.pluginDescriptor)
        assertTrue(factory is DiagramProblemsWindowFactory)
        assertFalse("hidden until there was a check", factory.shouldBeAvailable(project))
        val window = ToolWindowHeadlessManagerImpl.MockToolWindow(project)
        project.replaceService(ToolWindowManager::class.java, object : ToolWindowHeadlessManagerImpl(project) {
            override fun getToolWindow(id: String?): ToolWindow? = window.takeIf { id == DiagramProblemsWindow.ID }
        }, testRootDisposable)
        for (n in 1..2) {
            DiagramProblemsWindow.show(project, DiagramCheck.Report(n, emptyList()), emptyList())
            val panel = window.contentManager.contents.single().component as DiagramProblemsPanel
            assertTrue(panel.summary.text, panel.summary.text.startsWith("$n diagram"))
            assertSame("the keyboard goes to the list", panel.list, window.contentManager.contents.single().preferredFocusableComponent)
        }
    }
}
