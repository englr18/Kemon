package id.kemon.onboarding

/**
 * The single agent-download destination (issue #26, UX-SPEC A1, Q26,
 * review fix 15 / narrowed OQ1): both the link and the QR payload read this
 * one named constant; no literal URL is hard-coded in composables. The
 * release ticket sets the final value.
 */
object AgentDownload {
    // TODO(release): set the final GitHub Releases URL when the agent release
    // is published. Do not invent a releases URL here before then.
    const val RELEASES_URL: String = "TODO(release): set the final GitHub Releases URL"
}
