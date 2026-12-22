package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementPacketTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun `plaintext is 28 bytes little-endian with all fields in wire order`() {
        val packet = MovementPacket(
            epoch = 0x0102_0304_0506_0708L,
            seq = 9L,
            dx = 100,
            dy = -50,
            scroll = 120,
        )
        val plain = packet.encodePlain()
        assertEquals(28, plain.size)
        assertEquals(0x08, plain[0].toInt()) // epoch low byte first
        assertEquals(
            MovementPacket(
                plain.readLongLE(0),
                plain.readLongLE(8),
                plain.readIntLE(16),
                plain.readIntLE(20),
                plain.readIntLE(24),
            ),
            packet,
        )
    }

    @Test
    fun `decode rejects any other length`() {
        assertNull(MovementPacket.decodePlain(ByteArray(27)))
        assertNull(MovementPacket.decodePlain(ByteArray(29)))
        assertEquals(
            MovementPacket(1, 2, 3, 4, 5),
            MovementPacket.decodePlain(MovementPacket(1, 2, 3, 4, 5).encodePlain()),
        )
    }

    @Test
    fun `encryption round trips and matches the cross-platform vector`() {
        // The same datagram is pinned in the Rust agent's movement tests, so
        // the two platforms cannot silently diverge (docs/protocol/pairing.md).
        val vectorKey = ByteArray(32) { it.toByte() }
        val vectorNonce = (0 until 12).map { it.toByte() }.toByteArray()
        val vectorPacket = MovementPacket(epoch = 1, seq = 2, dx = 100, dy = -50, scroll = 120)

        val datagram = MovementCrypto.encrypt(vectorKey, vectorPacket, vectorNonce)
        assertEquals(
            "000102030405060708090a0b" +
                "4602d61bc5e5c21b8f41978bb1e9786d" +
                "e7d687343e84a0834067e585bf83a3a5" +
                "45a7154b7caa446f0872c325",
            datagram.toHexString(),
        )
        assertEquals(MovementCrypto.DATAGRAM_LEN, datagram.size)
        assertEquals(vectorPacket, MovementCrypto.decrypt(vectorKey, datagram))
    }

    @Test
    fun `a different key cannot decrypt, and tampering fails the tag`() {
        val nonce = MovementCrypto.randomNonce()
        val packet = MovementPacket(7, 0, 5, 6, 0)
        val datagram = MovementCrypto.encrypt(key, packet, nonce)

        // A second Phone paired on a later attempt derives a different key.
        assertNull(MovementCrypto.decrypt(ByteArray(32) { (it + 1).toByte() }, datagram))

        val tampered = datagram.clone().also { it[MovementCrypto.NONCE_LEN] = (it[MovementCrypto.NONCE_LEN] + 1).toByte() }
        assertNull(MovementCrypto.decrypt(key, tampered))

        assertNull(MovementCrypto.decrypt(key, datagram.copyOf(datagram.size - 1)))
        assertNull(MovementCrypto.decrypt(key, ByteArray(0)))
    }

    @Test
    fun `random nonces are fresh per datagram`() {
        val packet = MovementPacket(1, 0, 1, 1, 0)
        val nonces = (1..8).map { MovementCrypto.encrypt(key, packet).copyOfRange(0, MovementCrypto.NONCE_LEN) }
        assertEquals(nonces.size, nonces.distinct().size)
        assertTrue(nonces.all { it.size == MovementCrypto.NONCE_LEN })
    }

    private fun ByteArray.readLongLE(offset: Int): Long {
        var value = 0L
        for (i in 7 downTo 0) value = (value shl 8) or (this[offset + i].toLong() and 0xff)
        return value
    }

    private fun ByteArray.readIntLE(offset: Int): Int =
        (this[offset].toInt() and 0xff) or
            ((this[offset + 1].toInt() and 0xff) shl 8) or
            ((this[offset + 2].toInt() and 0xff) shl 16) or
            ((this[offset + 3].toInt() and 0xff) shl 24)

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
}