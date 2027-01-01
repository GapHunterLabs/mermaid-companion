// Used by .github/workflows/ci.yml: leaves out the tests that start a real off-screen browser
// (JCEF), which need their own job. The workflow's test summary fails if one of them runs anyway.
allprojects {
    tasks.withType<Test>().configureEach {
        filter {
            excludeTestsMatching("dev.gaphunter.mermaidcompanion.export.DiagramRendererTest")
            excludeTestsMatching("dev.gaphunter.mermaidcompanion.compare.git.CompareWithRevisionDialogTest")
            excludeTestsMatching("dev.gaphunter.mermaidcompanion.export.ExportOnSaveBrowserTest")
            excludeTestsMatching("dev.gaphunter.mermaidcompanion.problems.DiagramCheckBrowserTest")
        }
    }
}
