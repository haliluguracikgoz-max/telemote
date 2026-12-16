package app.telemote.discovery

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Strict UTF-8, as Swift's `String(validating:as:)` reads it: malformed input gives null. */
internal object Utf8 {
    fun decode(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, from, to - from)).toString()
        } catch (error: CharacterCodingException) {
            null
        }
    }

    /** The UTF-8 size of [text] (a lone surrogate counts 3 bytes, as a replacement would). */
    fun length(text: String): Int {
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val char = text[index]
            bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                    index += 1
                    4
                }
                else -> 3
            }
            index += 1
        }
        return bytes
    }
}
