package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PairingControllerTest {
    private val pcCert = "pc-cert".toByteArray()
    private val phoneCert = "phone-cert".toByteArray()
    private val nonce = ByteArray(16) { it.toByte() }
    private val pcFp = VerificationValue.fingerprint(pcCert)
    private val identity = DeviceIdentity(phoneCert, ByteArray(32), "Phone")
    private val expected = VerificationValue.derive(pcFp, identity.fingerprint, nonce)

    private class FakeChannel(
        private val peerCert: ByteArray,
        replies: List<ControlMessage>,
    ) : ControlChannel {
        private val remaining = replies.toMutableList()
        val sent = mutableListOf<ControlMessage>()
        var closed = false
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = peerCert
        override fun send(message: ControlMessage) { sent.add(message) }
        override fun receive(): ControlMessage? = remaining.removeFirstOrNull()
        override fun close() { closed = true }
    }

    private fun offer() = ControlMessage.Offer(
        ControlMessage.PROTOCOL_VERSION,
        Base64.getEncoder().encodeToString(nonce),
    )

    @Test
    fun `a verified pairing stores the device and never injects input`() {
        val store = InMemoryPairedDeviceStore()
        val injected = mutableListOf<String>()
        val channel = FakeChannel(
            pcCert,
            listOf(
                offer(),
                ControlMessage.SubmitResult(1, true, 5),
                ControlMessage.Success(1, identity.idHexString()),
            ),
        )
        val controller = PairingController(channel, identity, store, injected::add, clock = { 99L })

        val result = controller.pair("192.168.1.20", 47840, expected)

        assertTrue(result is PairingResult.Success)
        val device = (result as PairingResult.Success).device
        assertEquals(identity.fingerprint.asList(), device.deviceId.asList())
        assertEquals(pcFp.asList(), device.pcFp.asList())
        assertEquals(99L, device.createdAtMs)
        assertEquals(1, store.all().size)
        assertTrue(injected.isEmpty())
        assertTrue(channel.closed)
    }

    @Test
    fun `a mismatched value fails immediately without creating a paired device`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(offer()))
        val controller = PairingController(channel, identity, store)

        val result = controller.pair("host", 47840, "000000")

        assertEquals(PairingResult.Failure("verification-value-mismatch"), result)
        assertTrue(store.all().isEmpty())
        assertTrue(channel.sent.none { it is ControlMessage.Submit })
    }

    @Test
    fun `a wrong code reported by the pc leaves no paired device`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(
            pcCert,
            listOf(offer(), ControlMessage.SubmitResult(1, false, 4, "wrong-value")),
        )
        val controller = PairingController(channel, identity, store)

        assertEquals(
            PairingResult.Failure("wrong-value", 4),
            controller.pair("host", 47840, expected),
        )
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `pairing is rejected when no attempt is open and input is never injected`() {
        val store = InMemoryPairedDeviceStore()
        val injected = mutableListOf<String>()
        val channel = FakeChannel(pcCert, listOf(ControlMessage.Error(1, "no-open-attempt")))
        val controller = PairingController(channel, identity, store, injected::add)

        assertEquals(
            PairingResult.Failure("no-open-attempt"),
            controller.pair("host", 47840, expected),
        )
        assertTrue(injected.isEmpty())
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `a scanned nonce or certificate that does not match the handshake fails`() {
        val store = InMemoryPairedDeviceStore()
        val wrongNonce = FakeChannel(pcCert, listOf(offer()))
        assertEquals(
            PairingResult.Failure("qr-nonce-mismatch"),
            PairingController(wrongNonce, identity, store)
                .pair("host", 47840, expected, scannedNonce = ByteArray(16) { 9 }),
        )
        val wrongFp = FakeChannel(pcCert, listOf(offer()))
        assertEquals(
            PairingResult.Failure("qr-certificate-mismatch"),
            PairingController(wrongFp, identity, store)
                .pair("host", 47840, expected, scannedPcFp = ByteArray(32) { 9 }),
        )
    }

    private fun DeviceIdentity.idHexString() =
        fingerprint.joinToString("") { "%02x".format(it) }
}
