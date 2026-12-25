// Used by .github/workflows/ci.yml: leaves out DiagramRendererTest, which starts a real off-screen
// browser (JCEF) and needs its own job. The workflow's test summary fails if it runs anyway.
allprojects {
    tasks.withType<Test>().configureEach {
        filter {
            excludeTestsMatching("dev.gaphunter.mermaidcompanion.export.DiagramRendererTest")
        }
    }
}
