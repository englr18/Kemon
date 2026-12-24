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

    /** Minimal channel whose `receive` (or any op) can throw on demand. */
    private class TestChannel(
        private val peerCert: ByteArray,
        private val onReceive: () -> ControlMessage? = { null },
    ) : ControlChannel {
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = peerCert
        override fun send(message: ControlMessage) {}
        override fun receive(): ControlMessage? = onReceive()
        override fun close() {}
    }

    private fun offer() = ControlMessage.Offer(
        ControlMessage.PROTOCOL_VERSION,
        Base64.getEncoder().encodeToString(nonce),
    )

    private fun accepted() = ControlMessage.SubmitResult(
        ControlMessage.PROTOCOL_VERSION,
        true,
        PairingAttempt.MAX_WRONG_CODES,
    )

    private fun success() = ControlMessage.Success(
        ControlMessage.PROTOCOL_VERSION,
        identity.fingerprint.joinToString("") { "%02x".format(it) },
    )

    @Test
    fun `hello is sent before any code is entered and the dialog can then be shown`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(offer(), accepted(), success()))
        val controller = PairingController(channel, identity, store, clock = { 10L })

        val begun = controller.begin("192.168.1.20", 47840)

        assertTrue(begun is BeginResult.Started)
        assertEquals(expected, (begun as BeginResult.Started).expectedValue)
        assertEquals(1, channel.sent.size)
        assertTrue(channel.sent.single() is ControlMessage.Hello)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `the full flow stores a paired device and never injects input`() {
        val store = InMemoryPairedDeviceStore()
        val injected = mutableListOf<String>()
        val channel = FakeChannel(pcCert, listOf(offer(), accepted(), success()))
        val controller = PairingController(channel, identity, store, injected::add, clock = { 99L })

        controller.begin("host", 47840)
        assertEquals(SubmitResult.Accepted, controller.submit(expected))
        val result = controller.waitForConfirmation()

        assertTrue(result is PairingResult.Success)
        val device = (result as PairingResult.Success).device
        // Issue #19 addendum: on the Phone the entry represents the PC, so
        // it is keyed by the PC fingerprint and named after the PC — never
        // the Phone's own fingerprint or name.
        assertEquals(pcFp.asList(), device.deviceId.asList())
        assertEquals(pcFp.asList(), device.pcFp.asList())
        // No advertised name on this path: the pairing host is the default.
        assertEquals("host", device.displayName)
        assertEquals(99L, device.createdAtMs)
        // FR-04: the pairing address is cached as the last-known address.
        assertEquals("host", device.host)
        assertEquals(47840, device.port)
        assertEquals(99L, device.lastUsedAtMs)
        assertEquals(1, store.all().size)
        assertTrue(injected.isEmpty())
        assertTrue(channel.sent.filterIsInstance<ControlMessage.Confirm>().size == 1)
        assertTrue(channel.closed)
    }

    @Test
    fun `a pc rejection leaves the controller alive for the next try`() {
        // Issue #23 AC3: after a PC-rejected wrong code the entry phase
        // stays usable — a second submit on the same controller succeeds.
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(
            pcCert,
            listOf(
                offer(),
                ControlMessage.SubmitResult(1, false, 4, "wrong-value"),
                accepted(),
                success(),
            ),
        )
        val controller = PairingController(channel, identity, store)

        controller.begin("host", 47840)
        assertEquals(SubmitResult.Failure("wrong-value", 4), controller.submit(expected))
        assertTrue(store.all().isEmpty())

        assertEquals(SubmitResult.Accepted, controller.submit(expected))
        assertTrue(controller.waitForConfirmation() is PairingResult.Success)
        assertEquals(1, store.all().size)
    }

    @Test
    fun `cancel sends the wire cancel so the attempt is unusable afterwards`() {
        // Issue #23 (Q13, AC4): cancel is not just a local close — the PC
        // aborts the attempt (see agent test) so the code cannot be reused.
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(offer(), accepted()))
        val controller = PairingController(channel, identity, store)

        controller.begin("host", 47840)
        assertEquals(SubmitResult.Accepted, controller.submit(expected))
        controller.cancel()

        assertTrue(channel.sent.any { it is ControlMessage.Cancel })
        assertTrue(channel.closed)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `cancel completes even when closing the channel throws`() {
        // Manual-testing crash (#23 follow-up): TlsControlChannel.close()
        // threw NetworkOnMainThreadException from the expiry timer (main
        // thread) and crashed the app. cancel() must swallow close/send
        // failures — it is best-effort teardown on every path.
        val throwing = object : ControlChannel {
            override fun connect(host: String, port: Int) {}
            override fun peerCertificateDer(): ByteArray = pcCert
            override fun send(message: ControlMessage) {
                if (message is ControlMessage.Cancel) {
                    throw SecurityException("NetworkOnMainThreadException")
                }
            }
            override fun receive(): ControlMessage? =
                ControlMessage.Offer(1, Base64.getEncoder().encodeToString(nonce))
            override fun close() {
                throw SecurityException("NetworkOnMainThreadException")
            }
        }
        val controller = PairingController(throwing, identity, InMemoryPairedDeviceStore())
        controller.begin("host", 47840)

        controller.cancel() // must not throw
    }

    // --- Expiry-path seam (NetworkOnMainThreadException regression) -------------

    /** A channel whose close records the calling thread and can throw on demand. */
    private class ThreadRecordingChannel(
        private val peerCert: ByteArray,
        offerNonce: ByteArray,
        private val closeThrows: Boolean = false,
    ) : ControlChannel {
        private val offer = ControlMessage.Offer(
            1, Base64.getEncoder().encodeToString(offerNonce),
        )
        val closeThreads = mutableListOf<Thread>()
        val sent = mutableListOf<ControlMessage>()
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = peerCert
        override fun send(message: ControlMessage) { sent.add(message) }
        override fun receive(): ControlMessage? = offer
        override fun close() {
            closeThreads.add(Thread.currentThread())
            if (closeThrows) throw SecurityException("NetworkOnMainThreadException")
        }
    }

    @Test
    fun `expiry cancel and cleared teardowns all run off the calling thread`() {
        // PairingViewModel-level seam: expiry, Cancel button, and onCleared
        // must never touch the network on the calling thread. The VM
        // delegates teardown to PairingTeardown, which this test drives
        // directly — one fresh flow per path, as the VM owns it.
        val caller = Thread.currentThread()

        fun begunController(channel: ThreadRecordingChannel): PairingController {
            val controller = PairingController(channel, identity, InMemoryPairedDeviceStore())
            controller.begin("host", 47840)
            return controller
        }

        val cancelChannel = ThreadRecordingChannel(pcCert, nonce)
        PairingTeardown.cancelAndWait(begunController(cancelChannel)) // waiting Cancel/Back
        val expireChannel = ThreadRecordingChannel(pcCert, nonce)
        PairingTeardown.expireAndWait(begunController(expireChannel)) // countdown expiry
        val clearedChannel = ThreadRecordingChannel(pcCert, nonce)
        PairingTeardown.cleared(begunController(clearedChannel)) // onCleared

        listOf(cancelChannel, expireChannel, clearedChannel).forEach { channel ->
            assertTrue(
                "close must run off the calling thread",
                channel.closeThreads.none { it == caller },
            )
            assertEquals(1, channel.sent.count { it is ControlMessage.Cancel })
            assertEquals(1, channel.closeThreads.size)
        }
    }

    @Test
    fun `a throwing close cannot crash expiry or cancel teardown`() {
        fun begun(closeThrows: Boolean): PairingController {
            val channel = ThreadRecordingChannel(pcCert, nonce, closeThrows = closeThrows)
            val controller = PairingController(channel, identity, InMemoryPairedDeviceStore())
            controller.begin("host", 47840)
            return controller
        }

        PairingTeardown.expireAndWait(begun(closeThrows = true)) // must not throw
        PairingTeardown.cancelAndWait(begun(closeThrows = true)) // must not throw
    }

    @Test
    fun `a mismatch fails at submit without creating a paired device`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(offer()))
        val controller = PairingController(channel, identity, store)

        controller.begin("host", 47840)

        assertEquals(
            SubmitResult.Failure("verification-value-mismatch"),
            controller.submit("000000"),
        )
        assertTrue(channel.sent.none { it is ControlMessage.Submit })
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `a wrong code reported by the pc leaves no paired device`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(
            pcCert,
            listOf(offer(), ControlMessage.SubmitResult(1, false, 4, "wrong-value")),
        )
        val controller = PairingController(channel, identity, store)

        controller.begin("host", 47840)

        assertEquals(SubmitResult.Failure("wrong-value", 4), controller.submit(expected))
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `scanning a different nonce or certificate fails before submit`() {
        val store = InMemoryPairedDeviceStore()
        val nonceChannel = FakeChannel(pcCert, listOf(offer()))
        val nonceController = PairingController(nonceChannel, identity, store)
        nonceController.begin("host", 47840)
        assertEquals(
            SubmitResult.Failure("qr-nonce-mismatch"),
            nonceController.submit(expected, ByteArray(16) { 9 }),
        )

        val fpChannel = FakeChannel(pcCert, listOf(offer()))
        val fpController = PairingController(fpChannel, identity, store)
        fpController.begin("host", 47840)
        assertEquals(
            SubmitResult.Failure("qr-certificate-mismatch"),
            fpController.submit(expected, null, ByteArray(32) { 9 }),
        )
    }

    @Test
    fun `pairing saves the advertised pc name when one is known`() {
        // Issue #19 addendum: discovered pairing knows the advertised PC
        // name; that PC-side name becomes the Phone-side default Display
        // Name (still independently renameable in A9).
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(offer(), accepted(), success()))
        val controller = PairingController(
            channel,
            identity,
            store,
            clock = { 7L },
            pcName = "Living Room PC",
        )

        controller.begin("192.168.1.20", 47840)
        assertEquals(SubmitResult.Accepted, controller.submit(expected))
        val device = (controller.waitForConfirmation() as PairingResult.Success).device

        assertEquals("Living Room PC", device.displayName)
        assertEquals(pcFp.asList(), device.deviceId.asList())
    }

    @Test
    fun `two pcs pair into one phone store without overwriting each other`() {
        // Issue #19 addendum: the old key (the Phone fingerprint) made the
        // second PC replace the first; keyed by pcFp both entries survive.
        val store = InMemoryPairedDeviceStore()
        val otherCert = "other-pc-cert".toByteArray()
        val otherFp = VerificationValue.fingerprint(otherCert)
        val otherNonce = ByteArray(16) { (it * 3).toByte() }
        val otherOffer = ControlMessage.Offer(
            ControlMessage.PROTOCOL_VERSION,
            Base64.getEncoder().encodeToString(otherNonce),
        )
        val otherExpected = VerificationValue.derive(otherFp, identity.fingerprint, otherNonce)

        val first = PairingController(
            FakeChannel(pcCert, listOf(offer(), accepted(), success())),
            identity,
            store,
            clock = { 1L },
            pcName = "Living Room PC",
        )
        first.begin("192.168.1.20", 47840)
        assertEquals(SubmitResult.Accepted, first.submit(expected))
        assertTrue(first.waitForConfirmation() is PairingResult.Success)

        val second = PairingController(
            FakeChannel(otherCert, listOf(otherOffer, accepted(), success())),
            identity,
            store,
            clock = { 2L },
            pcName = "Office PC",
        )
        second.begin("192.168.1.21", 47840)
        assertEquals(SubmitResult.Accepted, second.submit(otherExpected))
        assertTrue(second.waitForConfirmation() is PairingResult.Success)

        assertEquals(2, store.all().size)
        assertEquals(
            "Living Room PC",
            store.findByDeviceId(pcFp)?.displayName,
        )
        assertEquals(
            "Office PC",
            store.findByDeviceId(otherFp)?.displayName,
        )
    }

    @Test
    fun `phone retrying confirm after submitting succeeds once the pc confirms`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(
            pcCert,
            listOf(
                offer(),
                accepted(),
                ControlMessage.Error(1, "awaiting-pc-confirm"),
                success(),
            ),
        )
        val controller = PairingController(channel, identity, store, clock = { 1_000L }, pause = {})

        controller.begin("host", 47840)
        assertEquals(SubmitResult.Accepted, controller.submit(expected))
        val result = controller.waitForConfirmation()

        assertTrue(result is PairingResult.Success)
        assertEquals(2, channel.sent.filterIsInstance<ControlMessage.Confirm>().size)
        assertEquals(1, store.all().size)
    }

    @Test
    fun `confirm retries stop when the attempt expires`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(
            pcCert,
            listOf(offer(), accepted(), ControlMessage.Error(1, "awaiting-pc-confirm")),
        )
        var time = 0L
        val controller = PairingController(
            channel,
            identity,
            store,
            clock = { time += 60_000L; time },
            pause = {},
        )

        controller.begin("host", 47840)
        assertEquals(SubmitResult.Accepted, controller.submit(expected))

        assertEquals(PairingResult.Failure("attempt-expired"), controller.waitForConfirmation())
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `begin started carries the hello anchored deadline`() {
        // Issue #23 (review fix 7): the UI countdown reads this deadline.
        val channel = FakeChannel(pcCert, listOf(offer()))
        val begun = PairingController(
            channel, identity, InMemoryPairedDeviceStore(), clock = { 1_000L },
        ).begin("host", 47840) as BeginResult.Started

        assertEquals(1_000L + PairingAttempt.TTL_MS, begun.deadlineMs)
    }

    @Test
    fun `an ssl alert during begin maps to expired never a raw reason`() {
        // Manual session: a TLS alert dump reached Devices verbatim. The
        // controller must hand the VM a typed cause, not exception text.
        val alertChannel = TestChannel(
            peerCert = pcCert,
            onReceive = {
                throw RuntimeException(
                    "Read error: ssl=0xb4000074db375908: Failure in SSL library, " +
                        "usually a protocol error error:10000419:SSL routines:" +
                        "OPENSSL_internal:TLSV1_ALERT_ACCESS_DENIED",
                )
            },
        )
        val begun = PairingController(alertChannel, identity, InMemoryPairedDeviceStore())
            .begin("host", 47840)

        assertEquals(
            BeginResult.Failure(PairingFailureCause.Expired.wireReason),
            begun,
        )
    }

    @Test
    fun `pairing with no open attempt is rejected before the value is needed`() {
        val store = InMemoryPairedDeviceStore()
        val channel = FakeChannel(pcCert, listOf(ControlMessage.Error(1, "no-open-attempt")))

        assertEquals(
            BeginResult.Failure("no-open-attempt"),
            PairingController(channel, identity, store).begin("host", 47840),
        )
        assertTrue(store.all().isEmpty())
    }
}
