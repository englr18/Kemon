package id.kemon.session

import id.kemon.input.MouseButton
import id.kemon.input.Modifier
import id.kemon.input.SpecialKey
import id.kemon.input.letterPayload
import id.kemon.input.modifierPayload
import id.kemon.input.mousePayload
import id.kemon.input.specialKeyPayload
import id.kemon.input.textPayload
import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.pairing.VerificationValue

/**
 * Outcome of opening a Session against one candidate address.
 * [SessionClient] produces every outcome except [Unreachable]; the
 * [Reconnector]'s transport seam adds [Unreachable] for a TCP/TLS connect
 * that never completed.
 */
sealed interface OpenOutcome {
    data class Connected(val session: ControlSession) : OpenOutcome
    /** The TLS peer is not the PC this Paired Device was made for. */
    data object WrongPc : OpenOutcome
    data class Rejected(val reason: String) : OpenOutcome
    /** TCP/TLS connect to this candidate failed. */
    data object Unreachable : OpenOutcome
}

/**
 * FR-04: opens a Session by reusing an existing Paired Device — `resume`
 * over a fresh TLS connection, never a new Pairing Attempt.
 *
 * The mutual check is the same trust material as Pairing: the fingerprint of
 * the certificate the PC presents in the TLS handshake must equal the paired
 * [pairedPcFp] stored at Pairing time, so a stale cached address or an mDNS
 * candidate that turns out to be a different PC is rejected before any
 * `resume` is sent. Every outcome except [OpenOutcome.Connected] closes the
 * channel, so a rejected candidate leaks no socket.
 */
class SessionClient(private val pairedPcFp: ByteArray) {
    fun resume(channel: ControlChannel): OpenOutcome {
        val peerDer = try {
            channel.peerCertificateDer()
        } catch (error: Exception) {
            channel.close()
            return OpenOutcome.Rejected(error.message ?: "no-certificate")
        }
        if (!VerificationValue.fingerprint(peerDer).contentEquals(pairedPcFp)) {
            channel.close()
            return OpenOutcome.WrongPc
        }
        return try {
            channel.send(ControlMessage.Resume(ControlMessage.PROTOCOL_VERSION))
            when (val reply = channel.receive()) {
                is ControlMessage.ResumeResult -> if (reply.accepted) {
                    OpenOutcome.Connected(ControlSession(channel, reply.epoch))
                } else {
                    channel.close()
                    // Issue #24 (Q21): only an EXPLICIT not-paired refusal
                    // removes the entry — a missing reason is not one.
                    OpenOutcome.Rejected(reply.reason ?: HeartbeatOutcome.REASON_UNKNOWN)
                }
                is ControlMessage.Error -> {
                    channel.close()
                    OpenOutcome.Rejected(reply.reason)
                }
                null -> {
                    channel.close()
                    OpenOutcome.Rejected("connection-closed")
                }
                else -> {
                    channel.close()
                    OpenOutcome.Rejected("unexpected-reply")
                }
            }
        } catch (error: Exception) {
            channel.close()
            OpenOutcome.Rejected(error.message ?: "connection-failed")
        }
    }
}

/**
 * One open Session's control half: liveness ([heartbeat]) and, from FR-05,
 * clicks ([mouseButton]) on the reliable channel. Sends are serialised by a
 * lock so the service's heartbeat loop and the click drainer can share the
 * channel; only [heartbeat] reads, and only on its own thread, so a click
 * can interleave between a heartbeat send and its reply but never consumes
 * the reply. A heartbeat that fails means the Session is dead and the
 * reconnect path takes over.
 */
