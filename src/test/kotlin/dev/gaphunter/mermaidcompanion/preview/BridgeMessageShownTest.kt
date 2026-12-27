package dev.gaphunter.mermaidcompanion.preview

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** "shown" is the one bare message: anything near it is not a diagram on screen. */
class BridgeMessageShownTest {

    @Test
    fun `the bare word is a diagram on screen`() {
        assertSame(BridgeMessage.Shown, BridgeMessage.parse("shown"))
    }

    @Test
    fun `anything else close to it is ignored`() {
        for (payload in listOf("shown:", "shown:1", "Shown", "SHOWN", " shown", "shown ", "shown\n", "shownx", "show", "rendered:shown", ":shown")) {
            assertNull("'$payload'", BridgeMessage.parse(payload))
        }
    }
}
