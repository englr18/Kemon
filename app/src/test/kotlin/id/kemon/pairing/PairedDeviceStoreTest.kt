package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class PairedDeviceStoreTest {
    private fun device(id: Byte, name: String) = PairedDevice(
        deviceId = ByteArray(32) { id },
        displayName = name,
        pcFp = ByteArray(32) { 7 },
        movementKey = ByteArray(32) { 8 },
        createdAtMs = 1_000L,
    )

    @Test
    fun `a paired device is bound to identity not display name`() {
        val store = InMemoryPairedDeviceStore()
        store.save(device(1, "Phone"))
        store.save(device(1, "Renamed phone"))
        store.save(device(2, "Phone"))

        assertEquals(2, store.all().size)
        assertEquals("Renamed phone", store.findByDeviceId(ByteArray(32) { 1 })?.displayName)
    }

    @Test
    fun `revocation removes the device but allows pairing again with a fresh attempt`() {
        val store = InMemoryPairedDeviceStore()
        store.save(device(1, "Phone"))
        store.revoke(ByteArray(32) { 1 })
        assertNull(store.findByDeviceId(ByteArray(32) { 1 }))

        // Nothing in the store bars the same identity from pairing again.
        store.save(device(1, "Phone"))
        assertEquals(1, store.all().size)
    }

    // FR-04: entries persisted before the cached address existed (or from an
    // older install) must still load; they simply have no address to target.
    @Test
    fun `entries written before fr04 migrate with no cached address`() {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val old = org.json.JSONObject().apply {
            put("deviceId", encoder.encodeToString(ByteArray(32) { 1 }))
            put("displayName", "Phone")
            put("pcFp", encoder.encodeToString(ByteArray(32) { 2 }))
            put("movementKey", encoder.encodeToString(ByteArray(32) { 3 }))
            put("createdAtMs", 1_000L)
        }

        val restored = PairedDeviceJson.fromJson(old)!!

        assertNull(restored.host)
        assertNull(restored.port)
        assertNull(restored.lastUsedAtMs)
        assertEquals(1_000L, restored.createdAtMs)
    }

    @Test
    fun `the cached address and last use round-trip through json`() {
        val device = device(1, "Phone").copy(
            host = "192.168.1.20",
            port = 47840,
            lastUsedAtMs = 42L,
        )

        val restored = PairedDeviceJson.fromJson(PairedDeviceJson.toJson(device))!!

        assertEquals("192.168.1.20", restored.host)
        assertEquals(47840, restored.port)
        assertEquals(42L, restored.lastUsedAtMs)
        assertEquals(device.deviceId.asList(), restored.deviceId.asList())
    }
}
