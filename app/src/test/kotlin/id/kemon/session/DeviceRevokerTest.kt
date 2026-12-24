package id.kemon.session

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.pairing.PairedDevice
import id.kemon.pairing.VerificationValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRevokerTest {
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

    private fun device(id: Byte, name: String = "Living Room PC") = PairedDevice(
        deviceId = ByteArray(32) { id },
        displayName = name,
        pcFp = pcFp,
        movementKey = ByteArray(32) { 8 },
        createdAtMs = 1_000L,
        host = "192.168.1.20",
        port = 47840,
        lastUsedAtMs = 2_000L,
    )

    @Test
    fun `revoke sends a single revoke message to the paired pc and is acknowledged`() {
        val channel = FakeChannel(
            pcCert,
            listOf(ControlMessage.RevokeResult(ControlMessage.PROTOCOL_VERSION, null)),
        )

        assertTrue(DeviceRevoker(pcFp).revoke(channel))
        assertEquals(listOf<ControlMessage>(ControlMessage.Revoke(1)), channel.sent)
        assertTrue(channel.closed)
    }

    @Test
    fun `a candidate presenting the wrong certificate gets no revoke`() {
        // Mirror of the resume gate: revoking a stranger PC must not happen.
        val channel = FakeChannel(
            "other-pc-cert".toByteArray(),
            listOf(ControlMessage.RevokeResult(1, null)),
        )

        assertFalse(DeviceRevoker(pcFp).revoke(channel))
        assertTrue(channel.sent.isEmpty())
        assertTrue(channel.closed)
    }

    @Test
    fun `a refused revoke result is not an acknowledgement`() {
        val channel = FakeChannel(
            pcCert,
            listOf(ControlMessage.RevokeResult(1, "not-paired")),
        )

        assertFalse(DeviceRevoker(pcFp).revoke(channel))
        assertTrue(channel.closed)
    }

    // --- PairedDevices manager (FR-11 list/rename/revoke) ---

    private class ManagerHarness {
        val devices = mutableListOf<PairedDevice>()
        val notified = mutableListOf<Byte>()
        val manager = PairedDevices(
            allDevices = { devices.toList() },
            renameDevice = { id, name ->
                val index = devices.indexOfFirst { it.deviceId.contentEquals(id) }
                if (index < 0) null else {
                    devices[index] = devices[index].copy(displayName = name)
                    devices[index]
                }
            },
            revokeDevice = { id -> devices.removeAll { it.deviceId.contentEquals(id) } },
            notifyPc = { device ->
                notified.add(device.deviceId[0])
                true
            },
        )
    }

    @Test
    fun `list orders last used first and keeps same-named entries apart`() {
        val harness = ManagerHarness()
        harness.devices += device(1, "Phone").copy(createdAtMs = 100L, lastUsedAtMs = null)
        harness.devices += device(2, "Phone").copy(createdAtMs = 200L, lastUsedAtMs = 300L)
        harness.devices += device(3, "Office").copy(createdAtMs = 50L, lastUsedAtMs = 250L)

        val listed = harness.manager.list()

        assertEquals(listOf(2, 3, 1), listed.map { it.deviceId[0].toInt() })
        assertEquals(2, listed.count { it.displayName == "Phone" })
    }

    @Test
    fun `rename is trimmed, blank is refused, and only the named identity changes`() {
        val harness = ManagerHarness()
        harness.devices += device(1)
        harness.devices += device(2)

        assertEquals(
            "Renamed PC",
            harness.manager.rename(ByteArray(32) { 1 }, "  Renamed PC  ")?.displayName,
        )
        assertNull(harness.manager.rename(ByteArray(32) { 1 }, "   "))
        assertNull(harness.manager.rename(ByteArray(32) { 9 }, "Ghost"))
        assertEquals("Living Room PC", harness.devices[1].displayName)
        assertEquals(2, harness.devices.size)
    }

    @Test
    fun `rename accepts exactly 64 characters and refuses more`() {
        // Issue #19 (Q18 + review fix 9): the Phone-side Display Name cap.
        val harness = ManagerHarness()
        harness.devices += device(1)

        assertEquals(
            "a".repeat(64),
            harness.manager.rename(ByteArray(32) { 1 }, "a".repeat(64))?.displayName,
        )
        assertNull(harness.manager.rename(ByteArray(32) { 1 }, "a".repeat(65)))
        assertEquals("a".repeat(64), harness.devices.single().displayName)
    }

    @Test
    fun `revoke notifies the pc then removes the local entry`() {
        val harness = ManagerHarness()
        harness.devices += device(1)
        harness.devices += device(2)

        assertTrue(harness.manager.revoke(ByteArray(32) { 1 }))

        assertEquals(listOf<Byte>(1), harness.notified)
        assertEquals(listOf(2), harness.devices.map { it.deviceId[0].toInt() })
    }

    @Test
    fun `revoking an unknown identity notifies nobody and removes nothing`() {
        val harness = ManagerHarness()
        harness.devices += device(1)

        assertFalse(harness.manager.revoke(ByteArray(32) { 9 }))
        assertTrue(harness.notified.isEmpty())
        assertEquals(1, harness.devices.size)
    }

    @Test
    fun `revoke still removes locally when the pc is unreachable`() {
        // FR-11: best-effort wire notify; an unreachable PC must not keep
        // this Phone reconnecting to a device it considers revoked.
        val devices = mutableListOf(device(1))
        val manager = PairedDevices(
            allDevices = { devices.toList() },
            renameDevice = { _, _ -> null },
            revokeDevice = { id -> devices.removeAll { it.deviceId.contentEquals(id) } },
            notifyPc = { false },
        )

        assertTrue(manager.revoke(ByteArray(32) { 1 }))
        assertTrue(devices.isEmpty())
    }

    @Test
    fun `the same pc may be paired again after revocation`() {
        // Revocation is not a permanent ban: a fresh pairing saves the same
        // identity again (SPEC section 6.7).
        val harness = ManagerHarness()
        harness.devices += device(1)
        assertTrue(harness.manager.revoke(ByteArray(32) { 1 }))

        harness.devices += device(1)
        assertEquals(1, harness.manager.list().size)
    }
}
