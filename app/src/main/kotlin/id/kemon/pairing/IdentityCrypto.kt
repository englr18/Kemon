package id.kemon.pairing

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * Crypto for the Phone's Device Identity.
 *
 * Android already registers a provider called "BC" that does **not** offer EC
 * key generation, so looking the provider up by name (`getInstance("EC", "BC")`)
 * throws `NoSuchAlgorithmException` on a real handset. We therefore keep our
 * own [BouncyCastleProvider] **instance** and pass it to every JCA call that
 * needs EC — name lookup is never involved. Stored identities are parsed with
 * that same instance so reloads behave identically to creation.
 */
internal object IdentityCrypto {
    /** Bundled BC instance; deliberately not named "BC" to avoid platform collisions. */
    val provider: Provider = BouncyCastleProvider()

    init {
        // Registering is not required for the direct-instance calls above, but
        // makes the provider available to any BC JCA helper that looks one up.
        Security.addProvider(provider)
    }

    fun generateP256(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC", provider)
        generator.initialize(ECGenParameterSpec("secp256r1"))
        return generator.generateKeyPair()
    }

    fun privateKeyFromDer(der: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC", provider).generatePrivate(PKCS8EncodedKeySpec(der))

    fun certificateFromDer(der: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

    fun selfSigned(pair: KeyPair): X509Certificate {
        val name = X500Name("CN=Kemon Phone")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            name,
            BigInteger(64, SecureRandom()),
            Date(now - 60_000L),
            Date(now + 10L * 365 * 24 * 60 * 60 * 1000),
            name,
            pair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withECDSA")
            .setProvider(provider)
            .build(pair.private)
        return JcaX509CertificateConverter()
            .setProvider(provider)
            .getCertificate(builder.build(signer))
    }
}
