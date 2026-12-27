package dev.gaphunter.mermaidcompanion.preview

import dev.gaphunter.mermaidcompanion.licensing.ProGate
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** SVG markup from the page reaches a file or the clipboard only with the license SVG export needs. */
class BridgeGateTest {

    private lateinit var originalLicense: () -> Boolean?
    private lateinit var originalLegacySvg: () -> Boolean

    private val svg = BridgeMessage.Svg("<svg/>")
    private val copySvg = BridgeMessage.CopySvg("<svg/>")

    /** Every other kind of message, one of each. */
    private val ungated = listOf(
        BridgeMessage.Png(byteArrayOf(1)),
        BridgeMessage.Failure("x"),
        BridgeMessage.Zoom(100),
        BridgeMessage.Shown,
        BridgeMessage.Rendered(1),
        BridgeMessage.RenderFailed(1, "x"),
        BridgeMessage.RenderSuperseded(1),
        BridgeMessage.SyncSvg("<svg/>"),
        BridgeMessage.SyncPng(byteArrayOf(1)),
        BridgeMessage.SyncFailure("x"),
        BridgeMessage.CopyPng(byteArrayOf(1)),
        BridgeMessage.CopyFailure("x"),
        BridgeMessage.GoToName("A"),
        BridgeMessage.GoToMindmapNode(0),
    )

    @Before
    fun remember() {
        originalLicense = ProGate.licenseCheck
        originalLegacySvg = ProGate.legacySvgCheck
    }

    @After
    fun restore() {
        ProGate.licenseCheck = originalLicense
        ProGate.legacySvgCheck = originalLegacySvg
    }

    @Test
    fun `without a license, neither the SVG export nor the SVG copy gets through`() {
        ProGate.legacySvgCheck = { false }
        for (license in listOf<Boolean?>(false, null)) {
            ProGate.licenseCheck = { license }
            assertFalse("Svg with license=$license", BridgeGate.allows(svg))
            assertFalse("CopySvg with license=$license", BridgeGate.allows(copySvg))
        }
    }

    @Test
    fun `with a license, or SVG export kept from before it moved to Pro, both get through`() {
        ProGate.licenseCheck = { true }
        ProGate.legacySvgCheck = { false }
        assertTrue(BridgeGate.allows(svg))
        assertTrue(BridgeGate.allows(copySvg))

        ProGate.licenseCheck = { false }
        ProGate.legacySvgCheck = { true }
        assertTrue(BridgeGate.allows(svg))
        assertTrue(BridgeGate.allows(copySvg))
    }

    @Test
    fun `every other message gets through, licensed or not`() {
        for (license in listOf<Boolean?>(false, null, true)) {
            ProGate.licenseCheck = { license }
            ProGate.legacySvgCheck = { false }
            for (message in ungated) assertTrue("$message with license=$license", BridgeGate.allows(message))
        }
    }
}
