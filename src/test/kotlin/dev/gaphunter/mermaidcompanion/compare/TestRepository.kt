package dev.gaphunter.mermaidcompanion.compare

import java.io.File
import java.util.concurrent.TimeUnit

/** A real Git repository in a folder of its own, driven with the `git` of the machine. */
class TestRepository(val root: File) : GitRunner {
    /** Every command this feature ran, to check what reaches Git. */
    val asked = mutableListOf<List<String>>()

    fun git(vararg args: String): String {
        val (code, out) = run(args.toList())
        check(code == 0) { "git ${args.joinToString(" ")} gave $code: ${String(out)}" }
        return String(out).trim()
    }

    private fun run(args: List<String>, mixErrors: Boolean = true): Pair<Int, ByteArray> {
        val fixed = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false", "-c", "core.autocrlf=false")
        val process = ProcessBuilder(fixed + args).directory(root)
            .also { if (mixErrors) it.redirectErrorStream(true) else it.redirectError(ProcessBuilder.Redirect.DISCARD) }.start()
        process.outputStream.close()
        val out = process.inputStream.readAllBytes()
        check(process.waitFor(30, TimeUnit.SECONDS)) { "git didn't end" }
        return process.exitValue() to out
    }

    fun init(branch: String = "main") = apply { git("init", "-q", "-b", branch) }

    fun write(path: String, text: String) = write(path, text.toByteArray())

    fun write(path: String, bytes: ByteArray) = File(root, path).run { parentFile.mkdirs(); writeBytes(bytes) }

    fun commit(message: String) { git("add", "-A"); git("commit", "-q", "--allow-empty", "-m", message) }

    fun source(path: String, charset: java.nio.charset.Charset = Charsets.UTF_8) = GitRevisionSource(this, path, charset)

    override fun text(query: GitQuery, args: List<String>): String? = bytes(query, args)?.let { String(it).replace("\r\n", "\n").trimEnd('\n') }

    override fun bytes(query: GitQuery, args: List<String>): ByteArray? {
        val name = query.name.lowercase().replace('_', '-')
        asked += listOf(name) + args
        val (code, out) = run(listOf(name) + args, mixErrors = false)
        return if (code == 0) out else null
    }

    companion object {
        fun available(): Boolean = try {
            ProcessBuilder("git", "--version").redirectErrorStream(true).start().waitFor(20, TimeUnit.SECONDS)
        } catch (e: java.io.IOException) {
            false
        }
    }
}
