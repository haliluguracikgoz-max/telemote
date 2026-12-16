// Ported from ios/Packages/Transport/Sources/TransportTesting/TransportTesting.swift (Fixtures).
package app.telemote.transport.testing

import app.telemote.core.Bytes
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Files under the repository checkout, for tests (`shared/protocol-fixtures/...`). */
object Fixtures {
    /**
     * The repository root: the nearest folder at or above the working directory (a module folder
     * when Gradle runs the tests) that holds `shared/protocol-fixtures`.
     */
    val repositoryRoot: File by lazy {
        var folder: File? = File(System.getProperty("user.dir")).absoluteFile
        while (folder != null && !File(folder, "shared/protocol-fixtures").isDirectory) {
            folder = folder.parentFile
        }
        folder ?: throw IllegalStateException("no shared/protocol-fixtures above ${System.getProperty("user.dir")}")
    }

    /** How [decode] reads JSON: unknown keys are ignored, as Swift's `JSONDecoder` does. */
    val decoder: Json = Json { ignoreUnknownKeys = true }

    fun file(relativePath: String): File = File(repositoryRoot, relativePath)

    fun bytes(relativePath: String): Bytes = Bytes.wrap(file(relativePath).readBytes())

    /** The file as UTF-8 text; malformed UTF-8 throws. */
    fun string(relativePath: String): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(file(relativePath).readBytes())).toString()
        } catch (error: CharacterCodingException) {
            throw IOException("not UTF-8: $relativePath", error)
        }
    }

    /** A JSON fixture file as [FixtureJson]. */
    fun json(relativePath: String): FixtureJson =
        FixtureJson.parse(string(relativePath)) ?: throw IOException("not JSON: $relativePath")

    /** A JSON fixture file decoded as [T] (a `@Serializable` type). */
    inline fun <reified T> decode(relativePath: String): T = decoder.decodeFromString(string(relativePath))

    /** The DER of the first certificate in a PEM file (the `.cert.pem` files in `tools/mock-tvs/androidtv/certs`). */
    fun pemCertificate(relativePath: String): Bytes {
        val lines = string(relativePath).lines().map { it.trimEnd('\r') }
        val begin = lines.indexOf("-----BEGIN CERTIFICATE-----")
        val end = if (begin < 0) -1 else lines.subList(begin, lines.size).indexOf("-----END CERTIFICATE-----")
        if (begin < 0 || end < 0) throw IOException("no certificate in $relativePath")
        val body = lines.subList(begin + 1, begin + end).joinToString("")
        return Bytes.fromBase64(body) ?: throw IOException("bad base64 in $relativePath")
    }

    /** Bytes from hex text. Whitespace and colons are ignored; anything else must be hex digits. */
    fun hexBytes(hex: String): Bytes {
        val digits = hex.filter { !it.isWhitespace() && it != ':' }
        return Bytes.fromHex(digits) ?: throw IllegalArgumentException("not hex: ${digits.take(40)}")
    }
}
