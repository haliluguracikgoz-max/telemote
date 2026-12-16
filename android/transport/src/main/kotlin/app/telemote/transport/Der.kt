// Ported from ios/Packages/Transport/Sources/Transport/DER.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8

/**
 * A minimal DER (ITU-T X.690) encoder: what Telemote needs to build X.509 client certificates.
 * [DerReader] is the matching reader. Tags are unsigned octet values (0..255).
 */
object Der {
    /** The ASN.1 tags used here (universal class unless noted). */
    object Tag {
        const val BOOLEAN = 0x01
        const val INTEGER = 0x02
        const val BIT_STRING = 0x03
        const val OCTET_STRING = 0x04
        const val NULL = 0x05
        const val OBJECT_IDENTIFIER = 0x06
        const val UTF8_STRING = 0x0C
        const val PRINTABLE_STRING = 0x13
        const val UTC_TIME = 0x17
        const val GENERALIZED_TIME = 0x18
        const val SEQUENCE = 0x30
        const val SET = 0x31

        /** The context-specific, constructed tag `[number]` (EXPLICIT tagging), for numbers 0..30. */
        fun contextSpecific(number: Int): Int = 0xA0 or (number and 0x1F)
    }

    /** The encoded NULL value. */
    val NULL: Bytes = Bytes.of(Tag.NULL, 0x00)

    /** A tag-length-value element with a definite length. */
    fun element(tag: Int, content: Bytes): Bytes =
        Bytes.wrap(byteArrayOf(tag.toByte()) + length(content.size).toByteArray() + content.toByteArray())

    /** A SEQUENCE of already encoded elements. */
    fun sequence(elements: List<Bytes>): Bytes = element(Tag.SEQUENCE, concatenated(elements))

    /** A SET OF already encoded elements, in the ascending order DER requires. */
    fun set(elements: List<Bytes>): Bytes = element(Tag.SET, concatenated(elements.sortedWith(LEXICOGRAPHIC)))

    /** EXPLICIT tagging: the context-specific tag `[number]` around one encoded element. */
    fun explicit(number: Int, inner: Bytes): Bytes = element(Tag.contextSpecific(number), inner)

    /** An INTEGER (two's complement, minimal length). */
    fun integer(value: Long): Bytes {
        val octets = ArrayDeque<Byte>()
        var remaining = value
        do {
            octets.addFirst(remaining.toByte())
            remaining = remaining shr 8
        } while (!isComplete(remaining, octets.first().toInt() and 0xFF))
        return element(Tag.INTEGER, Bytes.wrap(octets.toByteArray()))
    }

    /**
     * An INTEGER from the big-endian magnitude of a non-negative number: leading zero octets are
     * dropped, and one zero octet is added when the high bit is set (so the value stays positive).
     */
    fun unsignedInteger(magnitude: Bytes): Bytes {
        val octets = magnitude.withoutLeadingZeros().toByteArray()
        val content = when {
            octets.isEmpty() -> byteArrayOf(0)
            octets[0].toInt() and 0x80 != 0 -> byteArrayOf(0) + octets
            else -> octets
        }
        return element(Tag.INTEGER, Bytes.wrap(content))
    }

    fun boolean(value: Boolean): Bytes = element(Tag.BOOLEAN, Bytes.of(if (value) 0xFF else 0x00))

    fun octetString(bytes: Bytes): Bytes = element(Tag.OCTET_STRING, bytes)

    /** A BIT STRING whose last octet has [unusedBits] padding bits (0 for keys and signatures). */
    fun bitString(bytes: Bytes, unusedBits: Int = 0): Bytes =
        element(Tag.BIT_STRING, Bytes.wrap(byteArrayOf(unusedBits.toByte()) + bytes.toByteArray()))

    fun utf8String(text: String): Bytes = element(Tag.UTF8_STRING, text.encodeUtf8())

    /** The definite length octets for [count] content octets: short form below 128, long form above. */
    internal fun length(count: Int): Bytes {
        if (count < 0x80) return Bytes.of(maxOf(count, 0))
        val octets = ArrayDeque<Byte>()
        var remaining = count
        while (remaining > 0) {
            octets.addFirst(remaining.toByte())
            remaining = remaining ushr 8
        }
        return Bytes.wrap(byteArrayOf((0x80 or octets.size).toByte()) + octets.toByteArray())
    }

