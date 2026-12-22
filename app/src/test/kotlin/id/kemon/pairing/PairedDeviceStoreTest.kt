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
    fun `rename changes only the display name of the entry bound to that identity`() {
        // FR-11: rename is cosmetic and per-side; a same-named other entry,
        // the identity and the cached address are untouched.
        val store = InMemoryPairedDeviceStore()
        store.save(
            device(1, "Phone").copy(host = "192.168.1.20", port = 47840, lastUsedAtMs = 42L),
        )
        store.save(device(2, "Phone"))

        val renamed = store.rename(ByteArray(32) { 1 }, "Living Room PC")

        assertEquals("Living Room PC", renamed?.displayName)
        val first = store.findByDeviceId(ByteArray(32) { 1 })!!
        assertEquals("Living Room PC", first.displayName)
        assertEquals("192.168.1.20", first.host)
        assertEquals(47840, first.port)
        assertEquals(42L, first.lastUsedAtMs)
        assertEquals("Phone", store.findByDeviceId(ByteArray(32) { 2 })?.displayName)
        assertEquals(2, store.all().size)
    }

    @Test
    fun `renaming an unknown identity creates nothing`() {
        val store = InMemoryPairedDeviceStore()
        store.save(device(1, "Phone"))

        assertNull(store.rename(ByteArray(32) { 9 }, "Ghost"))
        assertEquals(1, store.all().size)
        assertEquals("Phone", store.findByDeviceId(ByteArray(32) { 1 })?.displayName)
    }

    @Test
    fun `a reinstalled phone is a second entry even with the same display name`() {
        // FR-11/§6.8 on the Phone side too: a new Device Identity from a
        // reinstall never silently replaces the stale entry by name.
        val store = InMemoryPairedDeviceStore()
        store.save(device(1, "Pixel 8"))
        store.save(device(2, "Pixel 8"))

        assertEquals(2, store.all().size)
        assertEquals("Pixel 8", store.findByDeviceId(ByteArray(32) { 1 })?.displayName)
        assertEquals("Pixel 8", store.findByDeviceId(ByteArray(32) { 2 })?.displayName)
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
