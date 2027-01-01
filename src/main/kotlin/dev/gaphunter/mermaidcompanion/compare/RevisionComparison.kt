package dev.gaphunter.mermaidcompanion.compare

/** What the compare dialog shows after a version of the file is picked. */
sealed interface ComparisonView {
    /** One line for the top of the dialog. */
    val status: String

    /** The version is being read; the diagrams on screen stay, with their titles. */
    data class Reading(override val status: String) : ComparisonView

    /** Both versions can be drawn. */
    data class Diagrams(
        override val status: String,
        val beforeTitle: String,
        val before: String,
        val after: String,
        val diff: DiagramDiff.Result,
    ) : ComparisonView

    /** There is no older version to draw: [message] takes its place, and the newer one is drawn with [diff]. */
    data class OnlyAfter(
        override val status: String,
        val beforeTitle: String,
        val message: String,
        val after: String,
        val diff: DiagramDiff.Result,
    ) : ComparisonView
}

/**
 * Picks a version of a diagram and works out what to show for it. Git is asked off the UI thread. When a version is
 * picked before the previous one was read, only the last one is shown.
 */
class RevisionComparison(
    private val fileName: String,
    private val read: (Revision) -> RevisionContent,
    private val currentText: () -> String,
    private val background: (() -> Unit) -> Unit,
    private val ui: (() -> Unit) -> Unit,
    private val show: (ComparisonView) -> Unit,
) {
    private var sequence = 0
    private var selected: Revision? = null

    /** Called on the UI thread. Choosing again what is there, as Enter does in the list, reads nothing. */
    fun select(revision: Revision) {
        if (revision == selected) return
        selected = revision
        val mine = ++sequence
        show(ComparisonView.Reading("Reading ${nameOf(revision)}..."))
        background {
            val content = read(revision)
            ui {
                if (mine == sequence) {
                    if (content === RevisionContent.Failed) selected = null // choosing it again tries again
                    show(view(revision, content))
                }
            }
        }
    }

    private fun view(revision: Revision, content: RevisionContent): ComparisonView {
        val after = currentText()
        val name = nameOf(revision)
        val title = "$fileName ($name)"
        if (content is RevisionContent.Text) {
            val diff = DiagramDiff.compare(content.text, after)
            return ComparisonView.Diagrams(DiagramDiff.summary(diff), title, content.text, after, diff)
        }
        if (content === RevisionContent.Missing) {
            val diff = DiagramDiff.compare("", after)
            return ComparisonView.OnlyAfter(DiagramDiff.summary(diff), title, "$fileName isn't in $name: everything in it is new.", after, diff)
        }
        // Nothing was compared, so nothing is outlined and no count is given.
        val problem = when (content) {
            RevisionContent.NotAFile -> "$fileName isn't a regular file in $name."
            RevisionContent.TooLarge -> "$fileName is over 1 MB in $name."
            else -> "Git couldn't read $fileName in $name."
        }
        return ComparisonView.OnlyAfter("Nothing was compared", title, problem, after, NOTHING)
    }

    companion object {
        private val NOTHING = DiagramDiff.Result(emptySet(), emptySet(), emptySet())

        fun nameOf(revision: Revision): String =
            if (revision.kind == Revision.Kind.LAST_COMMIT) "the last commit" else revision.label
    }
}
