// The Kotlin side of the client identities that TLS presents (the iOS identities live in the Keychain;
// identityKeysSignLikeTLS13 in AppleTransportIntegrationTests.swift is mirrored by signsLikeTls13).
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.testing.FakeClientIdentity
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import javax.security.auth.x500.X500Principal
import javax.net.ssl.X509ExtendedKeyManager
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class ClientIdentitiesTest {
    private val identity = TestCertificates.client()
    private val manager = identity.keyManager as X509ExtendedKeyManager
    private val alias = assertNotNull(manager.chooseClientAlias(arrayOf("RSA"), null, null))

    /** TV servers ask for a certificate from any issuer: the identity always offers its own. */
    @Test
    fun presentsItsCertificateWhateverTheServerAsksFor() {
        val issuers = arrayOf(X500Principal("CN=Some other authority"))
        assertEquals(alias, manager.chooseClientAlias(arrayOf("EC", "RSASSA-PSS"), issuers, null))
        assertEquals(alias, manager.chooseEngineClientAlias(arrayOf("RSA"), issuers, null))
        assertContentEquals(arrayOf(alias), manager.getClientAliases("RSA", null))
        val chain = assertNotNull(manager.getCertificateChain(alias))
        assertEquals(identity.certificateDer, Bytes.wrap(chain.single().encoded))
        assertNotNull(manager.getPrivateKey(alias))
        assertNull(manager.getCertificateChain("other"))
        assertNull(manager.getPrivateKey("other"))
    }

    @Test
    fun isNeverAServer() {
        assertNull(manager.chooseServerAlias("RSA", null, null))
        assertNull(manager.chooseEngineServerAlias("RSA", null, null))
        assertNull(manager.getServerAliases("RSA", null))
    }

    @Test
    fun handsOutCopiesOfItsChain() {
        val chain = assertNotNull(manager.getCertificateChain(alias))
        chain[0] = TestCertificates.server().certificate
        assertEquals(identity.certificateDer, Bytes.wrap(assertNotNull(manager.getCertificateChain(alias))[0].encoded))
    }

    @Test
    fun needsACertificate() {
        val key = assertNotNull(manager.getPrivateKey(alias))
        assertFailsWith<IllegalArgumentException> { PrivateKeyClientIdentity(key, emptyList()) }
    }

    /** TLS 1.3 peers sign the handshake with RSA-PSS: the key must, and the certificate must verify it. */
    @Test
    fun signsLikeTls13() {
        val pss = PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)
        val message = "TLS 1.3 CertificateVerify".encodeUtf8().toByteArray()
        val signer = Signature.getInstance("RSASSA-PSS")
        signer.setParameter(pss)
        signer.initSign(manager.getPrivateKey(alias))
        signer.update(message)
        val signature = signer.sign()
        val verifier = Signature.getInstance("RSASSA-PSS")
        verifier.setParameter(pss)
        verifier.initVerify(assertNotNull(manager.getCertificateChain(alias))[0])
        verifier.update(message)
        assertTrue(verifier.verify(signature))
    }

    /** A client certificate needs TLS, one that TLS can present, and a usable request. */
    @Test
    fun streamRequestsAreCheckedBeforeAnyPacket(): Unit = runBlocking {
        val connector = SocketStreamConnector()
        val tofu = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)
        suspend fun failure(request: StreamRequest): TransportError? = try {
            connector.connect(request).close()
            null
        } catch (error: TransportError) {
            error
        }
        assertEquals(TransportError.InvalidUrl, failure(StreamRequest(host = "", port = 6466)))
        assertEquals(TransportError.InvalidUrl, failure(StreamRequest(host = "[]", port = 6466)))
        assertEquals(TransportError.InvalidUrl, failure(StreamRequest(host = "192.168.1.20", port = 0)))
        assertEquals(TransportError.InvalidUrl, failure(StreamRequest(host = "192.168.1.20", port = -1)))
        assertEquals(TransportError.InvalidUrl, failure(StreamRequest(host = "192.168.1.20", port = 65_536)))
        val plainWithCertificate = StreamRequest(host = "192.168.1.20", port = 6467, clientIdentity = identity)
        assertEquals(TransportError.InvalidUrl, failure(plainWithCertificate))
        val bare = StreamRequest(host = "192.168.1.20", port = 6467, tls = tofu, clientIdentity = FakeClientIdentity(identity.certificateDer))
        assertEquals(TransportError.UnsupportedOnThisPlatform, failure(bare))
        // Trust on first use is for private IP literals only.
        assertEquals(TransportError.Tls(TofuFailure.UntrustedHost), failure(StreamRequest(host = "tv.local", port = 6467, tls = tofu)))
        assertEquals(TransportError.Tls(TofuFailure.UntrustedHost), failure(StreamRequest(host = "8.8.8.8", port = 6467, tls = tofu)))
    }
}
