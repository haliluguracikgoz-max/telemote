// The JVM counterpart of ios/Packages/Transport/Tests/TransportTests/AppleSigningTests.swift: the
// platform signs the template exactly like the vector (RSASSA-PKCS1-v1_5 is deterministic). Uses the
// TEST-ONLY key from the fixture; the Android Keystore provider signs through the same code.
package app.telemote.transport

import app.telemote.core.Bytes
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class CertificateSigningTest {
    private val vector = ClientCertificateVector.load()

    @Test
    fun signsTheVectorCertificate() {
        val certificate = vector.template().sign(privateKey(vector.privateKeyPkcs1))
        assertEquals(vector.certificate, Bytes.wrap(certificate.encoded))
        assertEquals(vector.signature, Bytes.wrap(certificate.signature))
        assertEquals("SHA256withRSA", certificate.sigAlgName)
        assertEquals(3, certificate.version)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertEquals("CN=Telemote", certificate.subjectX500Principal.name)
        assertEquals(null, certificate.extensionValue("2.5.29.15"))
        certificate.verify(certificate.publicKey) // self-signed
    }

    /** A fresh key and template, as the Keystore provider makes them: the certificate verifies. */
    @Test
    fun signsAFreshClientCertificate() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = RsaPublicKey.fromSubjectPublicKeyInfo(Bytes.wrap(pair.public.encoded))
        val template = SelfSignedCertificateTemplate.clientCertificate("Telemote", publicKey)
        val certificate = template.sign(pair.private)
        certificate.verify(pair.public)
        certificate.checkValidity()
        assertEquals(pair.public, certificate.publicKey)
        assertEquals(publicKey, X509.rsaPublicKey(Bytes.wrap(certificate.encoded)))
        assertTrue(certificate.serialNumber.signum() > 0)
        val signer = Signature.getInstance(SelfSignedCertificateTemplate.SIGNATURE_ALGORITHM)
        signer.initVerify(certificate)
        signer.update(template.tbsCertificateDer.toByteArray())
        assertTrue(signer.verify(certificate.signature))
    }

    @Test
    fun aKeyThatCannotSignFails() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        assertEquals(ClientIdentityError.SigningFailed, assertFailsWith<ClientIdentityError> { vector.template().sign(ec.private) })
    }

    private companion object {
        /** A PKCS #1 RSAPrivateKey, wrapped as the PKCS #8 PrivateKeyInfo the JDK reads. */
        fun privateKey(pkcs1: Bytes): PrivateKey {
            val info = Der.sequence(
                listOf(Der.integer(0), X509.algorithmIdentifier(Asn1ObjectIdentifier.RSA_ENCRYPTION), Der.octetString(pkcs1)),
            )
            return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(info.toByteArray()))
        }

        fun java.security.cert.X509Certificate.extensionValue(oid: String): ByteArray? = getExtensionValue(oid)
    }
}
