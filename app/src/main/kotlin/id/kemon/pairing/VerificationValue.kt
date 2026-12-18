package id.kemon.pairing

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Normative cross-platform algorithm: see docs/protocol/pairing.md. */
object VerificationValue {
    private const val SAS_PREFIX = "kemon-sas-v1"
    private const val KDF_PREFIX = "kemon-pairing-v1"
    private const val MOVEMENT_PREFIX = "kemon-movement-v1"
    private const val MODULUS = 1_000_000L

    fun fingerprint(der: ByteArray): ByteArray = sha256(der)

    /** Six-digit value bound to both certificate fingerprints and the nonce. */
    fun derive(pcFp: ByteArray, phoneFp: ByteArray, nonce: ByteArray): String {
        require(pcFp.size == 32 && phoneFp.size == 32 && nonce.size == 16)
        val (a, b) = if (lexicographicCompare(pcFp, phoneFp) <= 0) pcFp to phoneFp else phoneFp to pcFp
        val digest = sha256(SAS_PREFIX.toByteArray(Charsets.US_ASCII), a, b, nonce)
        // BigInteger keeps the modulo unsigned; a signed Long would go negative.
        val n = BigInteger(1, digest.copyOfRange(0, 8))
            .mod(BigInteger.valueOf(MODULUS)).toLong()
        return n.toString().padStart(6, '0')
    }

    /** Movement-channel key derived from the same pairing (no second handshake). */
    fun movementKey(pcFp: ByteArray, phoneFp: ByteArray, nonce: ByteArray, deviceId: ByteArray): ByteArray {
        require(pcFp.size == 32 && phoneFp.size == 32 && nonce.size == 16 && deviceId.size == 32)
        val (a, b) = if (lexicographicCompare(pcFp, phoneFp) <= 0) pcFp to phoneFp else phoneFp to pcFp
        val seed = sha256(KDF_PREFIX.toByteArray(Charsets.US_ASCII), a, b, nonce)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(seed, "HmacSHA256")) }
        return mac.doFinal(MOVEMENT_PREFIX.toByteArray(Charsets.US_ASCII) + deviceId)
    }

    private fun lexicographicCompare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val diff = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (diff != 0) return diff
        }
        return 0
    }

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach(digest::update)
        return digest.digest()
    }
}

/** The `kemon://pair` QR payload. Encodes the same Verification Value as the code. */
data class QrPayload(
    val version: Int,
    val nonce: ByteArray,
    val value: String,
    val pcFp: ByteArray,
    val host: String,
    val port: Int,
    val name: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrPayload) return false
        return version == other.version && value == other.value && host == other.host &&
            port == other.port && name == other.name &&
            nonce.contentEquals(other.nonce) && pcFp.contentEquals(other.pcFp)
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + value.hashCode()
        result = 31 * result + host.hashCode()
        result = 31 * result + port
        result = 31 * result + name.hashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + pcFp.contentHashCode()
        return result
    }

    fun encode(): String = buildString {
        append("kemon://pair?v=").append(version)
        append("&n=").append(B64_URL.encodeToString(nonce))
        append("&c=").append(percentEncode(value))
        append("&fp=").append(B64_URL.encodeToString(pcFp))
        append("&host=").append(percentEncode(host))
        append("&port=").append(port)
        append("&name=").append(percentEncode(name))
    }

    companion object {
        private val B64_URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
        private val B64_URL_DECODER: Base64.Decoder = Base64.getUrlDecoder()

        fun decode(input: String): QrPayload? {
            val rest = input.removePrefix("kemon://pair?").takeIf { it != input } ?: return null
            val fields = HashMap<String, String>()
            rest.split('&').forEach { pair ->
                val (key, raw) = pair.splitOnce('=') ?: return@forEach
                fields[key] = percentDecode(raw)
            }
            val nonce = B64_URL_DECODER.runCatching { decode(fields["n"] ?: return null) }.getOrNull() ?: return null
            val fp = B64_URL_DECODER.runCatching { decode(fields["fp"] ?: return null) }.getOrNull() ?: return null
            if (nonce.size != 16 || fp.size != 32) return null
            return QrPayload(
                version = fields["v"]?.toIntOrNull() ?: return null,
                nonce = nonce,
                value = fields["c"] ?: return null,
                pcFp = fp,
                host = fields["host"] ?: return null,
                port = fields["port"]?.toIntOrNull() ?: return null,
                name = fields["name"] ?: return null,
            )
        }

        private fun String.splitOnce(delimiter: Char): Pair<String, String>? {
            val index = indexOf(delimiter)
            return if (index < 0) null else substring(0, index) to substring(index + 1)
        }

        private fun percentDecode(raw: String): String {
            val bytes = ByteArrayOutputStream(raw.length)
            var index = 0
            while (index < raw.length) {
                when (val c = raw[index]) {
                    '%' -> {
                        bytes.write(raw.substring(index + 1, index + 3).toInt(16))
                        index += 3
                    }
                    '+' -> { bytes.write(' '.code); index++ }
                    else -> { bytes.write(c.code); index++ }
                }
            }
            return String(bytes.toByteArray(), Charsets.UTF_8)
        }

        /** Percent-encode every byte that is not an ASCII letter or digit. */
        private fun percentEncode(value: String): String = buildString {
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val c = byte.toInt() and 0xff
                if (c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code) {
                    append(c.toChar())
                } else {
                    append('%').append(c.toString(16).uppercase().padStart(2, '0'))
                }
            }
        }
    }
}
