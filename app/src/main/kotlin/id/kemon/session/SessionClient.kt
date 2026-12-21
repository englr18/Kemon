package id.kemon.session

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.pairing.VerificationValue

/** Outcome of opening a Session against one candidate PC. */
sealed interface OpenOutcome {
    data class Connected(val session: ControlSession) : OpenOutcome
    /** The TLS peer is not the PC this Paired Device was made for. */
    data object WrongPc : OpenOutcome
    data class Rejected(val reason: String) : OpenOutcome
    /** TCP/TLS connect to this candidate failed. */
    data object Unreachable : OpenOutcome
}

/** Outcome of [SessionClient.resume] before candidate-loop bookkeeping. */
sealed interface ResumeOutcome {
    data class Connected(val session: ControlSession) : ResumeOutcome
    data object WrongPc : ResumeOutcome
    data class Rejected(val reason: String) : ResumeOutcome
}

/**
 * FR-04: opens a Session by reusing an existing Paired Device — `resume`
 * over a fresh TLS connection, never a new Pairing Attempt.
 *
 * The mutual check is the same trust material as Pairing: the fingerprint of
 * the certificate the PC presents in the TLS handshake must equal the paired
 * [pairedPcFp] stored at Pairing time, so a stale cached address or an
 * mDNS candidate that turns out to be a different PC is rejected before any
 * `resume` is sent.
 */
class SessionClient(private val pairedPcFp: ByteArray) {
    fun resume(channel: ControlChannel): ResumeOutcome {
        val peerDer = try {
            channel.peerCertificateDer()
        } catch (error: Exception) {
            return ResumeOutcome.Rejected(error.message ?: "no-certificate")
        }
        if (!VerificationValue.fingerprint(peerDer).contentEquals(pairedPcFp)) {
            channel.close()
            return ResumeOutcome.WrongPc
        }
        return try {
            channel.send(ControlMessage.Resume(ControlMessage.PROTOCOL_VERSION))
            when (val reply = channel.receive()) {
                is ControlMessage.ResumeResult -> if (reply.accepted) {
                    ResumeOutcome.Connected(ControlSession(channel))
                } else {
                    ResumeOutcome.Rejected(reply.reason ?: "not-paired")
                }
                is ControlMessage.Error -> ResumeOutcome.Rejected(reply.reason)
                null -> ResumeOutcome.Rejected("connection-closed")
                else -> ResumeOutcome.Rejected("unexpected-reply")
            }
        } catch (error: Exception) {
            ResumeOutcome.Rejected(error.message ?: "connection-failed")
        }
    }
}

/**
 * One open Session's control half. Input injection arrives in FR-05+; here a
 * Session can prove liveness ([heartbeat]) and end ([close]). A heartbeat
 * that fails means the Session is dead and the reconnect path takes over.
 */
class ControlSession internal constructor(private val channel: ControlChannel) {
    fun heartbeat(): Boolean = try {
        channel.send(ControlMessage.Heartbeat(ControlMessage.PROTOCOL_VERSION))
        when (channel.receive()) {
            is ControlMessage.HeartbeatResult -> true
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    fun close() {
        channel.close()
    }
}