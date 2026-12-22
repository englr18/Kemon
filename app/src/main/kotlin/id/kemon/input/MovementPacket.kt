package id.kemon.input

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One movement datagram's plaintext (FR-05). All fields little-endian; the
 * normative layout lives in docs/protocol/pairing.md ("Movement channel").
 */
data class MovementPacket(
    /** Identifies the Session; fresh per `resume_result.epoch`. */
    val epoch: Long,
    /** Starts at 0, strictly increasing per sent datagram within one epoch. */
    val seq: Long,
    /** Relative movement since the previous datagram, in pixels. */
    val dx: Int,
    val dy: Int,
    /** Vertical scroll in wheel units (one notch is 120, positive scrolls up). */
    val scroll: Int,
) {
    fun encodePlain(): ByteArray = ByteBuffer.allocate(MovementCrypto.PLAINTEXT_LEN)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putLong(epoch)
        .putLong(seq)
        .putInt(dx)
        .putInt(dy)
        .putInt(scroll)
        .array()

    companion object {
        fun decodePlain(bytes: ByteArray): MovementPacket? {
            if (bytes.size != MovementCrypto.PLAINTEXT_LEN) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return runCatching {
                MovementPacket(
                    epoch = buffer.long,
                    seq = buffer.long,
                    dx = buffer.int,
                    dy = buffer.int,
                    scroll = buffer.int,
                )
            }.getOrNull()
        }
    }
}

/**
 * AES-256-GCM over the movement datagram, keyed with the per-Paired-Device
 * `movementKey` derived from the pairing (ADR-0001) — no second handshake.
 *
 * Wire format: `nonce[12] || ciphertext[28] || tag[16]`, no AAD. Android 26+
 * and the JVM both provide `AES/GCM/NoPadding`.
 */
object MovementCrypto {
    const val NONCE_LEN = 12
    const val TAG_LEN = 16
    const val PLAINTEXT_LEN = 28
    const val DATAGRAM_LEN = NONCE_LEN + PLAINTEXT_LEN + TAG_LEN
    private const val TAG_BITS = 128

    private val random = SecureRandom()

    fun randomNonce(): ByteArray = ByteArray(NONCE_LEN).also(random::nextBytes)

    fun encrypt(key: ByteArray, packet: MovementPacket, nonce: ByteArray): ByteArray {
        require(key.size == 32) { "the movement key is 32 bytes" }
        require(nonce.size == NONCE_LEN) { "the nonce is 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return nonce + cipher.doFinal(packet.encodePlain())
    }

    fun encrypt(key: ByteArray, packet: MovementPacket): ByteArray =
        encrypt(key, packet, randomNonce())

    /** `null` when the key is not the sender's or the datagram is corrupt. */
    fun decrypt(key: ByteArray, datagram: ByteArray): MovementPacket? {
        if (datagram.size != DATAGRAM_LEN) return null
        if (key.size != 32) return null
        val nonce = datagram.copyOfRange(0, NONCE_LEN)
        val sealed = datagram.copyOfRange(NONCE_LEN, DATAGRAM_LEN)
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            MovementPacket.decodePlain(cipher.doFinal(sealed))
        }.getOrNull()
    }
}