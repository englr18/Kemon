package id.kemon.discovery

/**
 * The on-wire contract shared with the Rust agent. Keep in sync with
 * `agent/src/discovery.rs`.
 */
object DiscoveryProtocol {
    /** Passed to `NsdManager.discoverServices` (no trailing domain label). */
    const val SERVICE_TYPE = "_kemon._tcp"

    const val KEY_NAME = "name"
    const val KEY_PORT = "port"
    const val KEY_VERSION = "ver"

    /** A Phone ignores advertisements whose TXT version it does not understand. */
    const val SUPPORTED_VERSION = 1

    /** Used by the agent when `KEMON_PORT` is not set. */
    const val DEFAULT_PORT = 47840
}
