// Ported from ios/Packages/Transport/Sources/Transport/Hashing.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.security.MessageDigest

/** SHA-256 digests (certificate pins, pairing secrets), FIPS 180-4, from the platform provider. */
object Hashing {
    fun sha256(data: Bytes): Bytes = sha256(data.toByteArray())

    fun sha256(data: ByteArray): Bytes = Bytes.wrap(MessageDigest.getInstance("SHA-256").digest(data))
}

/** The certificate [der] with its SHA-256 fingerprint. */
fun PeerCertificate(der: Bytes): PeerCertificate = PeerCertificate(der = der, sha256 = Hashing.sha256(der))
