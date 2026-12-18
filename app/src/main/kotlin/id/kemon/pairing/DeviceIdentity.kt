package id.kemon.pairing

import android.content.Context
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.spec.ECGenParameterSpec
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager

/**
 * The Phone's durable Device Identity: a self-signed P-256 certificate whose
 * SHA-256 fingerprint is bound to every Paired Device. A reinstall creates a
 * new identity and therefore a new Paired Device, even with the same name.
 */
class DeviceIdentity internal constructor(
    val certificateDer: ByteArray,
    private val privateKeyDer: ByteArray,
    val displayName: String,
) {
    val fingerprint: ByteArray get() = VerificationValue.fingerprint(certificateDer)

    private val keyPair: KeyPair by lazy {
        val factory = java.security.KeyFactory.getInstance("EC", PROVIDER)
        val spec = java.security.spec.PKCS8EncodedKeySpec(privateKeyDer)
        val privateKey = factory.generatePrivate(spec)
        val certificate = certificate()
        KeyPair(certificate.publicKey, privateKey)
    }

    fun certificate(): X509Certificate =
        java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(certificateDer.inputStream()) as X509Certificate

    /** A key manager presenting this identity to the PC during TLS client auth. */
    fun keyManager(): X509KeyManager {
        val keyAlias = "kemon-phone"
        val chain = arrayOf(certificate())
        val privateKey = keyPair.private
        return object : X509KeyManager {
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? =
                if (keyType == null || keyType.equals("EC", true)) arrayOf(keyAlias) else null
            override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?): String? = keyAlias
            override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                if (alias == keyAlias) chain else null
            override fun getPrivateKey(alias: String?): PrivateKey? =
                if (alias == keyAlias) privateKey else null
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?): String? = null
        }
    }

    /**
     * TLS 1.3 where available (API 29+); older devices negotiate TLS 1.2 with
     * the same certificate. The PC uses a self-signed certificate, so the
     * ordinary PKI trust manager cannot be used: trust comes from the SAS
     * verification in [PairingController], not from a CA (ADR-0001).
     */
    fun sslContext(): SSLContext {
        // Conscrypt supplies TLS 1.3 even on API 26-28, where the platform
        // stack stops at 1.2. The PC server accepts TLS 1.3 only.
        val context = SSLContext.getInstance(
            "TLSv1.3",
            org.conscrypt.Conscrypt.newProviderBuilder().build(),
        )
        val trustAll = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        context.init(arrayOf<KeyManager>(keyManager()), arrayOf(trustAll), null)
        return context
    }

    companion object {
        private const val PROVIDER = "BC"
        private const val PREFS = "kemon_identity"
        private const val KEY_CERT = "cert"
        private const val KEY_PRIVATE = "private"
        private val encoder = Base64.getUrlEncoder().withoutPadding()
        private val decoder = Base64.getUrlDecoder()

        init {
            if (Security.getProvider(PROVIDER) == null) Security.addProvider(BouncyCastleProvider())
        }

        fun loadOrCreate(context: Context, displayName: String): DeviceIdentity {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val storedCert = prefs.getString(KEY_CERT, null)
            val storedKey = prefs.getString(KEY_PRIVATE, null)
            if (!storedCert.isNullOrBlank() && !storedKey.isNullOrBlank()) {
                return DeviceIdentity(decoder.decode(storedCert), decoder.decode(storedKey), displayName)
            }

            val generator = KeyPairGenerator.getInstance("EC", PROVIDER)
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val pair = generator.generateKeyPair()
            val name = X500Name("CN=Kemon Phone")
            val now = System.currentTimeMillis()
            val notBefore = Date(now - 60_000L)
            val notAfter = Date(now + 10L * 365 * 24 * 60 * 60 * 1000)
            val builder = JcaX509v3CertificateBuilder(
                name,
                BigInteger(64, SecureRandom()),
                notBefore,
                notAfter,
                name,
                pair.public,
            )
            val signer = JcaContentSignerBuilder("SHA256withECDSA").setProvider(PROVIDER).build(pair.private)
            val certificate = JcaX509CertificateConverter().setProvider(PROVIDER)
                .getCertificate(builder.build(signer))

            val identity = DeviceIdentity(certificate.encoded, pair.private.encoded, displayName)
            prefs.edit()
                .putString(KEY_CERT, encoder.encodeToString(identity.certificateDer))
                .putString(KEY_PRIVATE, encoder.encodeToString(identity.privateKeyDer))
                .apply()
            return identity
        }
    }
}
