// Ported from ios/Packages/Transport/Tests/TransportTests/HTTPSupportTests.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class HttpSupportTest {
    @Test
    fun headerNamesAreLowerCasedAndMerged() {
        val headers = HttpHeaderRules.normalized(
            mapOf("Content-Type" to "text/xml", "content-type" to "charset=utf-8", "X-Roku-Reserved" to "1"),
        )
        assertEquals(mapOf("content-type" to "text/xml, charset=utf-8", "x-roku-reserved" to "1"), headers)
    }

    @Test
    fun validNames() {
        for (name in listOf("Content-Type", "x-api-key", "SMART_TV", "a!#$%&'*+-.^_`|~1")) {
            assertTrue(HttpHeaderRules.isValidName(name), name)
        }
    }

    @Test
    fun invalidNames() {
        for (name in listOf("", "Bad Name", "Bad:Name", "naïve", "line\nbreak", "(paren)", "quote\"")) {
            assertFalse(HttpHeaderRules.isValidName(name), name)
        }
    }

    @Test
    fun validValues() {
        for (value in listOf("", "plain", "tab\tinside", "ünïcode ✓", "a=b; c=\"d\"")) {
            assertTrue(HttpHeaderRules.isValidValue(value), value)
        }
    }

    @Test
    fun invalidValues() {
        for (value in listOf("a\r\nX-Injected: 1", "line\nbreak", "nul\u0000", "delete\u007F", "bell\u0007")) {
            assertFalse(HttpHeaderRules.isValidValue(value), value)
        }
    }

    @Test
    fun validationRefusesInjection() {
        HttpHeaderRules.validate(mapOf("Authorization" to "Bearer abc", "X-Empty" to ""))
        assertEquals(
            TransportError.InvalidUrl,
            assertFailsWith<TransportError> { HttpHeaderRules.validate(mapOf("X-Name" to "value\r\nHost: evil")) },
        )
        assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError> { HttpHeaderRules.validate(mapOf("Bad Name" to "value")) })
    }

    @Test
    fun bodyStopsAtTheLimit() {
        val body = ResponseBodyAccumulator(limit = 10)
        body.append(ByteArray(6) { 1 })
        body.append(ByteArray(4) { 2 })
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { body.append(byteArrayOf(3)) })
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { body.appendByte(3) })
        assertEquals(10, body.body.size)
        assertEquals(2, body.body.unsigned(9))
    }

    @Test
    fun byteAppendsHaveTheSameLimit() {
        val body = ResponseBodyAccumulator(limit = 3)
        for (byte in listOf(1, 2, 3)) body.appendByte(byte)
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { body.appendByte(4) })
        assertEquals(Bytes.of(1, 2, 3), body.body)
    }

    @Test
    fun partialChunksCountOnlyTheirOwnBytes() {
        val body = ResponseBodyAccumulator(limit = 4)
        val chunk = byteArrayOf(9, 1, 2, 3, 9)
        body.append(chunk, offset = 1, count = 3)
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { body.append(chunk, offset = 0, count = 2) })
        assertEquals(Bytes.of(1, 2, 3), body.body)
    }

    @Test
    fun declaredLengthIsCheckedFirst() {
        val body = ResponseBodyAccumulator(limit = 100)
        body.checkDeclaredLength(-1)
        body.checkDeclaredLength(100)
        assertEquals(TransportError.ResponseTooLarge, assertFailsWith<TransportError> { body.checkDeclaredLength(101) })
        assertEquals(0, ResponseBodyAccumulator(limit = -5).limit)
    }
}
