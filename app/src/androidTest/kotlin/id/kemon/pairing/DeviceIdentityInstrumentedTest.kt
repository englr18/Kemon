package id.kemon.pairing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on a real Phone/emulator, where the platform provider named "BC" is
 * present and has no EC implementation — the exact condition behind the
 * NoSuchAlgorithmException seen in manual testing.
 */
@RunWith(AndroidJUnit4::class)
class DeviceIdentityInstrumentedTest {
    @Test
    fun loadOrCreate_creates_then_reloads_the_same_identity_on_android() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val first = DeviceIdentity.loadOrCreate(context, "Phone")
        val reloaded = DeviceIdentity.loadOrCreate(context, "Phone")

        assertTrue(first.fingerprint.contentEquals(reloaded.fingerprint))
        assertTrue(first.certificateDer.contentEquals(reloaded.certificateDer))
        assertNotNull(
            "a stored identity must remain usable as a TLS client key",
            reloaded.keyManager().getPrivateKey("kemon-phone"),
        )
    }
}
