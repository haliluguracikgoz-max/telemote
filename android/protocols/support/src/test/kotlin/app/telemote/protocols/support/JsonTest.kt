package app.telemote.protocols.support

import app.telemote.core.TVError
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Ported from the "Bounded JSON" suite of ProtocolSupportTests/JSONTests.swift. */
class BoundedJsonTest {
    @Serializable
    private data class Volume(val volume: Int, val muted: Boolean)

    @Test
    fun decodesValidMessages() {
        val json = """{"volume":12,"muted":false}"""
        assertEquals(Volume(12, false), BoundedJson.decode<Volume>(json))
        assertEquals(Volume(12, false), BoundedJson.decode(Volume.serializer(), json.toByteArray()))
    }

    @Test
    fun ignoresUnknownKeysLikeTheIosDecoder() {
        val json = """{"volume":12,"muted":false,"soundOutput":"tv_speaker"}"""
        assertEquals(Volume(12, false), BoundedJson.decode<Volume>(json))
    }

    @Test
    fun rejectsOversizedInput() {
        val limits = JsonLimits(maximumBytes = 16, maximumDepth = 8)
        val error = assertFailsWith<TVError> {
            BoundedJson.validate("""{"volume":12,"muted":false}""".toByteArray(), limits)
        }
        assertEquals(TVError.ProtocolViolation("JSON too large"), error)
    }

    @Test
    fun rejectsDeepNesting() {
        val limits = JsonLimits(maximumBytes = 1_000, maximumDepth = 3)
        BoundedJson.validate("[[[1]]]".toByteArray(), limits)
        val error = assertFailsWith<TVError> { BoundedJson.validate("[[[[1]]]]".toByteArray(), limits) }
        assertEquals(TVError.ProtocolViolation("JSON nested too deeply"), error)
    }

    @Test
    fun ignoresBracketsInsideStrings() {
        val limits = JsonLimits(maximumBytes = 1_000, maximumDepth = 1)
        val json = """{"name":"[[[{{{ \" ]]]","other":"\\"}"""
        BoundedJson.validate(json.toByteArray(), limits)
        val value = JsonValue.parse(json, limits)
        assertEquals("[[[{{{ \" ]]]", value["name"]?.stringValue)
        assertEquals("\\", value["other"]?.stringValue)
    }

    @ParameterizedTest
    @ValueSource(strings = ["]", "[1]]", "{\"a\":1", "[\"open", "}{"])
    fun rejectsUnbalancedInput(text: String) {
        assertFailsWith<TVError.ProtocolViolation> { BoundedJson.validate(text.toByteArray(), JsonLimits.MESSAGE) }
    }

    @Test
    fun reportsUndecodableInputAsAProtocolViolation() {
        val error = assertFailsWith<TVError> { BoundedJson.decode<Volume>("""{"volume":"loud","muted":false}""") }
        assertEquals(TVError.ProtocolViolation("Undecodable JSON"), error)
    }

    @Test
    fun rejectsOverlongNumbersOutsideStrings() {
        val longest = "0." + "1".repeat(JsonLimits.MAXIMUM_NUMBER_LENGTH - 2)
        assertNotNull(JsonValue.parse("[$longest]")[0]?.doubleValue)
        val zeros = "0".repeat(200)
        val overlong = listOf("[${longest}1]", "${longest}1", "[-$longest]", """{"n":1e$zeros}""")
        for (text in overlong) {
            val error = assertFailsWith<TVError>(text.take(8)) {
                BoundedJson.validate(text.toByteArray(), JsonLimits.MESSAGE)
            }
            assertEquals(TVError.ProtocolViolation("JSON number too long"), error)
        }
        val nines = "9".repeat(1_000)
        assertEquals(1_000, JsonValue.parse("""{"id":"$nines"}""")["id"]?.stringValue?.length)
    }
}

