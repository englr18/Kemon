package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingAttemptTest {
    private val nonce = ByteArray(16) { it.toByte() }

    @Test
    fun `an attempt expires after two minutes`() {
        val attempt = PairingAttempt.open(1_000L, nonce)
        assertFalse(attempt.isExpired(1_000L + PairingAttempt.TTL_MS - 1))
        assertTrue(attempt.isExpired(1_000L + PairingAttempt.TTL_MS))
        assertEquals(SubmitOutcome.Expired, attempt.submit(1_000L + PairingAttempt.TTL_MS, "868366", "868366"))
    }

    @Test
    fun `five wrong codes end the attempt and a fresh one resets everything`() {
        val attempt = PairingAttempt.open(0L, nonce)
        val expected = attempt.value(ByteArray(32) { 1 }, ByteArray(32) { 2 })
        for (remaining in 4 downTo 1) {
            assertEquals(SubmitOutcome.Wrong(remaining), attempt.submit(1_000L, expected, "000000"))
        }
        assertEquals(SubmitOutcome.Exhausted, attempt.submit(1_001L, expected, "000000"))
        assertFalse(attempt.isOpen)

        val fresh = PairingAttempt.open(1_002L, ByteArray(16) { 9 })
        assertEquals(PairingAttempt.MAX_WRONG_CODES, fresh.attemptsRemaining)
        assertNotEqualsSame(expected, fresh.value(ByteArray(32) { 1 }, ByteArray(32) { 2 }))
        assertEquals(
            SubmitOutcome.Accepted,
            fresh.submit(1_003L, fresh.value(ByteArray(32) { 1 }, ByteArray(32) { 2 }),
                fresh.value(ByteArray(32) { 1 }, ByteArray(32) { 2 })),
        )
    }

    @Test
    fun `success requires exactly one explicit pc confirmation`() {
        val attempt = PairingAttempt.open(0L, nonce)
        assertEquals(SubmitOutcome.Accepted, attempt.submit(1L, "868366", "868366"))
        assertFalse(attempt.isPcConfirmed)
        assertTrue(attempt.pcConfirm(2L))
        assertFalse(attempt.pcConfirm(3L))
    }

    private fun assertNotEqualsSame(a: String, b: String) = org.junit.Assert.assertNotEquals(a, b)
}
