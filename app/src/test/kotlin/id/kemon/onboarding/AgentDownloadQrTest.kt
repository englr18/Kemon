package id.kemon.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #26 acceptance 5: the link target and the QR payload both follow the
 * one named [AgentDownload.RELEASES_URL] constant, and the constant's value
 * stays a clearly marked placeholder until the release ticket sets it.
 */
class AgentDownloadQrTest {

    @Test
    fun `the placeholder is clearly marked for the release ticket`() {
        assertTrue(
            "AgentDownload.RELEASES_URL must stay a TODO(release) placeholder " +
                "until the release ticket sets the final URL",
            AgentDownload.RELEASES_URL.startsWith("TODO(release)"),
        )
    }

    @Test
    fun `both affordances encode exactly the named constant`() {
        // The QR payload is produced from the constant alone: changing the
        // constant changes the QR identically to the link target, because
        // there is no second source.
        val payload = AgentDownloadQr.payload()
        assertEquals(AgentDownload.RELEASES_URL, payload)
    }
}
