package dev.gaphunter.mermaidcompanion.compare.git

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.compare.GitQuery
import dev.gaphunter.mermaidcompanion.compare.GitRunner
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler

/**
 * Runs the commands with the IDE's own Git: the executable set under Settings | Version Control | Git, and never in a
 * project opened in Safe Mode, where the IDE refuses to start Git. Loaded only where the Git plugin is on.
 */
class IdeGitRunner(private val project: Project, private val root: VirtualFile) : GitRunner {

    override fun text(query: GitQuery, args: List<String>): String? = guarded(query) {
        val handler = GitLineHandler(project, root, command(query)).apply {
            setSilent(true)
            setStdoutSuppressed(true)
            addParameters(args)
        }
        val result = Git.getInstance().runCommand(handler)
        if (result.success()) result.output.joinToString("\n") else null
    }

    override fun bytes(query: GitQuery, args: List<String>): ByteArray? = guarded(query) {
        GitBinaryHandler(project, root, command(query)).apply {
            setSilent(true)
            addParameters(args)
        }.run()
    }

    /** A command that fails gives null, and the caller says what it couldn't do. The reason goes to the log. */
    private fun <T> guarded(query: GitQuery, run: () -> T?): T? = try {
        run() ?: null.also { thisLogger().info("Mermaid Companion: git $query failed") }
    } catch (e: VcsException) {
        thisLogger().info("Mermaid Companion: git $query failed", e)
        null
    } catch (e: IllegalStateException) {
        // What the IDE throws for a project in Safe Mode.
        thisLogger().info("Mermaid Companion: the IDE didn't run git $query", e)
        null
    }

    private fun command(query: GitQuery): GitCommand = when (query) {
        GitQuery.FOR_EACH_REF -> GitCommand.FOR_EACH_REF
        GitQuery.LOG -> GitCommand.LOG
        GitQuery.REV_PARSE -> GitCommand.REV_PARSE
        GitQuery.LS_TREE -> GitCommand.LS_TREE
        GitQuery.CAT_FILE -> GitCommand.CAT_FILE
    }
}
