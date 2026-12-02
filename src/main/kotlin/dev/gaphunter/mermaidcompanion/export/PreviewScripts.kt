package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.project.Project
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.DiagramLayout
import dev.gaphunter.mermaidcompanion.preview.DiagramLook
import dev.gaphunter.mermaidcompanion.preview.MermaidJsEscaper
import dev.gaphunter.mermaidcompanion.preview.PreviewTheme
import dev.gaphunter.mermaidcompanion.preview.ProjectTheme
import dev.gaphunter.mermaidcompanion.preview.RenderLimits

/** The statements that give a preview page the preview's own settings, with the same license rules. */
object PreviewScripts {
    fun settings(project: Project): List<String> {
        val theme = if (ProGate.allowsThemes()) PreviewTheme.current else PreviewTheme.DEFAULT
        val look = if (ProGate.allowsThemes()) DiagramLook.current else DiagramLook.CLASSIC
        val projectTheme = ProjectTheme.effective(project).json ?: ""
        return listOf(
            "window.gapHunterSetLook('${look.id}');",
            "window.gapHunterSetTheme('${theme.id}');",
            "window.gapHunterSetLayout('${DiagramLayout.effective().id}');",
            "window.gapHunterSetLimits(${RenderLimits.effective().toJs()});",
            "window.gapHunterSetProjectTheme(`${MermaidJsEscaper.escapeForTemplateLiteral(projectTheme)}`);",
        )
    }
}