    /** True once the octets written so far encode the whole value: the rest is only sign extension. */
    private fun isComplete(remaining: Long, leadingOctet: Int): Boolean =
        (remaining == 0L && leadingOctet and 0x80 == 0) || (remaining == -1L && leadingOctet and 0x80 != 0)

    private fun concatenated(elements: List<Bytes>): Bytes {
        val result = ByteArray(elements.sumOf { it.size })
        var offset = 0
        for (part in elements) {
            part.toByteArray().copyInto(result, offset)
            offset += part.size
        }
        return Bytes.wrap(result)
    }

    /** Unsigned octet by octet, then the shorter first: the order of DER's SET OF. */
    private val LEXICOGRAPHIC = Comparator<Bytes> { left, right ->
        for (index in 0 until minOf(left.size, right.size)) {
            val difference = left.unsigned(index) - right.unsigned(index)
            if (difference != 0) return@Comparator difference
        }
        left.size - right.size
    }
}

/** These bytes without their leading zero octets (empty when all are zero). */
internal fun Bytes.withoutLeadingZeros(): Bytes {
    var start = 0
    while (start < size && this[start] == 0.toByte()) start++
    return if (start == 0) this else copyOfRange(start, size)
}

/** An ASN.1 OBJECT IDENTIFIER, made by [parse] or [of]. */
class Asn1ObjectIdentifier private constructor(
    /** The arcs, for example [1, 2, 840, 113549, 1, 1, 11]. */
    val arcs: List<ULong>,
) {
    /** The complete DER encoding (tag, length and content). */
    val der: Bytes
        get() {
            var content = base128(arcs[0] * 40u + arcs[1])
            for (arc in arcs.drop(2)) content += base128(arc)
            return Der.element(Der.Tag.OBJECT_IDENTIFIER, Bytes.wrap(content))
        }

    override fun equals(other: Any?): Boolean = other is Asn1ObjectIdentifier && other.arcs == arcs

    override fun hashCode(): Int = arcs.hashCode()

    override fun toString(): String = arcs.joinToString(".")

    companion object {
        /** rsaEncryption (PKCS #1). */
        val RSA_ENCRYPTION = Asn1ObjectIdentifier(listOf(1u, 2u, 840u, 113_549u, 1u, 1u, 1u))

        /** sha256WithRSAEncryption (PKCS #1). */
        val SHA256_WITH_RSA_ENCRYPTION = Asn1ObjectIdentifier(listOf(1u, 2u, 840u, 113_549u, 1u, 1u, 11u))

        /** id-at-commonName (X.520). */
        val COMMON_NAME = Asn1ObjectIdentifier(listOf(2u, 5u, 4u, 3u))

        /** Parses dotted text such as "1.2.840.113549.1.1.11"; null when it is not a valid identifier. */
        fun parse(dotted: String): Asn1ObjectIdentifier? {
            val arcs = dotted.split('.').map { part ->
                if (part.isEmpty() || part.any { it !in '0'..'9' }) return null
                part.toULongOrNull() ?: return null
            }
            return of(arcs)
        }

        /** Null unless there are at least two arcs, the first is 0, 1 or 2 and the second fits under it. */
        fun of(arcs: List<ULong>): Asn1ObjectIdentifier? {
            if (arcs.size < 2 || arcs[0] > 2u) return null
            if (arcs[0] != 2uL && arcs[1] >= 40u) return null
            if (arcs[1] > ULong.MAX_VALUE - 80u) return null
            return Asn1ObjectIdentifier(arcs.toList())
        }

        private fun base128(value: ULong): ByteArray {
            val octets = ArrayDeque<Byte>()
            octets.addFirst((value and 0x7Fu).toByte())
            var remaining = value shr 7
            while (remaining > 0u) {
                octets.addFirst((0x80uL or (remaining and 0x7Fu)).toByte())
                remaining = remaining shr 7
            }
            return octets.toByteArray()
        }
    }
}

