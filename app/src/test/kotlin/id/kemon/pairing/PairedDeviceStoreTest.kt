package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
