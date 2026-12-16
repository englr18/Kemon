package id.kemon.discovery

/**
 * A PC learned from an mDNS advertisement. This is discovery data only: seeing
 * a PC grants no input rights and does not imply a Paired Device.
 */
data class DiscoveredPc(
    val instanceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val protocolVersion: Int,
    val lastSeenAtMs: Long = 0L,
)
