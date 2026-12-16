package id.kemon.discovery

import java.util.Locale

/** Turns a resolved DNS-SD service into the small, non-sensitive phone model. */
object DiscoveredPcParser {
    /** Returns null for any record this version of the Phone cannot use. */
    fun parse(instanceId: String, host: String, txt: Map<String, ByteArray?>): DiscoveredPc? {
        val values = txt.decoded()
        val name = values[DiscoveryProtocol.KEY_NAME]?.takeIf { it.isNotBlank() } ?: return null
        val port = values[DiscoveryProtocol.KEY_PORT]
            ?.toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?: return null
        val version = values[DiscoveryProtocol.KEY_VERSION]?.toIntOrNull() ?: return null
        if (version != DiscoveryProtocol.SUPPORTED_VERSION) return null

        return DiscoveredPc(
            instanceId = instanceId,
            name = name,
            host = host,
            port = port,
            protocolVersion = version,
        )
    }
}

private fun Map<String, ByteArray?>.decoded(): Map<String, String?> =
    entries.associate { (key, value) ->
        key.lowercase(Locale.ROOT) to value?.let { String(it, Charsets.UTF_8) }
    }
