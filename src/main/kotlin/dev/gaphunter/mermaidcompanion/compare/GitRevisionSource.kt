package dev.gaphunter.mermaidcompanion.compare

import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import java.nio.charset.Charset

/**
 * A version of the file to compare with. [spec] is what Git receives: `HEAD`, a full ref name or a commit hash, never
 * a text somebody typed, so a branch called `--output=x` can't become an option of a command.
 */
data class Revision(
    val kind: Kind,
    val spec: String,
    val label: String,
    val detail: String = "",
    val current: Boolean = false,
) {
    enum class Kind { LAST_COMMIT, BRANCH, REMOTE_BRANCH, TAG, COMMIT }
}

/** What the file held in a revision. */
sealed interface RevisionContent {
    data class Text(val text: String) : RevisionContent

    /** The revision was read and the file isn't in it, which is not an error: everything in the newer version is new. */
    object Missing : RevisionContent

    /** There is something with that name, but it isn't a file: a folder, a symbolic link or a submodule. */
    object NotAFile : RevisionContent
    object TooLarge : RevisionContent
    object Failed : RevisionContent
}

/** The commands this feature runs. All of them only read. */
enum class GitQuery { FOR_EACH_REF, LOG, REV_PARSE, LS_TREE, CAT_FILE }

/** Runs one Git command in the root of the repository, with each argument passed as it is and never through a shell. */
interface GitRunner {
    /** What the command printed, or null when it failed. */
    fun text(query: GitQuery, args: List<String>): String?

    /** The same, byte for byte. */
    fun bytes(query: GitQuery, args: List<String>): ByteArray?
}

/** The versions of one file in a Git repository. [path] goes from the root of the repository, with `/` on every system. */
class GitRevisionSource(private val git: GitRunner, private val path: String, private val charset: Charset) {

    init {
        // With a backslash Git answers the same as for a file that isn't in the branch, and the whole diagram would
        // be shown as new.
        require(path.isNotEmpty() && !path.startsWith("/") && '\\' !in path) { "Expected a path from the root of the repository, with /" }
    }

    /** What to offer first, in order: the last commit, branches, remote branches and tags. Empty without a commit. */
    fun list(): List<Revision> {
        if (git.text(GitQuery.REV_PARSE, listOf("--verify", "--quiet", "HEAD^{commit}")) == null) return emptyList()
        val branches = refs("refs/heads", Revision.Kind.BRANCH, MAX_BRANCHES)
        val remotes = refs("refs/remotes", Revision.Kind.REMOTE_BRANCH, MAX_BRANCHES)
        val tags = refs("refs/tags", Revision.Kind.TAG, MAX_TAGS)
        return listOf(Revision(Revision.Kind.LAST_COMMIT, "HEAD", "Last commit")) + branches + remotes + tags
    }

    private fun refs(prefix: String, kind: Revision.Kind, max: Int): List<Revision> {
        val out = git.text(
            GitQuery.FOR_EACH_REF,
            listOf("--sort=-creatordate", "--count=$max", "--format=%(HEAD)%09%(refname)%09%(symref)", prefix),
        ) ?: return emptyList()
        return parseRefs(out, prefix, kind)
    }

    /** The last commits that changed this file. Apart, since Git may have to walk the whole history to find them. */
    fun history(): List<Revision> {
        val out = git.text(
            GitQuery.LOG,
            listOf("--max-count=$MAX_COMMITS", "--no-show-signature", "--format=%H%x09%h%x09%s", "--", literal(path)),
        ) ?: return emptyList()
        return parseLog(out)
    }

    /** The commit a typed name stands for (`v1.2`, `HEAD~3`, a hash), or null when there is none. */
    fun find(typed: String): Revision? {
        val name = typed.trim()
        if (problemWith(name) != null) return null
        val hash = git.text(GitQuery.REV_PARSE, listOf("--verify", "--quiet", "$name^{commit}"))?.trim() ?: return null
        return if (HASH.matches(hash)) Revision(Revision.Kind.COMMIT, hash, name) else null
    }

    fun read(revision: Revision): RevisionContent {
        require(isSafeSpec(revision.spec)) { "Not a full ref name or a hash" }
        val entry = git.text(GitQuery.LS_TREE, listOf("-l", "-z", revision.spec, "--", literal(path))) ?: return RevisionContent.Failed
        if (entry.isBlank()) return RevisionContent.Missing
        val found = ENTRY.find(entry) ?: return RevisionContent.Failed
        val (mode, type, hash, size) = found.destructured
        if (type != "blob" || mode == SYMLINK) return RevisionContent.NotAFile
        if ((size.toLongOrNull() ?: return RevisionContent.Failed) > MAX_BYTES) return RevisionContent.TooLarge
        val bytes = git.bytes(GitQuery.CAT_FILE, listOf("blob", hash)) ?: return RevisionContent.Failed
        return RevisionContent.Text(LoadTextUtil.getTextByBinaryPresentation(bytes, charset).toString())
    }

    companion object {
        const val MAX_BRANCHES = 200
        const val MAX_TAGS = 100
        const val MAX_COMMITS = 30
        const val MAX_TYPED = 250

        /** The same limit a batch export has for a file. */
        const val MAX_BYTES = 1_000_000L

        private const val SYMLINK = "120000"
        private val HASH = Regex("[0-9a-f]{40}|[0-9a-f]{64}")
        private val ENTRY = Regex("""^(\d{6}) ([a-z]+) ([0-9a-f]{40,64}) +(\d+|-)\t""")

        /** The file with exactly this name: without it, `[a].mmd` would also match `a.mmd`. */
        private fun literal(path: String) = ":(literal)$path"

        private fun isSafeSpec(spec: String) = spec == "HEAD" || spec.startsWith("refs/") || HASH.matches(spec)

        /** Why a typed name can't be looked up, or null when it can. */
        fun problemWith(name: String): String? = when {
            name.isBlank() -> "Type a branch, a tag or a commit."
            name.startsWith("-") -> "The name of a branch, a tag or a commit doesn't start with a dash."
            name.any { it.isISOControl() } -> "The name has a character that Git doesn't allow."
            name.length > MAX_TYPED -> "The name is longer than $MAX_TYPED characters."
            else -> null
        }

        internal fun parseRefs(out: String, prefix: String, kind: Revision.Kind): List<Revision> = out.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 3 || !parts[1].startsWith("$prefix/")) return@mapNotNull null
            // refs/remotes/origin/HEAD is only another name for the default branch, which is in the list already.
            if (parts[2].isNotEmpty()) return@mapNotNull null
            Revision(kind, parts[1], parts[1].removePrefix("$prefix/"), current = parts[0] == "*")
        }

        internal fun parseLog(out: String): List<Revision> = out.lines().mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3 || !HASH.matches(parts[0])) return@mapNotNull null
            Revision(Revision.Kind.COMMIT, parts[0], parts[1], parts[2])
        }

        /**
         * What the dialog opens with: the main branch, which is what a diagram is usually reviewed against, or the
         * last commit when that is the branch in use or there is no such branch.
         */
        fun initial(revisions: List<Revision>): Revision? {
            val main = MAIN_BRANCHES.firstNotNullOfOrNull { name ->
                revisions.find { it.kind == Revision.Kind.BRANCH && it.label == name }
                    ?: revisions.find { it.kind == Revision.Kind.REMOTE_BRANCH && it.label == "origin/$name" }
            }
            return main?.takeUnless { it.current } ?: revisions.firstOrNull()
        }

        private val MAIN_BRANCHES = listOf("main", "master")
    }
}