/** Why DER input was rejected. */
sealed class DerError(message: String) : Exception(message) {
    override fun fillInStackTrace(): Throwable = this

    /** The input ends inside an element. */
    data object Truncated : DerError("truncated")

    /** An indefinite length (BER, never DER). */
    data object IndefiniteLength : DerError("indefinite length")

    /** A length of more than four octets, or a tag number above 30 (high-tag-number form). */
    data object Unsupported : DerError("unsupported")

    /** The structure needs another element here. */
    data class UnexpectedTag(val expected: Int, val found: Int) : DerError("expected tag $expected, found $found")

    /** The content is malformed for its type, or an algorithm other than the expected one. */
    data object InvalidContent : DerError("invalid content")

    /** Bytes follow the element that should end the input. */
    data object TrailingData : DerError("trailing data")
}

/**
 * Reads DER elements one after another. It never reads past its input, rejects indefinite lengths
 * and high tag numbers, and copies only the elements it returns, so it is safe for untrusted input
 * such as the certificates TVs present.
 */
class DerReader private constructor(private val bytes: ByteArray) {
    constructor(input: Bytes) : this(input.toByteArray())

    /** One element: its tag, its content octets and its complete encoding. */
    data class Element(val tag: Int, val content: Bytes, val encoded: Bytes)

    private var offset = 0

    val isAtEnd: Boolean get() = offset >= bytes.size

    /** The tag of the next element, without reading it. */
    val nextTag: Int? get() = if (isAtEnd) null else bytes[offset].toInt() and 0xFF

    /** Reads the next element. On error the reader does not move. */
    fun next(): Element {
        var cursor = offset
        if (bytes.size - cursor < 2) throw DerError.Truncated
        val tag = bytes[cursor].toInt() and 0xFF
        if (tag and 0x1F == 0x1F) throw DerError.Unsupported
        val first = bytes[cursor + 1].toInt() and 0xFF
        cursor += 2
        var length = first
        if (first and 0x80 != 0) {
            val count = first and 0x7F
            if (count == 0) throw DerError.IndefiniteLength
            if (count > 4) throw DerError.Unsupported
            if (bytes.size - cursor < count) throw DerError.Truncated
            var value = 0L
            for (index in cursor until cursor + count) value = (value shl 8) or (bytes[index].toLong() and 0xFF)
            cursor += count
            if (value > bytes.size - cursor) throw DerError.Truncated
            length = value.toInt()
        }
        if (bytes.size - cursor < length) throw DerError.Truncated
        val end = cursor + length
        val element = Element(
            tag = tag,
            content = Bytes.wrap(bytes.copyOfRange(cursor, end)),
            encoded = Bytes.wrap(bytes.copyOfRange(offset, end)),
        )
        offset = end
        return element
    }

    /** Reads the next element, which must have [tag]. */
    fun read(tag: Int): Element {
        val element = next()
        if (element.tag != tag) throw DerError.UnexpectedTag(expected = tag, found = element.tag)
        return element
    }

    /** A reader over the content of the next element, which must be the constructed [tag]. */
    fun readConstructed(tag: Int = Der.Tag.SEQUENCE): DerReader = DerReader(read(tag).content)

    /** The next element when it has [tag], else null (OPTIONAL and DEFAULT fields). */
    fun readIfPresent(tag: Int): Element? = if (nextTag == tag) next() else null

    /** Throws [DerError.TrailingData] unless every byte was read. */
    fun finish() {
        if (!isAtEnd) throw DerError.TrailingData
    }
}

/**
 * The big-endian magnitude of a non-negative INTEGER without leading zero octets (zero is one zero
 * octet); null for other tags and for negative or empty integers.
 */
val DerReader.Element.unsignedIntegerMagnitude: Bytes?
    get() {
        if (tag != Der.Tag.INTEGER || content.isEmpty() || content.unsigned(0) and 0x80 != 0) return null
        val magnitude = content.withoutLeadingZeros()
        return if (magnitude.isEmpty()) Bytes.of(0) else magnitude
    }
