package dev.gaphunter.mermaidcompanion.compare.git

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import dev.gaphunter.mermaidcompanion.compare.GitRevisionSource
import dev.gaphunter.mermaidcompanion.compare.Revision
import dev.gaphunter.mermaidcompanion.compare.RevisionContent
import dev.gaphunter.mermaidcompanion.compare.TestRepository
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/** The same reads as GitRevisionSourceTest, through the Git of a real (test) IDE and a project that uses it. */
class CompareWithRevisionIdeTest : HeavyPlatformTestCase() {
    private val accented = "docs/dise${Char(0xF1)}o [1].mmd"
    private val accentedBranch = "dise${Char(0xF1)}o/nuevo"
    private lateinit var repo: TestRepository

    override fun setUp() {
        super.setUp()
        val folder = File(createTempDir("repo").canonicalPath)
        repo = TestRepository(folder).init()
        repo.write("docs/flow.mmd", "flowchart TD\n  A-->B\n")
        repo.write(accented, "graph TD\n  A[${Char(0xF1)}]-->B\n")
        repo.commit("first")
        repo.git("switch", "-q", "-c", "feature")
        repo.write("docs/flow.mmd", "flowchart TD\n  A-->B\n  B-->C\n")
        repo.write("docs/new.mmd", "graph TD\n")
        repo.commit("second")
        repo.git("branch", accentedBranch, "main")
    }

    private fun virtual(path: String): VirtualFile =
        requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(if (path.isEmpty()) repo.root else File(repo.root, path)))

    private fun <T> offUiThread(work: () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { work() })
        PlatformTestUtil.waitWithEventsDispatching("the work didn't end", { future.isDone }, 60)
        return future.get(1, TimeUnit.SECONDS)
    }

    private fun useGit() {
        ProjectLevelVcsManager.getInstance(project).directoryMappings = listOf(VcsDirectoryMapping(repo.root.path.replace('\\', '/'), "Git"))
        val file = virtual("docs/flow.mmd")
        PlatformTestUtil.waitWithEventsDispatching("the IDE didn't see the repository", { ProjectLevelVcsManager.getInstance(project).getVcsFor(file) != null }, 30)
    }

    private fun source(path: String): GitRevisionSource? {
        val file = virtual(path)
        return offUiThread { CompareDiagramWithRevisionAction.sourceFor(project, file) }
    }

    fun testTheIdeReadsAnotherBranch() {
        useGit()
        val flow = requireNotNull(source("docs/flow.mmd"))
        val list = offUiThread { flow.list() }
        assertEquals("Last commit", list.first().label)
        assertEquals(setOf("main", "feature", accentedBranch), list.filter { it.kind == Revision.Kind.BRANCH }.map { it.label }.toSet())
        assertEquals("feature", list.single { it.current }.label)
        assertEquals(listOf("second", "first"), offUiThread { flow.history() }.map { it.detail })

        val main = requireNotNull(GitRevisionSource.initial(list))
        assertEquals("main", main.label)
        assertEquals(RevisionContent.Text("flowchart TD\n  A-->B\n"), offUiThread { flow.read(main) })
        assertEquals(RevisionContent.Text("flowchart TD\n  A-->B\n"), offUiThread { flow.read(list.single { it.label == accentedBranch }) })
    }

    fun testTheIdeTellsAMissingFileFromAnError() {
        useGit()
        val new = requireNotNull(source("docs/new.mmd"))
        assertEquals(RevisionContent.Missing, offUiThread { new.read(Revision(Revision.Kind.BRANCH, "refs/heads/main", "main")) })
        assertEquals(RevisionContent.Failed, offUiThread { new.read(Revision(Revision.Kind.BRANCH, "refs/heads/gone", "gone")) })
    }

    fun testTheIdeReadsANameWithAccentsSpacesAndBrackets() {
        useGit()
        val odd = requireNotNull(source(accented))
        val text = offUiThread { odd.read(Revision(Revision.Kind.BRANCH, "refs/heads/main", "main")) }
        assertEquals(RevisionContent.Text("graph TD\n  A[${Char(0xF1)}]-->B\n"), text)
    }

    fun testATypedNameIsFoundOrNot() {
        useGit()
        val flow = requireNotNull(source("docs/flow.mmd"))
        assertEquals(repo.git("rev-parse", "main"), offUiThread { flow.find("HEAD~1") }?.spec)
        assertNull(offUiThread { flow.find("nothing") })
        assertNull(offUiThread { flow.find("--all") })
    }

    fun testAFileOutsideGitHasNoSource() {
        assertNull(source("docs/flow.mmd"))
    }

    fun testTheActionIsInTheIde() {
        val action = ActionManager.getInstance().getAction("MermaidCompanion.CompareWithRevision")
        assertInstanceOf(action, CompareDiagramWithRevisionAction::class.java)
    }
}