class ControlSession internal constructor(
    private val channel: ControlChannel,
    /**
     * Identifies this Session's movement datagrams on the UDP channel
     * (docs/protocol/pairing.md). Zero when the PC predates FR-05.
     */
    val movementEpoch: Long = 0L,
) {
    private val sendLock = Any()

    fun heartbeat(): HeartbeatOutcome = try {
        synchronized(sendLock) {
            channel.send(ControlMessage.Heartbeat(ControlMessage.PROTOCOL_VERSION))
        }
        when (val reply = channel.receive()) {
            is ControlMessage.HeartbeatResult -> HeartbeatOutcome.Alive
            is ControlMessage.Error -> HeartbeatOutcome.fromReason(reply.reason)
            else -> HeartbeatOutcome.Dead
        }
    } catch (_: Exception) {
        HeartbeatOutcome.Dead
    }

    /** FR-05: a click (press or release) on the control channel. Fire-and-forget. */
    fun mouseButton(button: MouseButton, down: Boolean) {
        synchronized(sendLock) {
            channel.send(ControlMessage.Input(ControlMessage.PROTOCOL_VERSION, mousePayload(button, down)))
        }
    }

    /**
     * FR-07: committed keyboard text as Unicode on the control channel.
     * Fire-and-forget like clicks; any failure surfaces to the caller and
     * must never be logged with the text itself (SPEC section 12).
     */
    fun text(text: String, deleteBefore: Int) {
        synchronized(sendLock) {
            channel.send(ControlMessage.Input(ControlMessage.PROTOCOL_VERSION, textPayload(text, deleteBefore)))
        }
    }

    /** FR-08: a special-key press or release as a key code. Fire-and-forget. */
    fun specialKey(key: SpecialKey, down: Boolean) {
        synchronized(sendLock) {
            channel.send(ControlMessage.Input(ControlMessage.PROTOCOL_VERSION, specialKeyPayload(key, down)))
        }
    }

    /** FR-09: a modifier press or release as a key code. Fire-and-forget. */
    fun modifier(modifier: Modifier, down: Boolean) {
        synchronized(sendLock) {
            channel.send(ControlMessage.Input(ControlMessage.PROTOCOL_VERSION, modifierPayload(modifier, down)))
        }
    }

    /**
     * FR-09: one ASCII letter key (`a`-`z`) press or release, while a
     * modifier is active. Fire-and-forget like clicks.
     */
    fun letter(letter: Char, down: Boolean) {
        synchronized(sendLock) {
            channel.send(ControlMessage.Input(ControlMessage.PROTOCOL_VERSION, letterPayload(letter, down)))
        }
    }

    fun close() {
        channel.close()
    }
}

/**
 * Issue #24 (UX-SPEC section 8, review fixes 1+2): how a live Session's
 * heartbeat ended. The agent distinguishes the three deaths that look alike
 * from the socket alone:
 *
 * - [Preempted] — another Paired Device opened the Session (ADR-0004): the
 *   entry stays, auto-reconnect/auto-open suppress until an explicit Connect.
 * - [Revoked] — this Phone's Paired Device was revoked on the PC while the
 *   Session was live: same end state as the offline `not-paired` refusal.
 * - [Dead] — transport failure / timeout / any other reply: nothing is known,
 *   so the Phone keeps auto-retrying in Reconnecting (Q21: a timeout never
 *   triggers the revoked path).
 */
sealed interface HeartbeatOutcome {
    data object Alive : HeartbeatOutcome
    data object Preempted : HeartbeatOutcome
    data object Revoked : HeartbeatOutcome
    data object Dead : HeartbeatOutcome

    companion object {
        /** Maps the agent's heartbeat error reason; unknown reasons are a plain drop. */
        fun fromReason(reason: String): HeartbeatOutcome = when (reason) {
            REASON_PREEMPTED -> Preempted
            REASON_NOT_PAIRED -> Revoked
            else -> Dead
        }

        /** The same wire reasons [SessionClient.resume] surfaces: `not-paired` is the refusal. */
        const val REASON_NOT_PAIRED = "not-paired"
        const val REASON_PREEMPTED = "preempted"
        /** A refusal with no reason is explicitly NOT the not-paired refusal. */
        const val REASON_UNKNOWN = "unknown"
    }
}
