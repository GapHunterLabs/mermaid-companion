package dev.gaphunter.mermaidcompanion.compare.git

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.UiInterceptors
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.ui.UIUtil
import dev.gaphunter.mermaidcompanion.compare.CompareDiagramDialog
import dev.gaphunter.mermaidcompanion.compare.DiagramPane
import dev.gaphunter.mermaidcompanion.compare.Revision
import dev.gaphunter.mermaidcompanion.compare.TestRepository
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.handler.CefDisplayHandlerAdapter
import org.junit.Assume
import java.awt.Container
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.swing.JComponent
import javax.swing.JLabel

/** The whole dialog, with the real Git and the real embedded browser: a version is picked and both sides are read back. */
class CompareWithRevisionDialogTest : HeavyPlatformTestCase() {
    private lateinit var repo: TestRepository
    private lateinit var dialog: DialogWrapper
    private val browsers = mutableListOf<JBCefBrowser>()
    private val answers = ConcurrentHashMap<JBCefBrowser, String>()
    private val originalBrowser = DiagramPane.newBrowser
    private val originalPage = DiagramPane.page

    override fun setUp() {
        super.setUp()
        DiagramPane.newBrowser = {
            JBCefBrowser.createBuilder().setOffScreenRendering(true).build().also { b ->
                browsers += b
                b.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
                    override fun onConsoleMessage(c: CefBrowser?, level: CefSettings.LogSeverity?, message: String?, source: String?, line: Int): Boolean {
                        if (message?.startsWith(ANSWER) == true) answers[b] = message.removePrefix(ANSWER)
                        return true
                    }
                }, b.cefBrowser)
            }
        }
        repo = TestRepository(File(createTempDir("repo").canonicalPath)).init()
        repo.write("flow.mmd", "flowchart TD\n  A-->B\n  B-->X\n")
        repo.commit("first")
        repo.git("switch", "-q", "-c", "feature")
        repo.write("flow.mmd", "flowchart TD\n  A-->B\n  B-->C\n")
        repo.write("new.mmd", "flowchart TD\n  N-->M\n")
        repo.commit("second")
    }

    override fun tearDown() {
        try {
            DiagramPane.newBrowser = originalBrowser
            DiagramPane.page = originalPage
            if (::dialog.isInitialized && !dialog.isDisposed) dialog.close(DialogWrapper.OK_EXIT_CODE)
        } finally {
            super.tearDown()
        }
    }

    private fun open(path: String) {
        Assume.assumeTrue("JCEF is not available here", DiagramRenderer.isSupported())
        val file = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(repo.root, path)))
        val vcs = ProjectLevelVcsManager.getInstance(project)
        vcs.directoryMappings = listOf(VcsDirectoryMapping(repo.root.path.replace('\\', '/'), "Git"))
        waitUntil("the IDE didn't see the repository") { vcs.getVcsFor(file) != null }
        val work = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            requireNotNull(CompareDiagramWithRevisionAction.sourceFor(project, file)).let { it to it.list() }
        })
        waitUntil("Git didn't answer") { work.isDone }
        val (source, revisions) = work.get(1, TimeUnit.SECONDS)
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<CompareDiagramDialog>(CompareDiagramDialog::class.java) {
            override fun doIntercept(component: CompareDiagramDialog) { dialog = component }
        })
        CompareDiagramDialog.open(project, file, source, revisions)
        // What showing the dialog does.
        browsers.forEach { it.cefBrowser.createImmediately() }
    }

    private fun waitUntil(message: String, condition: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(message, condition, 60)

    /** What the dialog holds. Without a window it isn't in a content panel, so it is found from one of its browsers. */
    private val content get() = generateSequence<Container>(browsers.first().component) { it.parent }.last() as JComponent

    @Suppress("UNCHECKED_CAST")
    private val combo get() = UIUtil.findComponentsOfType(content, ComboBox::class.java).single() as ComboBox<Revision>
    private val labels get() = UIUtil.findComponentsOfType(content, JLabel::class.java).filter { it.isVisible }.map { it.text }

    private fun pick(label: String) {
        combo.selectedItem = (0 until combo.itemCount).map { combo.getItemAt(it) }.first { it.label == label }
    }

    /** `older|newer`, each side as its nodes and how they are outlined. */
    private fun drawn(): String {
        browsers.forEach { it.cefBrowser.executeJavaScript(READ, it.cefBrowser.url, 0) }
        return browsers.joinToString("|") { answers[it] ?: "nothing" }
    }

    private fun assertDrawn(expected: String) {
        var last = ""
        try {
            waitUntil(expected) { drawn().also { last = it; Thread.sleep(50) } == expected }
        } catch (e: AssertionError) {
            assertEquals(expected, last)
        }
    }

    fun testPickingAnotherVersionDrawsItInTheSameDialog() {
        open("flow.mmd")
        assertEquals("main", (combo.selectedItem as Revision).label)
        assertDrawn("A B:changed X:removed|A B:changed C:added")
        assertTrue(labels.toString(), "1 added, 1 removed, 1 changed" in labels)
        assertTrue(labels.toString(), "flow.mmd (main)" in labels && "flow.mmd (now)" in labels)

        pick("Last commit")
        assertDrawn("A B C|A B C")
        assertTrue(labels.toString(), "No node was added, removed or changed" in labels)
        assertTrue(labels.toString(), "flow.mmd (the last commit)" in labels)

        pick("main")
        assertDrawn("A B:changed X:removed|A B:changed C:added")
    }

    fun testADiagramThatIsNotInTheVersionIsAllNew() {
        open("new.mmd")
        assertDrawn("|M:added N:added")
        assertTrue(labels.toString(), "new.mmd isn't in main: everything in it is new." in labels)
        assertTrue(labels.toString(), "2 added, 0 removed, 0 changed" in labels)

        pick("feature")
        assertDrawn("M N|M N")
        assertFalse(labels.toString(), labels.any { "everything in it is new" in it })
    }

    fun testTheCommitsOfTheFileJoinTheList() {
        open("flow.mmd")
        waitUntil("the commits didn't arrive") { (0 until combo.itemCount).count { combo.getItemAt(it).kind == Revision.Kind.COMMIT } == 2 }
        assertEquals("first", combo.getItemAt(combo.itemCount - 1).detail)
        assertEquals("the version in use doesn't change", "main", (combo.selectedItem as Revision).label)
    }

    /** The page is large. On a slow disk the browser has time to finish its first, empty page before it gets this one. */
    fun testAPageThatArrivesLateIsStillDrawn() {
        DiagramPane.page = { Thread.sleep(4_000); originalPage() }
        open("flow.mmd")
        assertDrawn("A B:changed X:removed|A B:changed C:added")
    }

    private companion object {
        const val ANSWER = "compare-test:"

        /** The nodes of the diagram on the page by name, each with its outline. */
        const val READ = "console.log('$ANSWER' + Array.from(document.querySelectorAll('#stage g.node')).map(function (n) {" +
            " var k = ['added', 'removed', 'changed'].filter(function (c) { return n.classList.contains('gh-diff-' + c); });" +
            " return n.textContent.trim() + (k.length ? ':' + k.join('+') : ''); }).sort().join(' '));"
    }
}
