package app.telemote.transport

import app.telemote.core.Bytes
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509KeyManager

/**
 * A [ClientIdentity] that TLS can present. The contract carries only the certificate; to sign the
 * handshake, [SocketStreamConnector] needs the key manager behind it. `:transport-android` implements
 * it on an Android Keystore key that never leaves the Keystore.
 */
interface TlsClientIdentity : ClientIdentity {
    /** Presents the certificate and signs with its private key during a TLS handshake. */
    val keyManager: X509KeyManager
}

/**
 * A [TlsClientIdentity] over [privateKey] and its certificate [chain], leaf first. The key may be a
 * handle the provider keeps (an Android Keystore key): it is only used to sign.
 */
class PrivateKeyClientIdentity(privateKey: PrivateKey, chain: List<X509Certificate>) : TlsClientIdentity {
    init {
        require(chain.isNotEmpty()) { "a client identity needs its certificate" }
    }

    override val certificateDer: Bytes = Bytes.wrap(chain.first().encoded)

    override val keyManager: X509KeyManager = FixedKeyManager(privateKey, chain.toTypedArray())
}

/**
 * Presents one certificate and key whatever the server asks for: TV servers ask for a client
 * certificate from any issuer (Android TV Remote v2), and the TLS stack skips a key that does not fit
 * the signature algorithms on offer. No server side.
 */
internal class FixedKeyManager(
    private val privateKey: PrivateKey,
    private val chain: Array<X509Certificate>,
) : X509ExtendedKeyManager() {
    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String = ALIAS

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String = ALIAS

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(ALIAS)

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == ALIAS) chain.clone() else null

    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) privateKey else null

    private companion object {
        const val ALIAS = "telemote-client"
    }
}

/** Why a client identity could not be created, found or deleted. */
sealed class ClientIdentityError(message: String) : Exception(message) {
    override fun fillInStackTrace(): Throwable = this

    /** Labels must be 1..128 printable characters. */
    data object InvalidLabel : ClientIdentityError("invalid label")

    data object KeyGenerationFailed : ClientIdentityError("key generation failed")

    data object SigningFailed : ClientIdentityError("signing failed")

    data object InvalidCertificate : ClientIdentityError("invalid certificate")

    /** The platform key store failed (on Android, the Android Keystore). */
    data object KeyStoreFailed : ClientIdentityError("key store failed")
}
