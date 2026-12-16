package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Test

class FixtureJsonTest {
    @Test
    fun equalityIsSemantic() {
        assertEquals(FixtureJson.parse("""{"b":[1,2.0],"a":true}"""), FixtureJson.parse("""{ "a": true, "b": [1.0, 2] }"""))
        assertEquals(FixtureJson.parse("-0"), FixtureJson.parse("0"))
        assertEquals(FixtureJson.Num(1.0).hashCode(), FixtureJson.parse("1e0")?.hashCode())
        assertNotEquals(FixtureJson.parse("""{"a":1}"""), FixtureJson.parse("""{"a":"1"}"""))
        assertNotEquals(FixtureJson.parse("[1,2]"), FixtureJson.parse("[2,1]"))
    }

    @Test
    fun jsonTextIsCompactSortedAndStable() {
        val value = FixtureJson.parse("""{"z": "a/b\n\"q\"\u0001", "a": [1, 2.5, null, false], "m": {"y": -3}}""")
        assertEquals("""{"a":[1,2.5,null,false],"m":{"y":-3},"z":"a/b\n\"q\"\u0001"}""", value?.jsonText)
        assertEquals(value, FixtureJson.parse(value?.jsonText.orEmpty()))
        assertEquals("9007199254740992", FixtureJson.Num(9_007_199_254_740_992.0).jsonText)
        assertEquals("1.0E300", FixtureJson.Num(1e300).jsonText)
        assertEquals("null", FixtureJson.Num(Double.NaN).jsonText)
        assertEquals(value?.jsonText, value.toString())
    }

    @Test
    fun containsMatchesSubsetsOfObjects() {
        val message = assertNotNull(FixtureJson.parse("""{"id":1,"method":"hello","params":{"a":[1,{"b":2,"c":3}]}}"""))
        assertTrue(message.contains(FixtureJson.obj("method" to "hello")))
        assertTrue(message.contains(FixtureJson.obj("params" to mapOf("a" to listOf(1, mapOf("b" to 2))))))
        assertFalse(message.contains(FixtureJson.obj("params" to mapOf("a" to listOf(1)))), "arrays keep their length")
        assertFalse(message.contains(FixtureJson.obj("missing" to null)))
        assertTrue(FixtureJson.of(5).contains(FixtureJson.parse("5.0") ?: FixtureJson.Null))
    }

    @Test
    fun accessorsReadOnlyTheirOwnKind() {
        val value = FixtureJson.parse("""{"s":"x","n":3,"f":2.5,"big":1e15,"b":true,"a":[1],"o":{}}""")
        assertEquals("x", value?.get("s")?.stringValue)
        assertEquals(3, value?.get("n")?.intValue)
        assertNull(value?.get("f")?.intValue)
        assertEquals(2.5, value?.get("f")?.doubleValue)
        assertNull(value?.get("big")?.intValue)
        assertEquals(1_000_000_000_000_000L, value?.get("big")?.longValue)
        assertEquals(true, value?.get("b")?.boolValue)
        assertEquals(FixtureJson.Num(1.0), value?.get("a")?.get(0))
        assertNull(value?.get("a")?.get(1))
        assertEquals(emptyMap(), value?.get("o")?.objectValue)
        assertNull(value?.get("s")?.intValue)
        assertNull(value?.get(0))
        assertNull(FixtureJson.parse("1e30")?.longValue)
    }

    @Test
    fun invalidJsonIsNull() {
        val invalid = listOf(
            "", "{", "[1,]", "{\"a\":1,}", "{a:1}", "'x'", "abc", "{\"a\":abc}", "[tru]", "nul", "01", "1.", ".5",
            "+1", "1e", "--1", "NaN", "Infinity", "1e999", "{\"a\":1} x", "\"unterminated", "[1 2]",
        )
        for (text in invalid) {
            assertNull(FixtureJson.parse(text), text)
        }
        assertNull(FixtureJson.parse(Bytes.of(0x22, 0xC3, 0x28, 0x22)), "malformed UTF-8")
        assertEquals(FixtureJson.Str("é"), FixtureJson.parse("\"é\"".encodeUtf8()))
    }

    @Test
    fun builtValuesMatchParsedOnes() {
        val built = FixtureJson.obj(
            "a" to listOf(1, 2L, 3.5f, null),
            "b" to arrayOf<Any>("x", true),
            "c" to FixtureJson.Null,
            "a" to listOf(1, 2, 3.5, null),
        )
        assertEquals(FixtureJson.parse("""{"a":[1,2,3.5,null],"b":["x",true],"c":null}"""), built)
        assertFailsWith<IllegalArgumentException> { FixtureJson.of(Any()) }
        assertFailsWith<IllegalArgumentException> { FixtureJson.of(mapOf(1 to "x")) }
    }

    @Serializable
    private data class Section(val name: String, val count: Int = 0)

    @Test
    fun decodesIntoSerializableTypes() {
        val section = FixtureJson.obj("name" to "keys", "count" to 3, "extra" to "ignored").decode<Section>()
        assertEquals(Section("keys", 3), section)
    }

    @Test
    fun randomAndCutInputNeverThrows() {
        val random = Random(0x4A53_4F4E)
        val seeds = listOf(
            """{"from":"tv","json":{"event":"ms.channel.connect","data":{"clients":[{"id":"x","attributes":{}}]}}}""",
            """[1,-2.5e3,"a\u00e9\n",true,false,null,{"k":[{}]}]""",
        )
        val alphabet = "{}[]\":,0123456789.eE+-truefalsn \\u\n"
        var parsed = 0
        repeat(3_000) { case ->
            val text = when (case % 3) {
                0 -> seeds[case % seeds.size].take(random.nextInt(0, 120))
                1 -> String(CharArray(random.nextInt(0, 40)) { alphabet[random.nextInt(alphabet.length)] })
                else -> {
                    val seed = seeds[case % seeds.size].toCharArray()
                    seed[random.nextInt(seed.size)] = alphabet[random.nextInt(alphabet.length)]
                    String(seed)
                }
            }
            val value = FixtureJson.parse(text)
            if (value != null) {
                parsed += 1
                assertEquals(value, FixtureJson.parse(value.jsonText), text)
            }
        }
        assertTrue(parsed > 100, "parsed $parsed")
    }
}
