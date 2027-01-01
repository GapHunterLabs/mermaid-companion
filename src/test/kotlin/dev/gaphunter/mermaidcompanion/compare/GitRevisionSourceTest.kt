package dev.gaphunter.mermaidcompanion.compare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Reads the versions of a file from real repositories. */
class GitRevisionSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var repo: TestRepository

    @Before
    fun setUp() {
        assumeTrue("git is not installed", TestRepository.available())
        repo = TestRepository(folder.newFolder("repo")).init()
    }

    private fun branch(name: String) = Revision(Revision.Kind.BRANCH, "refs/heads/$name", name)
    private fun textIn(path: String, revision: Revision) = (repo.source(path).read(revision) as RevisionContent.Text).text

    private fun twoBranches() {
        repo.write("docs/flow.mmd", "flowchart TD\n  A-->B\n")
        repo.commit("first")
        repo.git("switch", "-q", "-c", "feature/x")
        repo.write("docs/flow.mmd", "flowchart TD\n  A-->B\n  B-->C\n")
        repo.write("docs/new.mmd", "flowchart TD\n  N-->M\n")
        repo.commit("second")
    }

    // --- reading ---

    @Test
    fun readsTheFileOfAnotherBranch() {
        twoBranches()
        assertEquals("flowchart TD\n  A-->B\n", textIn("docs/flow.mmd", branch("main")))
        assertEquals("flowchart TD\n  A-->B\n  B-->C\n", textIn("docs/flow.mmd", branch("feature/x")))
    }

    @Test
    fun aFileThatIsNotInTheBranchIsMissingAndNotAnError() {
        twoBranches()
        assertEquals(RevisionContent.Missing, repo.source("docs/new.mmd").read(branch("main")))
        assertEquals(RevisionContent.Missing, repo.source("nowhere/none.mmd").read(branch("main")))
    }

    @Test
    fun aBranchThatIsGoneIsAnErrorAndNotAMissingFile() {
        twoBranches()
        assertEquals(RevisionContent.Failed, repo.source("docs/flow.mmd").read(branch("deleted")))
    }

    @Test
    fun aFolderThatIsNotARepositoryIsAnError() {
        val outside = TestRepository(folder.newFolder("outside"))
        // The temp folder must not be inside a repository for this to mean anything.
        assumeTrue(outside.text(GitQuery.REV_PARSE, listOf("--show-toplevel")) == null)
        assertEquals(RevisionContent.Failed, outside.source("flow.mmd").read(branch("main")))
        assertEquals(emptyList<Revision>(), outside.source("flow.mmd").list())
        assertEquals(emptyList<Revision>(), outside.source("flow.mmd").history())
        assertNull(outside.source("flow.mmd").find("main"))
    }

    @Test
    fun aPathWithBackslashesIsRefused() {
        // Git would answer "not in main" and every node would look new.
        for (path in listOf("docs\\flow.mmd", "\\flow.mmd", "/docs/flow.mmd", "")) {
            assertThrows(path, IllegalArgumentException::class.java) { repo.source(path) }
        }
    }

    @Test
    fun namesWithSpacesAccentsAndPatternsAreReadLiterally() {
        val names = listOf("my flow.mmd", "dise${Char(0xF1)}o.mmd", "[a].mmd", "-dash.mmd", "a&b'c.mmd", "%PATH%.mmd")
        names.forEach { repo.write("docs/$it", "graph TD\n  ${it.length}-->x\n") }
        repo.write("docs/a.mmd", "graph TD\n  other-->y\n")
        repo.commit("names")
        for (name in names) assertEquals(name, "graph TD\n  ${name.length}-->x\n", textIn("docs/$name", branch("main")))
    }

    @Test
    fun aPatternNeverMatchesAnotherFile() {
        repo.write("docs/a.mmd", "graph TD\n  other-->y\n")
        repo.commit("only a")
        assertEquals(RevisionContent.Missing, repo.source("docs/[a].mmd").read(branch("main")))
        assertEquals(1, repo.source("docs/a.mmd").history().size)
        assertEquals(0, repo.source("docs/[a].mmd").history().size)
    }

    @Test
    fun aFolderALinkAndASubmoduleAreNotFiles() {
        repo.write("dir.mmd/inside.txt", "x")
        repo.commit("first")
        val blob = repo.git("hash-object", "-w", "dir.mmd/inside.txt")
        repo.git("update-index", "--add", "--cacheinfo", "120000,$blob,link.mmd")
        repo.git("update-index", "--add", "--cacheinfo", "160000,${repo.git("rev-parse", "HEAD")},sub.mmd")
        repo.git("commit", "-q", "-m", "link and submodule")
        for (path in listOf("dir.mmd", "link.mmd", "sub.mmd")) {
            assertEquals(path, RevisionContent.NotAFile, repo.source(path).read(branch("main")))
        }
    }

    @Test
    fun theSizeLimitIsOneMillionBytes() {
        val head = "graph TD\n"
        for ((name, size) in listOf("under" to 999_999, "limit" to 1_000_000, "over" to 1_000_001)) {
            repo.write("$name.mmd", head + "x".repeat(size - head.length))
        }
        repo.write("empty.mmd", "")
        repo.commit("sizes")
        assertEquals(999_999, textIn("under.mmd", branch("main")).length)
        assertEquals(1_000_000, textIn("limit.mmd", branch("main")).length)
        repo.asked.clear()
        assertEquals(RevisionContent.TooLarge, repo.source("over.mmd").read(branch("main")))
        assertFalse("a file over the limit is never read", repo.asked.any { it.first() == "cat-file" })
        assertEquals("", textIn("empty.mmd", branch("main")))
    }

    @Test
    fun encodingsAndLineEndingsAreTheOnesOfTheEditor() {
        val text = "graph TD\n  A[Dise${Char(0xF1)}o]-->B\n"
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        repo.write("crlf.mmd", text.replace("\n", "\r\n"))
        repo.write("bom.mmd", bom + text.toByteArray())
        repo.write("utf16.mmd", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE))
        repo.write("latin.mmd", text.toByteArray(Charsets.ISO_8859_1))
        repo.commit("encodings")
        for (name in listOf("crlf", "bom", "utf16")) assertEquals(name, text, textIn("$name.mmd", branch("main")))
        val latin = repo.source("latin.mmd", Charsets.ISO_8859_1).read(branch("main")) as RevisionContent.Text
        assertEquals(text, latin.text)
    }

    @Test
    fun aBranchNamedLikeAnOptionIsOnlyAName() {
        twoBranches()
        repo.git("update-ref", "refs/heads/--output=stolen.txt", "main")
        val odd = repo.source("docs/flow.mmd").list().single { it.label == "--output=stolen.txt" }
        assertEquals("refs/heads/--output=stolen.txt", odd.spec)
        assertEquals("flowchart TD\n  A-->B\n", textIn("docs/flow.mmd", odd))
        assertFalse(File(repo.root, "stolen.txt").exists())
    }

    @Test
    fun aRevisionThatIsNotAFullNameOrAHashIsRefused() {
        twoBranches()
        for (spec in listOf("--output=stolen.txt", "main", "", "HEAD~1", "abc", "heads/main")) {
            assertThrows(spec, IllegalArgumentException::class.java) {
                repo.source("docs/flow.mmd").read(Revision(Revision.Kind.BRANCH, spec, spec))
            }
        }
        assertFalse(File(repo.root, "stolen.txt").exists())
    }

    // --- what is offered ---

    @Test
    fun offersTheLastCommitBranchesAndTags() {
        twoBranches()
        repo.git("tag", "v1", "main")
        repo.git("tag", "-a", "v2", "-m", "annotated", "feature/x")
        repo.git("update-ref", "refs/remotes/origin/main", "main")
        repo.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
        val list = repo.source("docs/flow.mmd").list()

        assertEquals(Revision(Revision.Kind.LAST_COMMIT, "HEAD", "Last commit"), list.first())
        fun labels(kind: Revision.Kind) = list.filter { it.kind == kind }.map { it.label }.toSet()
        assertEquals(setOf("main", "feature/x"), labels(Revision.Kind.BRANCH))
        assertEquals("origin/HEAD is only another name", setOf("origin/main"), labels(Revision.Kind.REMOTE_BRANCH))
        assertEquals(setOf("v1", "v2"), labels(Revision.Kind.TAG))
        assertEquals("feature/x", list.single { it.current }.label)
        for (r in list) assertTrue(r.label, repo.source("docs/flow.mmd").read(r) is RevisionContent.Text)
        assertFalse("the history of a file can take long", repo.asked.any { it.first() == "log" })
    }

    @Test
    fun theHistoryHasOnlyTheCommitsOfThisFile() {
        twoBranches()
        val history = repo.source("docs/flow.mmd").history()
        assertEquals(listOf("second", "first"), history.map { it.detail })
        assertEquals(listOf("second"), repo.source("docs/new.mmd").history().map { it.detail })
        assertEquals(emptyList<Revision>(), repo.source("docs/none.mmd").history())
        assertEquals("flowchart TD\n  A-->B\n", textIn("docs/flow.mmd", history.last()))
    }

    @Test
    fun aRepositoryWithoutCommitsOffersNothing() {
        assertEquals(emptyList<Revision>(), repo.source("flow.mmd").list())
        assertEquals(emptyList<Revision>(), repo.source("flow.mmd").history())
    }

    @Test
    fun aTagThatIsNotACommitIsAnErrorWhenItIsPicked() {
        twoBranches()
        repo.git("tag", "blob", repo.git("rev-parse", "main:docs/flow.mmd"))
        val tag = repo.source("docs/flow.mmd").list().single { it.label == "blob" }
        assertEquals(RevisionContent.Failed, repo.source("docs/flow.mmd").read(tag))
    }

    @Test
    fun aCommitMessageIsKeptAsItIs() {
        val message = "<html><b>x</b>\ty"
        repo.write("flow.mmd", "graph TD\n")
        repo.commit(message)
        assertEquals(message, repo.source("flow.mmd").history().single().detail)
    }

    @Test
    fun theCommitsOfAFileStopAtThirty() {
        for (i in 1..31) {
            repo.write("flow.mmd", "graph TD\n  A$i-->B\n")
            repo.commit("c$i")
        }
        val commits = repo.source("flow.mmd").history()
        assertEquals(30, commits.size)
        assertEquals("c31" to "c2", commits.first().detail to commits.last().detail)
    }

    // --- a name that is typed ---

    @Test
    fun aTypedNameBecomesAHash() {
        twoBranches()
        repo.git("tag", "-a", "v2", "-m", "annotated", "main")
        val source = repo.source("docs/flow.mmd")
        val main = repo.git("rev-parse", "main")
        for (typed in listOf("main", "  main ", "v2", "HEAD~1", "feature/x^", main, main.take(8))) {
            assertEquals(typed, Revision(Revision.Kind.COMMIT, main, typed.trim()), source.find(typed))
        }
    }

    @Test
    fun aTypedNameThatIsNotOneCommitIsNotFound() {
        twoBranches()
        val source = repo.source("docs/flow.mmd")
        for (typed in listOf("none", "HEAD~9", "main..feature/x", "^main", "HEAD:docs", "HEAD:docs/flow.mmd", "main feature/x")) {
            assertNull(typed, source.find(typed))
        }
    }

    @Test
    fun aTypedNameThatCouldBeAnOptionNeverReachesGit() {
        twoBranches()
        repo.asked.clear()
        for (typed in listOf("", "   ", "-x", "--output=stolen.txt", "  --all", "a\nb", "a${Char(0)}b", "x".repeat(251))) {
            assertNull(typed, repo.source("docs/flow.mmd").find(typed))
        }
        assertEquals(emptyList<List<String>>(), repo.asked)
    }

    @Test
    fun theLengthLimitOfATypedNameIsInclusive() {
        assertNull(GitRevisionSource.problemWith("x".repeat(249)))
        assertNull(GitRevisionSource.problemWith("x".repeat(250)))
        assertNotNull(GitRevisionSource.problemWith("x".repeat(251)))
    }

    // --- what the dialog opens with ---

    private val last = Revision(Revision.Kind.LAST_COMMIT, "HEAD", "Last commit")
    private fun remote(name: String) = Revision(Revision.Kind.REMOTE_BRANCH, "refs/remotes/$name", name)

    @Test
    fun opensWithTheMainBranch() {
        val feature = branch("feature").copy(current = true)
        assertEquals("main", GitRevisionSource.initial(listOf(last, feature, branch("main")))?.label)
        assertEquals("master", GitRevisionSource.initial(listOf(last, feature, branch("master")))?.label)
        assertEquals("main", GitRevisionSource.initial(listOf(last, branch("master"), branch("main")))?.label)
        assertEquals("origin/main", GitRevisionSource.initial(listOf(last, feature, remote("origin/main")))?.label)
    }

    @Test
    fun opensWithTheLastCommitWhenThereIsNoOtherMainBranch() {
        val onMain = branch("main").copy(current = true)
        assertEquals(last, GitRevisionSource.initial(listOf(last, onMain, branch("feature"), remote("origin/main"))))
        assertEquals(last, GitRevisionSource.initial(listOf(last, branch("maintenance"), remote("upstream/main"))))
        assertEquals(last, GitRevisionSource.initial(listOf(last, Revision(Revision.Kind.TAG, "refs/tags/main", "main"))))
        assertNull(GitRevisionSource.initial(emptyList()))
    }

    // --- answers that don't look like Git's ---

    @Test
    fun linesThatAreNotARefOrACommitAreLeftOut() {
        val refs = listOf("", "x", "\t\t", "*\trefs/heads/a\t", " \trefs/tags/b\t", " \trefs/headsX/c\t", " \trefs/heads/d\trefs/heads/a")
        assertEquals(listOf("a"), GitRevisionSource.parseRefs(refs.joinToString("\n"), "refs/heads", Revision.Kind.BRANCH).map { it.label })
        val hash = "a".repeat(40)
        val log = listOf("", "zz\tzz\tx", "$hash\taaaaaaa", "$hash\taaaaaaa\t", "$hash\taaaaaaa\tone\ttwo")
        assertEquals(listOf("", "one\ttwo"), GitRevisionSource.parseLog(log.joinToString("\n")).map { it.detail })
    }

    @Test
    fun anAnswerThatCannotBeReadIsAnError() {
        val hash = "a".repeat(40)
        val answers = mapOf(
            "garbage" to RevisionContent.Failed,
            "100644 blob $hash       -\tflow.mmd" to RevisionContent.Failed,
            "100644 blob $hash 99999999999999999999\tflow.mmd" to RevisionContent.Failed,
            "" to RevisionContent.Missing,
        )
        for ((answer, expected) in answers) {
            val git = object : GitRunner {
                override fun text(query: GitQuery, args: List<String>): String = answer
                override fun bytes(query: GitQuery, args: List<String>): ByteArray? = error("must not be read")
            }
            assertEquals(answer, expected, GitRevisionSource(git, "flow.mmd", Charsets.UTF_8).read(last))
        }
    }

    @Test
    fun aFileThatCannotBeReadAfterItWasFoundIsAnError() {
        val git = object : GitRunner {
            override fun text(query: GitQuery, args: List<String>): String = "100644 blob ${"a".repeat(40)}      12\tflow.mmd"
            override fun bytes(query: GitQuery, args: List<String>): ByteArray? = null
        }
        assertEquals(RevisionContent.Failed, GitRevisionSource(git, "flow.mmd", Charsets.UTF_8).read(last))
    }
}
