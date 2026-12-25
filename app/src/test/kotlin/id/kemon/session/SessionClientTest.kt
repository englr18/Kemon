package id.kemon.session

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.pairing.VerificationValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionClientTest {
    private val pcCert = "pc-cert".toByteArray()
    private val pcFp = VerificationValue.fingerprint(pcCert)

    private class FakeChannel(
        private val peerCert: ByteArray,
        replies: List<ControlMessage>,
    ) : ControlChannel {
        val remaining = replies.toMutableList()
        val sent = mutableListOf<ControlMessage>()
        var closed = false
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = peerCert
        override fun send(message: ControlMessage) { sent.add(message) }
        override fun receive(): ControlMessage? = remaining.removeFirstOrNull()
        override fun close() { closed = true }
    }

    private fun resumeResult(accepted: Boolean, reason: String? = null) =
        ControlMessage.ResumeResult(ControlMessage.PROTOCOL_VERSION, accepted, reason)

    @Test
    fun `a paired pc certificate opens a session with a single resume`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val outcome = SessionClient(pcFp).resume(channel)

        assertTrue(outcome is OpenOutcome.Connected)
        assertEquals(listOf<ControlMessage>(ControlMessage.Resume(1)), channel.sent)
        assertFalse(channel.closed)
    }

    @Test
    fun `a candidate presenting the wrong certificate is rejected before resume is sent`() {
        // A stale cached address or an mDNS candidate that is a different PC.
        val channel = FakeChannel("other-pc-cert".toByteArray(), listOf(resumeResult(accepted = true)))

        val outcome = SessionClient(pcFp).resume(channel)

        assertEquals(OpenOutcome.WrongPc, outcome)
        assertTrue("no resume may reach a PC whose fingerprint does not match the pairing", channel.sent.isEmpty())
        assertTrue(channel.closed)
    }

    @Test
    fun `a not-paired reply is surfaced as a rejection`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = false, reason = "not-paired")))
        assertEquals(OpenOutcome.Rejected("not-paired"), SessionClient(pcFp).resume(channel))
    }

    @Test
    fun `an error reply is surfaced as a rejection`() {
        val channel = FakeChannel(pcCert, listOf(ControlMessage.Error(1, "no-certificate")))
        assertEquals(OpenOutcome.Rejected("no-certificate"), SessionClient(pcFp).resume(channel))
    }

    @Test
    fun `a reasonless refusal is not treated as an explicit not-paired`() {
        // Issue #24 (Q21): removal is strictly on an EXPLICIT not-paired
        // refusal — a missing reason must not qualify (it retries instead).
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = false, reason = null)))
        assertEquals(
            OpenOutcome.Rejected(HeartbeatOutcome.REASON_UNKNOWN),
            SessionClient(pcFp).resume(channel),
        )
    }

    @Test
    fun `a closed channel is a rejection, not a session`() {
        val channel = FakeChannel(pcCert, replies = emptyList())
        assertEquals(OpenOutcome.Rejected("connection-closed"), SessionClient(pcFp).resume(channel))
    }

    @Test
    fun `an accepted resume carries the session's movement epoch`() {
        // FR-05: the epoch identifies this Session's movement datagrams on
        // the encrypted UDP channel (docs/protocol/pairing.md).
        val channel = FakeChannel(pcCert, listOf(ControlMessage.ResumeResult(1, accepted = true, epoch = 42)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session
        assertEquals(42L, session.movementEpoch)
    }

    @Test
    fun `heartbeat is alive while the pc answers and dead once it stops`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session

        channel.remaining += ControlMessage.HeartbeatResult(1)
        assertEquals(HeartbeatOutcome.Alive, session.heartbeat())

        channel.remaining += ControlMessage.Error(1, "no-session")
        assertEquals(HeartbeatOutcome.Dead, session.heartbeat())
        assertEquals("a dead channel is a dead session", HeartbeatOutcome.Dead, session.heartbeat())
    }

    @Test
    fun `a preempted heartbeat outcome names the other device connected`() {
        // Issue #24 (review fix 1): after Phone B preempts Phone A, A's
        // heartbeat is rejected with reason "preempted" — distinct from an
        // ordinary drop, so A suppresses auto-reconnect instead of looping.
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session

        channel.remaining += ControlMessage.Error(1, "preempted")
        assertEquals(HeartbeatOutcome.Preempted, session.heartbeat())
    }

    @Test
    fun `a revoked heartbeat outcome names the pairing removal`() {
        // Issue #24 (review fix 2): revocation while connected ends the
        // Session the same way as the offline refusal — the agent rejects
        // the heartbeat with "not-paired" once this Phone's Paired Device
        // is gone, so the Phone removes its entry instead of looping.
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session

        channel.remaining += ControlMessage.Error(1, "not-paired")
        assertEquals(HeartbeatOutcome.Revoked, session.heartbeat())
    }

    @Test
    fun `close closes the underlying channel`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session
        session.close()
        assertTrue(channel.closed)
    }
}
