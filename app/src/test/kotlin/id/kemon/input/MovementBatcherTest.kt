package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MovementBatcherTest {
    private var now = 0L
    private val batcher = MovementBatcher(epoch = 42, clock = { now })

    @Test
    fun `deltas accumulate between flushes and leave as one summed datagram`() {
        batcher.move(3, 5)
        batcher.move(-1, 2)
        batcher.scroll(-120)

        val packet = batcher.flush()!!
        assertEquals(MovementPacket(epoch = 42, seq = 0, dx = 2, dy = 7, scroll = -120), packet)
        // Everything pending was consumed.
        assertNull(batcher.flush())
    }

    @Test
    fun `sequence numbers increase per datagram within the epoch`() {
        batcher.move(1, 0)
        assertEquals(0L, batcher.flush()!!.seq)
        now += 10 // let the rate limit pass
        batcher.move(1, 0)
        assertEquals(1L, batcher.flush()!!.seq)
        now += 10
        batcher.move(1, 0)
        val packet = batcher.flush()!!
        assertEquals(2L, packet.seq)
        assertEquals(42L, packet.epoch)
    }

    @Test
    fun `flushing with nothing pending sends nothing`() {
        assertNull(batcher.flush())
        batcher.move(0, 0)
        assertNull(batcher.flush())
        // A scroll that rounds away to zero wheel units is not pending either.
        batcher.scroll(0)
        assertNull(batcher.flush())
    }

    @Test
    fun `rapid flushes are rate limited to at most 120 datagrams per second`() {
        val packets = mutableListOf<MovementPacket>()
        // Flush every millisecond for one second, each time with a 1px move.
        for (tick in 0 until 1_000) {
            now = tick.toLong()
            batcher.move(1, 0)
            batcher.flush()?.let(packets::add)
        }
        // 1000 flush opportunities, but the rate cap allows at most 120/s.
        org.junit.Assert.assertTrue("sent ${packets.size}/second", packets.size in 60..120)
        // No delta is ever lost: the sum of every datagram equals the travel.
        assertEquals(1_000, packets.sumOf { it.dx })
    }

    @Test
    fun `a batch held back by the rate limit keeps its delta for the next datagram`() {
        batcher.move(10, 0)
        assertEquals(MovementPacket(42, 0, 10, 0, 0), batcher.flush())

        now += 2 // far under the ~9ms minimum interval
        batcher.move(5, 5)
        assertNull("rate limited", batcher.flush())

        now += 10
        val packet = batcher.flush()!!
        assertEquals(MovementPacket(42, 1, 5, 5, 0), packet)
    }

    @Test
    fun `at 100 ticks per second every tick sends`() {
        // The service ticks at 10ms, inside the 60-120 updates/s band, so
        // every flush has a pending batch and clears the rate limit.
        var sent = 0
        for (tick in 0 until 100) {
            now = tick * 10L
            batcher.move(1, 1)
            if (batcher.flush() != null) sent++
        }
        assertEquals(100, sent)
    }
}