package id.kemon.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #19 AC5: the Devices Retry action must never crash. NSD stop is
 * asynchronous, so reusing the same DiscoveryListener instance for the
 * immediate re-discover throws "listener already in use" on real devices.
 * The controller allocates a fresh listener token per start and routes every
 * discoverServices failure to onError instead of propagating it.
 */
class NsdDiscoveryRestartTest {
    private class FakePort(
        var throwOnDiscover: Boolean = false,
    ) : NsdDiscoveryPort {
        val discovers = mutableListOf<Any>()
        val stops = mutableListOf<Any>()
        var resolveCount = 0

        override fun discoverServices(listener: Any) {
            discovers += listener
            if (throwOnDiscover) throw IllegalArgumentException("listener already in use")
        }

        override fun stopServiceDiscovery(listener: Any) {
            stops += listener
        }

        override fun resolveService(listener: Any) {
            resolveCount++
        }
    }

    private class Harness(port: FakePort) {
        val errors = mutableListOf<String>()
        val controller = NsdDiscoveryController(
            port = port,
            onFound = {},
            onLost = {},
            onError = { errors += it },
        )
    }

    @Test
    fun `restart after start uses a fresh listener and stops the old one`() {
        val port = FakePort()
        val harness = Harness(port)
        val controller = harness.controller

        controller.start()
        val first = port.discovers.single()
        controller.restart()

        assertEquals(2, port.discovers.size)
        assertFalse(first === port.discovers[1])
        assertEquals(listOf(first), port.stops)
        assertTrue(controller.isStarted)
    }

    @Test
    fun `restart after a start failure retries instead of throwing`() {
        val port = FakePort(throwOnDiscover = true)
        val harness = Harness(port)
        val controller = harness.controller

        controller.start()
        assertFalse(controller.isStarted)
        assertEquals(1, harness.errors.size)

        port.throwOnDiscover = false
        controller.restart()

        assertTrue(controller.isStarted)
        assertEquals(2, port.discovers.size)
    }

    @Test
    fun `a discover failure routes to onError and never throws`() {
        val port = FakePort(throwOnDiscover = true)
        val harness = Harness(port)
        val controller = harness.controller

        controller.start() // must not throw

        assertFalse(controller.isStarted)
        assertEquals(1, harness.errors.size)
        assertTrue(harness.errors.single().contains("listener already in use"))
    }

    @Test
    fun `restart before the first start is a no-op`() {
        val port = FakePort()
        val harness = Harness(port)

        harness.controller.restart()

        assertTrue(port.discovers.isEmpty())
        assertTrue(port.stops.isEmpty())
    }

    @Test
    fun `stop stops the current listener and blocks further restarts`() {
        val port = FakePort()
        val harness = Harness(port)
        val controller = harness.controller

        controller.start()
        val first = port.discovers.single()
        controller.stop()
        controller.restart()

        assertEquals(listOf(first), port.stops)
        assertEquals(1, port.discovers.size)
        assertFalse(controller.isStarted)
    }
}
