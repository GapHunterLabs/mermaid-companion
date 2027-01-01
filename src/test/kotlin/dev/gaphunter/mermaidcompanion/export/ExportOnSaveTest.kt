package dev.gaphunter.mermaidcompanion.export

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.ProjectTheme
import dev.gaphunter.mermaidcompanion.sync.AutoSyncSettings
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import dev.gaphunter.mermaidcompanion.sync.ProjectExports
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CompletableFuture

/** Export on Save with no Preview open: real files and real saves, with an exporter that only writes down its text. */
class ExportOnSaveTest : HeavyPlatformTestCase() {
    private val license = ProGate.licenseCheck
    private lateinit var root: Path
    private lateinit var service: ExportOnSave
    private val drawn = Collections.synchronizedList(ArrayList<String>())
    private val told = Collections.synchronizedList(ArrayList<String>())
    private var created = 0

    /** What the exporter answers; a diagram with "broken" doesn't render. */
    private val exporter = DiagramExporter { text, format ->
        drawn += "$format $text"
        CompletableFuture.completedFuture(
            if ("broken" in text) ExportResult.Failed("Parse error on line 2") else ExportResult.Svg("<svg id=\"x\"></svg>", text),
        )
    }

    override fun setUp() {
        super.setUp()
        ProGate.licenseCheck = { true }
        root = project.guessProjectDir()?.toNioPath() ?: Path.of(project.basePath!!).also { Files.createDirectories(it) }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)
        service = project.service()
        service.newExporter = { created++; exporter }
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "Mermaid Companion") told += notification.content
            }
        })
    }

    override fun tearDown() {
        try {
            ProGate.licenseCheck = license
        } finally {
            super.tearDown()
        }
    }

    private fun file(name: String, text: String): VirtualFile {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)).also { it.refresh(false, false) }
    }

    /** As the editor does it. */
    private fun save(file: VirtualFile, text: String) {
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
        documents.saveDocument(document)
    }

    private fun stampOf(name: String): String? = root.resolve(name).let { if (Files.exists(it)) ExportStamp.readSvg(Files.readString(it)) else null }
    private fun waitUntil(what: String, condition: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, condition, 20)

    /** Enough for an export that shouldn't happen to happen. */
    private fun settle() {
        val end = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun turnOn(file: VirtualFile, format: ExportFormat = ExportFormat.SVG) = project.service<AutoSyncSettings>().setEnabled(file.url, format, true)

    fun testASaveExportsWithoutAPreview() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        turnOn(flow)
        save(flow, "flowchart TD\n B\n")
        waitUntil("not exported") { stampOf("flow.svg") == ExportStamp.of("flowchart TD\n B\n") }
        assertEquals(listOf("SVG flowchart TD\n B\n"), drawn.toList())
        assertEquals(emptyList<String>(), told.toList())
    }

    fun testASaveThatChangesNothingOfTheDiagramStartsNoBrowser() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        turnOn(flow)
        Files.write(root.resolve("flow.svg"), ExportStamp.svgFile("<svg></svg>", "flowchart TD\n A\n"))
        save(flow, "flowchart TD\n A\n\n")
        settle()
        assertEquals(0, created)
    }

    fun testNothingHappensForAFileThatDoesNotExportOnSave() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        save(flow, "flowchart TD\n B\n")
        val notes = file("notes.txt", "x")
        turnOn(notes)
        save(notes, "y")
        settle()
        assertEquals(0, created)
    }

    fun testNothingHappensWithoutALicense() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        file(ProjectTheme.FILE_NAME, PROFILE)
        turnOn(flow)
        for (answer in listOf(false, null)) {
            ProGate.licenseCheck = { answer }
            save(flow, "flowchart TD\n $answer\n")
            assertEquals(emptySet<ExportFormat>(), project.service<ProjectExports>().formatsFor(flow))
        }
        settle()
        assertEquals(0, created)
        assertFalse(Files.exists(root.resolve("flow.svg")))
    }

    /** A half-typed diagram leaves the export it had, and isn't announced on every save. */
    fun testADiagramThatDoesNotRenderLeavesItsExport() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        turnOn(flow)
        Files.write(root.resolve("flow.svg"), ExportStamp.svgFile("<svg></svg>", "old"))
        save(flow, "flowchart TD\n broken\n")
        waitUntil("not tried") { drawn.size == 1 }
        settle()
        assertEquals(ExportStamp.of("old"), stampOf("flow.svg"))
        assertEquals(emptyList<String>(), told.toList())
        // And the next good save is exported: a failure doesn't stop the service.
        save(flow, "flowchart TD\n C\n")
        waitUntil("not exported after a failure") { stampOf("flow.svg") == ExportStamp.of("flowchart TD\n C\n") }
    }

    fun testAnExporterThatBreaksDoesNotStopTheNextSave() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        turnOn(flow)
        service.newExporter = { created++; throw IllegalStateException("no browser") }
        save(flow, "flowchart TD\n B\n")
        waitUntil("not tried") { created == 1 }
        settle()
        service.newExporter = { created++; exporter }
        save(flow, "flowchart TD\n C\n")
        waitUntil("not exported after a failure") { stampOf("flow.svg") == ExportStamp.of("flowchart TD\n C\n") }
    }

    /** Several saves while one diagram is drawn: the last text of each file is what counts. */
    fun testSavesInARowEndWithTheLastText() {
        val files = (1..3).map { file("f$it.mmd", "pie\n").also { f -> turnOn(f) } }
        for (round in 1..5) for (f in files) save(f, "flowchart TD\n ${f.name} $round\n")
        waitUntil("not all exported") { files.all { stampOf(it.name.replace(".mmd", ".svg")) == ExportStamp.of("flowchart TD\n ${it.name} 5\n") } }
    }

    /** While a diagram is being drawn, only the last text that was saved waits for its turn. */
    fun testATextThatWasReplacedWhileItWaitedIsNotDrawn() {
        val flow = file("flow.mmd", "pie\n")
        turnOn(flow)
        val busy = CompletableFuture<ExportResult>()
        service.newExporter = {
            DiagramExporter { text, format -> if (drawn.isEmpty()) busy.also { drawn += "$format $text" } else exporter.export(text, format) }
        }
        service.onSaved(flow, "one")
        waitUntil("not started") { drawn.size == 1 }
        service.onSaved(flow, "two")
        service.onSaved(flow, "three")
        busy.complete(ExportResult.Svg("<svg></svg>", "one"))
        waitUntil("the last text wasn't exported") { stampOf("flow.svg") == ExportStamp.of("three") }
        assertEquals(listOf("SVG one", "SVG three"), drawn.toList())
    }

    fun testTwoSourcesOfOneExportAreToldOnce() {
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        file("flow.mermaid", "pie\n")
        turnOn(flow)
        for (i in 1..3) {
            save(flow, "flowchart TD\n B$i\n")
            settle()
        }
        assertEquals(1, told.size)
        assertTrue(told[0], told[0].startsWith("flow.mermaid exports to flow.svg too."))
        assertFalse(Files.exists(root.resolve("flow.svg")))
    }

    fun testTheProfileOfTheProjectTurnsItOn() {
        file(ProjectTheme.FILE_NAME, """{"exports": {"formats": ["svg"], "folders": ["docs"]}}""")
        val inside = file("docs/a/flow.mmd", "flowchart TD\n A\n")
        val outside = file("docs2/flow.mmd", "flowchart TD\n A\n")
        assertEquals(setOf(ExportFormat.SVG), service.formats(inside))
        assertEquals(emptySet<ExportFormat>(), service.formats(outside))
        assertEquals(emptySet<ExportFormat>(), service.formats(file("docs/README.md", "```mermaid\npie\n```\n")))
        turnOn(inside, ExportFormat.PNG)
        assertEquals(setOf(ExportFormat.SVG, ExportFormat.PNG), service.formats(inside))

        // The file is read again when it changes, and a broken one asks for nothing.
        file(ProjectTheme.FILE_NAME, PROFILE)
        assertEquals(setOf(ExportFormat.SVG), service.formats(outside))
        save(outside, "flowchart TD\n B\n")
        waitUntil("not exported") { stampOf("docs2/flow.svg") == ExportStamp.of("flowchart TD\n B\n") }
        file(ProjectTheme.FILE_NAME, """{"exports": {"formats": ["pdf"]}}""")
        assertEquals(emptySet<ExportFormat>(), service.formats(outside))
        assertEquals("\"formats\" in .mermaid-theme.json must be a list with \"svg\", \"png\" or both; no export is made on its account", project.service<ProjectExports>().load().problem)
    }

    /** Nobody was asked about overwriting, so an image that may not be an export stays. */
    fun testTheProfileDoesNotOverwriteAnImageOfUnknownOrigin() {
        file(ProjectTheme.FILE_NAME, PROFILE)
        val flow = file("flow.mmd", "flowchart TD\n A\n")
        Files.writeString(root.resolve("flow.svg"), "<svg>by hand</svg>")
        save(flow, "flowchart TD\n B\n")
        waitUntil("nothing was said") { told.isNotEmpty() }
        assertTrue(told[0], told[0].startsWith("flow.svg doesn't say that Mermaid Companion exported it"))
        assertEquals("<svg>by hand</svg>", Files.readString(root.resolve("flow.svg")))
        assertEquals(0, created)

        // Turned on for the file itself, the person said yes to overwriting it.
        turnOn(flow)
        save(flow, "flowchart TD\n C\n")
        waitUntil("not exported") { stampOf("flow.svg") == ExportStamp.of("flowchart TD\n C\n") }
    }

    private companion object {
        const val PROFILE = """{"exports": {"formats": ["svg"]}}"""
    }
}
