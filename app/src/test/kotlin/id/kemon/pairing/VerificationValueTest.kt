package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VerificationValueTest {
    private fun fp(seed: String) = VerificationValue.fingerprint(seed.toByteArray())
    private val nonce = ByteArray(16) { it.toByte() }

    @Test
    fun `verification value matches the cross language vector`() {
        assertEquals(
            "f9ce336998f81dc62db3e365f811f2207093a2e4a67f5f5fbb66c180810c6d9b",
            fp("kemon-test-pc-cert").joinToString("") { "%02x".format(it) },
        )
        assertEquals(
            "5792a5a588376a0fd78e706a22df4ae8c232074a24e4738a298aa09f48a49e30",
            fp("kemon-test-phone-cert").joinToString("") { "%02x".format(it) },
        )
        assertEquals(
            "868366",
            VerificationValue.derive(fp("kemon-test-pc-cert"), fp("kemon-test-phone-cert"), nonce),
        )
    }

    @Test
    fun `derivation is symmetric and sensitive to the nonce`() {
        assertEquals(
            VerificationValue.derive(fp("pc"), fp("phone"), nonce),
            VerificationValue.derive(fp("phone"), fp("pc"), nonce),
        )
        val changed = nonce.copyOf().also { it[0] = 9 }
        assertNotEquals(
            VerificationValue.derive(fp("pc"), fp("phone"), nonce),
            VerificationValue.derive(fp("pc"), fp("phone"), changed),
        )
    }

    @Test
    fun `qr payload round trips utf8 names and both fingerprints`() {
        val payload = QrPayload(
            version = 1,
            nonce = nonce,
            value = "868366",
            pcFp = fp("pc"),
            host = "192.168.1.20",
            port = 47840,
            name = "PC Ruang Tamu " + String(Character.toChars(0x1F389)),
        )
        assertEquals(payload, QrPayload.decode(payload.encode()))
    }

    @Test
    fun `movement key is stable, symmetric and bound to the pairing`() {
        val key = VerificationValue.movementKey(fp("pc"), fp("phone"), nonce, fp("phone"))
        assertEquals(key.asList(), VerificationValue.movementKey(fp("phone"), fp("pc"), nonce, fp("phone")).asList())
        val changed = nonce.copyOf().also { it[0] = 9 }
        assertNotEquals(key.asList(), VerificationValue.movementKey(fp("pc"), fp("phone"), changed, fp("phone")).asList())
    }
}
