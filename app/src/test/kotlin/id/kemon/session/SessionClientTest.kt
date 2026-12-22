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
    fun `heartbeat is true while the pc answers and false once it stops`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session

        channel.remaining += ControlMessage.HeartbeatResult(1)
        assertTrue(session.heartbeat())

        channel.remaining += ControlMessage.Error(1, "no-session")
        assertFalse(session.heartbeat())
        assertFalse("a dead channel is a dead session", session.heartbeat())
    }

    @Test
    fun `close closes the underlying channel`() {
        val channel = FakeChannel(pcCert, listOf(resumeResult(accepted = true)))
        val session = (SessionClient(pcFp).resume(channel) as OpenOutcome.Connected).session
        session.close()
        assertTrue(channel.closed)
    }
}
