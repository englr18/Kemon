package id.kemon.pairing

import android.content.Context
import java.security.KeyPair
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager

/**
 * The Phone's durable Device Identity: a self-signed P-256 certificate whose
 * SHA-256 fingerprint is bound to every Paired Device. A reinstall creates a
 * new identity and therefore a new Paired Device, even with the same name.
 *
 * All EC operations go through [IdentityCrypto], which uses its own bundled
 * provider instance rather than Android's limited provider named "BC".
 */
class DeviceIdentity internal constructor(
    val certificateDer: ByteArray,
    private val privateKeyDer: ByteArray,
    val displayName: String,
) {
    val fingerprint: ByteArray get() = VerificationValue.fingerprint(certificateDer)

    private val keyPair: KeyPair by lazy {
        KeyPair(certificate().publicKey, IdentityCrypto.privateKeyFromDer(privateKeyDer))
    }

    fun certificate(): X509Certificate = IdentityCrypto.certificateFromDer(certificateDer)

    /** A key manager presenting this identity to the PC during TLS client auth. */
    fun keyManager(): X509KeyManager {
        val keyAlias = "kemon-phone"
        val chain = arrayOf(certificate())
        val privateKey: PrivateKey = keyPair.private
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

    /** TLS 1.3 via Conscrypt, including on API 26-28 where the platform has no TLS 1.3. */
    fun sslContext(): SSLContext {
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
        private const val PREFS = "kemon_identity"
        private const val KEY_CERT = "cert"
        private const val KEY_PRIVATE = "private"
        private val encoder = Base64.getUrlEncoder().withoutPadding()
        private val decoder = Base64.getUrlDecoder()

        /**
         * Fingerprints a legacy Phone-side entry could have been keyed by:
         * the current Phone identity (issue #19 addendum). A reinstall's old
         * identity is gone with the cleared prefs, so only the current one
         * can be known here.
         */
        fun legacyFingerprints(context: Context): List<ByteArray> {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val storedCert = prefs.getString(KEY_CERT, null) ?: return emptyList()
            return runCatching {
                listOf(VerificationValue.fingerprint(decoder.decode(storedCert)))
            }.getOrDefault(emptyList())
        }

        fun loadOrCreate(context: Context, displayName: String): DeviceIdentity {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val storedCert = prefs.getString(KEY_CERT, null)
            val storedKey = prefs.getString(KEY_PRIVATE, null)
            if (!storedCert.isNullOrBlank() && !storedKey.isNullOrBlank()) {
                // Reading an existing identity must use the same EC-capable
                // provider as creation, or reload fails on Android.
                val identity = DeviceIdentity(decoder.decode(storedCert), decoder.decode(storedKey), displayName)
                identity.keyManager() // forces private-key parsing to happen here
                return identity
            }

            val pair = IdentityCrypto.generateP256()
            val certificate = IdentityCrypto.selfSigned(pair)
            val identity = DeviceIdentity(certificate.encoded, pair.private.encoded, displayName)
            prefs.edit()
                .putString(KEY_CERT, encoder.encodeToString(identity.certificateDer))
                .putString(KEY_PRIVATE, encoder.encodeToString(identity.privateKeyDer))
                .apply()
            return identity
        }
    }
}

/**
 * The Phone's default Display Name: its model, or "Phone" when blank.
 * Shared by every component that persists or presents the Device Identity.
 */
internal fun phoneDisplayName(): String =
    android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Phone"