/** Ported from the "JSON values" suite of ProtocolSupportTests/JSONTests.swift. */
class JsonValueTest {
    @Test
    fun parsesEveryKindOfValue() {
        val value = JsonValue.parse("""{"a":[1,2.5,"x",true,null,{"b":-3}],"n":12345678}""")
        assertEquals(1, value["a"]?.get(0)?.intValue)
        assertEquals(2.5, value["a"]?.get(1)?.doubleValue)
        assertNull(value["a"]?.get(1)?.intValue)
        assertEquals("x", value["a"]?.get(2)?.stringValue)
        assertEquals(true, value["a"]?.get(3)?.boolValue)
        assertEquals(true, value["a"]?.get(4)?.isNull)
        assertEquals(-3, value["a"]?.get(5)?.get("b")?.intValue)
        assertNull(value["a"]?.get(6))
        assertEquals(12_345_678, value["n"]?.intValue)
        assertNull(value["missing"])
        assertNull(value[0])
    }

    @Test
    fun keepsBooleansAndNumbersApart() {
        val expected = jsonArray(JsonValue.Bool(true), JsonValue.Num(1), JsonValue.Num(0), JsonValue.Bool(false))
        assertEquals(expected, JsonValue.parse("[true,1,0,false]"))
    }

    @Test
    fun encodesDeterministically() {
        val frame = jsonObject {
            put("type", "request")
            put("id", "7")
            put("uri", "ssap://audio/setVolume")
            putObject("payload") {
                put("volume", 15)
                put("ratio", 0.5)
                put("muted", false)
                put("app", JsonValue.Null)
            }
        }
        val text = frame.jsonString()
        val payload = """{"app":null,"muted":false,"ratio":0.5,"volume":15}"""
        assertEquals("""{"id":"7","payload":$payload,"type":"request","uri":"ssap://audio/setVolume"}""", text)
        assertEquals(frame, JsonValue.parse(text))
    }

    @Test
    fun encodesControlCharactersAndQuotes() {
        val text = JsonValue.Str("a\"b\\c\n" + 1.toChar() + "/é").jsonString()
        assertEquals("\"a\\\"b\\\\c\\n" + "\\" + "u0001/é\"", text)
        assertEquals(JsonValue.Str("a\"b\\c\n" + 1.toChar() + "/é"), JsonValue.parse(text))
    }

    @Test
    fun duplicateKeysKeepTheLastValue() {
        val value = jsonObject {
            put("a", 1)
            put("a", 2)
        }
        assertEquals(2, value["a"]?.intValue)
    }

    @Test
    fun hugeNumbersStayNumbers() {
        val value = JsonValue.parse("[1e300,-9223372036854775808,18446744073709551616]")
        assertEquals(1e300, value[0]?.doubleValue)
        assertNull(value[0]?.intValue)
        assertNull(value[0]?.longValue)
        assertEquals(Long.MIN_VALUE, value[1]?.longValue)
        assertNull(value[1]?.intValue)
        assertNull(value[2]?.longValue)
        value.jsonString()
    }

    @Test
    fun aNumberThatIsNotFiniteCannotBeEncoded() {
        val error = assertFailsWith<TVError> { JsonValue.Num(Double.NaN).jsonString() }
        assertEquals(TVError.ProtocolViolation("Unencodable JSON"), error)
    }

    @Serializable
    private data class Envelope(val type: String, val payload: JsonValue)

    @Test
    fun aJsonValueIsAPropertyOfASerializableMessage() {
        val envelope = BoundedJson.decode<Envelope>("""{"type":"response","payload":{"volume":12,"list":[1,"a"]}}""")
        assertEquals(12, envelope.payload["volume"]?.intValue)
        assertEquals("a", envelope.payload["list"]?.get(1)?.stringValue)
        val text = BoundedJson.json.encodeToString(Envelope.serializer(), envelope)
        assertEquals("""{"type":"response","payload":{"list":[1,"a"],"volume":12}}""", text)
    }
}
