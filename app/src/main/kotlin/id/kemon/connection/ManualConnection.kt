package id.kemon.connection

/**
 * A PC the user typed during FR-02 manual connection. This is a literal
 * local-network address only: no hostname resolution, no internet relay and
 * no discovery.
 */
data class ManualPc(
    /** Canonical dotted-quad IPv4 literal. */
    val host: String,
    val port: Int,
) {
    companion object {
        /**
         * Normative default on both platforms; see "Control port" in
         * `docs/protocol/pairing.md` and `agent/src/discovery.rs`
         * DEFAULT_CONTROL_PORT (KEMON_PORT).
         */
        const val DEFAULT_PORT = 47840
    }
}

enum class ManualHostError { Blank, NotIpv4Literal }

enum class ManualPortError { Blank, NotANumber, OutOfRange }

/** Outcome of validating manual input, before any socket is opened. */
sealed interface ManualConnectionParseResult {
    data class Valid(val pc: ManualPc) : ManualConnectionParseResult
    data class Invalid(
        val hostError: ManualHostError?,
        val portError: ManualPortError?,
    ) : ManualConnectionParseResult
}

/**
 * Pure validation seam for FR-02. A manual connection is the documented
 * fallback when mDNS is blocked; it still goes through the same Pairing flow,
 * so it only has to turn typed text into a usable IP:port pair.
 */
object ManualConnectionParser {
    fun parse(host: String, port: String): ManualConnectionParseResult {
        val typedHost = host.trim()
        val typedPort = port.trim()

        val canonicalHost = if (typedHost.isEmpty()) null else parseIpv4(typedHost)
        val hostError = when {
            typedHost.isEmpty() -> ManualHostError.Blank
            canonicalHost == null -> ManualHostError.NotIpv4Literal
            else -> null
        }

        val portValue = typedPort.toIntOrNull()
        val portError = when {
            typedPort.isEmpty() -> ManualPortError.Blank
            portValue == null -> ManualPortError.NotANumber
            portValue !in 1..65535 -> ManualPortError.OutOfRange
            else -> null
        }

        return if (hostError == null && portError == null) {
            ManualConnectionParseResult.Valid(ManualPc(canonicalHost!!, portValue!!))
        } else {
            ManualConnectionParseResult.Invalid(hostError, portError)
        }
    }

    /**
     * Accept four decimal octets of 0..255 and return their canonical form.
     * Leading zeros are normalised so the address can never be read as octal
     * by a lower layer. Anything else (hostname, IPv6, trailing dot) is
     * rejected here without a DNS lookup.
     */
    private fun parseIpv4(input: String): String? {
        val parts = input.split('.')
        if (parts.size != 4) return null

        return buildString {
            parts.forEachIndexed { index, part ->
                if (index > 0) append('.')
                if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
                val octet = part.toInt()
                if (octet > 255) return null
                append(octet)
            }
        }
    }
}
