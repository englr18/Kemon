package id.kemon.pairing

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.security.Security

/**
 * Reproduces the real-device failure: Android exposes a provider called "BC"
 * that has no EC implementation. Looking up EC by that name throws
 * NoSuchAlgorithmException; the bundled provider instance must still work.
 */
class IdentityCryptoTest {
    @Before
    fun installAndroidLikeBc() {
        // A provider named exactly "BC" with no KeyPairGenerator.EC service.
        Security.addProvider(object : java.security.Provider("BC", 1.0, "Android-like BC without EC") {})
    }

    @After
    fun removeBcProviders() {
        while (Security.getProvider("BC") != null) Security.removeProvider("BC")
    }

    @Test
    fun `EC generation ignores the platform provider named BC`() {
        assertNull("the simulated provider must not offer EC", Security.getProvider("BC")?.getService("KeyPairGenerator", "EC"))

        val pair = IdentityCrypto.generateP256()
        val certificate = IdentityCrypto.selfSigned(pair)

        assertEquals(pair.public, certificate.publicKey)
        assertEquals("EC", pair.private.algorithm)
    }

    @Test
    fun `a stored private key is parsed with the same EC capable provider`() {
        val pair = IdentityCrypto.generateP256()
        val certificate = IdentityCrypto.selfSigned(pair)
        val storedKeyDer = pair.private.encoded
        val stored = DeviceIdentity(certificate.encoded, storedKeyDer, "Phone")

        val parsed = IdentityCrypto.privateKeyFromDer(storedKeyDer)

        assertEquals(pair.private.encoded.asList(), parsed.encoded.asList())
        assertEquals("EC", stored.keyManager().getPrivateKey("kemon-phone")?.algorithm)
    }
}
