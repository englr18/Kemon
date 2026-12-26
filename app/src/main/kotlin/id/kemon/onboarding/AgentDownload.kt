package id.kemon.onboarding

/**
 * The single agent-download destination (issue #26, UX-SPEC A1, Q26,
 * review fix 15 / narrowed OQ1): both the link and the QR payload read this
 * one named constant; no literal URL is hard-coded in composables. The
 * value is the GitHub Releases latest page (set by the #40 release ticket);
 * it 404s until the first Release publishes, which is expected.
 */
object AgentDownload {
    const val RELEASES_URL: String = "https://github.com/englr18/Kemon/releases/latest"
}
