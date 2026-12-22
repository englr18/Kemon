package id.kemon.input

/**
 * FR-05 movement batching: pointer deltas accumulate per frame and leave as
 * one datagram per flush tick, at most [MAX_UPDATES_PER_SECOND] per second
 * (SPEC section 10: 60–120 updates/s, batched per frame).
 *
 * `flush` returns `null` while nothing is pending or the rate limit wants the
 * batch to keep accumulating — the pending delta is never dropped, only
 * merged into the next datagram. Lost datagrams are never re-sent: each
 * carries only the delta since the previous one.
 */
class MovementBatcher(
    private val epoch: Long,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var pendingDx = 0
    private var pendingDy = 0
    private var pendingScroll = 0
    private var seq = 0L
    private var lastSentAtMs = NOT_SENT

    /** Smallest gap between datagrams; caps the channel at ≤120 updates/s. */
    private val minIntervalMs = (MILLIS_PER_SECOND + MAX_UPDATES_PER_SECOND - 1) /
        MAX_UPDATES_PER_SECOND

    fun move(dx: Int, dy: Int) {
        pendingDx += dx
        pendingDy += dy
    }

    fun scroll(wheelUnits: Int) {
        pendingScroll += wheelUnits
    }

    /**
     * Emit the accumulated delta as one datagram, or `null` when there is
     * nothing to send or the previous datagram was too recent.
     */
    fun flush(): MovementPacket? {
        if (pendingDx == 0 && pendingDy == 0 && pendingScroll == 0) return null
        val now = clock()
        if (lastSentAtMs != NOT_SENT && now - lastSentAtMs < minIntervalMs) return null
        val packet = MovementPacket(epoch, seq++, pendingDx, pendingDy, pendingScroll)
        pendingDx = 0
        pendingDy = 0
        pendingScroll = 0
        lastSentAtMs = now
        return packet
    }

    companion object {
        const val MILLIS_PER_SECOND = 1_000
        const val MAX_UPDATES_PER_SECOND = 120
        private const val NOT_SENT = Long.MIN_VALUE
    }
}