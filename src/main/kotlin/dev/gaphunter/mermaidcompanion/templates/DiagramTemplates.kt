package dev.gaphunter.mermaidcompanion.templates

/**
 * One starting diagram per type mermaid.js renders, for File > New > Mermaid Diagram. Each lives in
 * `resources/templates/<id>.mmd` and is copied as is: no template engine, because Velocity would read the
 * `##` and `$` that diagrams use (colors, labels). Every template parses and renders with the bundled
 * mermaid.js (checked by DiagramTemplatesTest against `template-verdicts.tsv`).
 */
data class DiagramTemplate(val id: String, val displayName: String)

object DiagramTemplates {

    val ALL: List<DiagramTemplate> = listOf(
        DiagramTemplate("flowchart", "Flowchart"),
        DiagramTemplate("sequence", "Sequence Diagram"),
        DiagramTemplate("class", "Class Diagram"),
        DiagramTemplate("state", "State Diagram"),
        DiagramTemplate("er", "Entity Relationship Diagram"),
        DiagramTemplate("journey", "User Journey"),
        DiagramTemplate("gantt", "Gantt Chart"),
        DiagramTemplate("pie", "Pie Chart"),
        DiagramTemplate("quadrant", "Quadrant Chart"),
        DiagramTemplate("requirement", "Requirement Diagram"),
        DiagramTemplate("git", "Git Graph"),
        DiagramTemplate("mindmap", "Mind Map"),
        DiagramTemplate("timeline", "Timeline"),
        DiagramTemplate("sankey", "Sankey Diagram"),
        DiagramTemplate("xychart", "XY Chart"),
        DiagramTemplate("block", "Block Diagram"),
        DiagramTemplate("packet", "Packet Diagram"),
        DiagramTemplate("kanban", "Kanban Board"),
        DiagramTemplate("architecture", "Architecture Diagram"),
        DiagramTemplate("radar", "Radar Chart"),
        DiagramTemplate("treemap", "Treemap"),
        DiagramTemplate("c4", "C4 Context Diagram"),
        DiagramTemplate("agentflow", "Agent Flow"),
        DiagramTemplate("cynefin", "Cynefin Framework"),
        DiagramTemplate("eventmodeling", "Event Model"),
        DiagramTemplate("ishikawa", "Ishikawa (Fishbone) Diagram"),
        DiagramTemplate("railroad", "Railroad Diagram (EBNF)"),
        DiagramTemplate("swimlane", "Swimlane Diagram"),
        DiagramTemplate("treeView", "Tree View"),
        DiagramTemplate("usecase", "Use Case Diagram"),
        DiagramTemplate("venn", "Venn Diagram"),
        DiagramTemplate("wardley", "Wardley Map"),
    )

    fun byId(id: String): DiagramTemplate? = ALL.firstOrNull { it.id == id }

    /** The template's text, or null for an id that has none. */
    fun content(id: String): String? {
        if (byId(id) == null) return null
        val stream = DiagramTemplates::class.java.getResourceAsStream("/templates/$id.mmd") ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
