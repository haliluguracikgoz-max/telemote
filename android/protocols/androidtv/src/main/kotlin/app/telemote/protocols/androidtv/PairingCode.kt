package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.transport.DerError
import app.telemote.transport.RsaPublicKey
import app.telemote.transport.X509
import java.security.MessageDigest

/** Why a code cannot be used. [code] matches `invalid_codes[].error` in `pairing-secret-vectors.json`. */
internal enum class PairingCodeError(val code: String) {
    BadLength("bad_length"),
    NotHex("not_hex"),
    CheckByteMismatch("check_byte_mismatch"),
}

internal class PairingCodeException(val error: PairingCodeError) : Exception(error.code) {
    override fun fillInStackTrace(): Throwable = this
}

/**
 * The six hexadecimal digits the TV shows (§6.3): the check byte (the first byte of the secret),
 * then the two-byte nonce that goes into the secret. A code is a secret: never log it.
 */
internal class PairingCode private constructor(
    /** 0..255. */
    val checkByte: Int,
    val nonce: Bytes,
) {
    override fun toString(): String = "PairingCode(<redacted>)"

    companion object {
        private const val LENGTH = 6

        /**
         * Strict parsing: exactly six ASCII hexadecimal digits, either case. Normalize what the user
         * typed with `CodeFormat.SIX_HEX.normalized` first (spaces, dashes, other scripts' digits).
         */
        fun parse(code: String): PairingCode {
            if (code.codePointCount(0, code.length) != LENGTH) throw PairingCodeException(PairingCodeError.BadLength)
            // Six code points, each an ASCII hex digit, are six chars.
            val values = IntArray(LENGTH) { index ->
                hexValue(code.codePointAt(code.offsetByCodePoints(0, index)))
                    ?: throw PairingCodeException(PairingCodeError.NotHex)
            }
            val bytes = IntArray(LENGTH / 2) { (values[2 * it] shl 4) or values[2 * it + 1] }
            return PairingCode(bytes[0], Bytes.of(bytes[1], bytes[2]))
        }

        /** ASCII hexadecimal digits only: full-width forms are the normalizer's job. */
        private fun hexValue(codePoint: Int): Int? = when (codePoint) {
            in '0'.code..'9'.code -> codePoint - '0'.code
            in 'A'.code..'F'.code -> codePoint - 'A'.code + 10
            in 'a'.code..'f'.code -> codePoint - 'a'.code + 10
            else -> null
        }
    }
}

/**
 * The pairing secret (§6.3): alpha = SHA-256(client modulus ‖ client exponent ‖ server modulus ‖
 * server exponent ‖ nonce), each number big-endian without leading zero bytes. The RSA keys come
 * from the DER certificates through Transport's [X509] parser, as on iOS, so the JVM tests run the
 * parser the phone runs. The secret is a credential: never log it.
 */
internal object PairingSecret {
    fun alpha(clientCertificate: Bytes, serverCertificate: Bytes, nonce: Bytes): Bytes {
        val client = rsaPublicKey(clientCertificate)
        val server = rsaPublicKey(serverCertificate)
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf(client.modulus, client.exponent, server.modulus, server.exponent, nonce)) {
            digest.update(part.toByteArray())
        }
        return Bytes.wrap(digest.digest())
    }

    /**
     * The secret for [code]. Throws [PairingCodeError.CheckByteMismatch] when the code's first byte
     * does not match the secret: the TV would refuse it, so the client asks again without sending
     * anything.
     */
    fun secret(code: PairingCode, clientCertificate: Bytes, serverCertificate: Bytes): Bytes {
        val digest = alpha(clientCertificate, serverCertificate, code.nonce)
        if (digest.unsigned(0) != code.checkByte) throw PairingCodeException(PairingCodeError.CheckByteMismatch)
        return digest
    }

    /** Modulus and exponent of the certificate's RSA key, without leading zero bytes. */
    private fun rsaPublicKey(certificate: Bytes): RsaPublicKey = try {
        X509.rsaPublicKey(certificate)
    } catch (_: DerError) {
        // Malformed, or not an RSA key.
        throw TVError.ProtocolViolation("Unsupported certificate")
    }
}
