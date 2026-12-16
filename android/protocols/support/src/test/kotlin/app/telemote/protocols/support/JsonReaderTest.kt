package app.telemote.protocols.support

import app.telemote.core.TVError
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Ported from ios/Packages/Protocols/Tests/ProtocolSupportTests/JSONReaderTests.swift. */
class JsonReaderTest {
    @Test
    fun aLargeAppListParsesQuickly() {
        val bytes = appList(count = 1_250)
        assertTrue(bytes.size > 1_150_000)
        val started = TimeSource.Monotonic.markNow()
        val list = JsonValue.parse(bytes, JsonLimits.DOCUMENT)
        val elapsed = started.elapsedNow()
        // Generous for a shared CI runner; the reader takes a fraction of it.
        assertTrue(elapsed < 3.seconds, "$elapsed")
        val apps = list["apps"]?.arrayValue ?: error("no apps")
        assertEquals(1_250, apps.size)
        assertEquals("com.example.app1234", apps[1_234]["id"]?.stringValue)
        assertEquals(true, apps[1_234]["visible"]?.boolValue)
        assertEquals(2.5, apps[1_234]["uiRevision"]?.doubleValue)
        assertEquals("media.operation", apps[1_234]["requiredPermissions"]?.get(1)?.stringValue)
        assertEquals(DEEP_LINK_PARAMETERS, apps[1_234]["deeplinkingParams"]?.stringValue)
        assertEquals("Example App 1234 – HD", apps[1_234]["locale"]?.get("titleLarge")?.stringValue)
    }

    @Test
    fun readsTheSameValuesAsKotlinxSerialization() {
        val documents = JsonFuzzTest.SEEDS + listOf(
            """{"s":"${U}00e9\n\"q\"\/","n":[0,-0,-1,2.5,1E+2,1e-2,1e300,-9223372036854775808],"b":[true,false]}""",
            """{"z":null,"o":{},"a":[],"nested":[[{"k":[1,{"m":"v"}]}]],"u":"${U}D83D${U}DE00 ${U}20AC"}""",
            appList(count = 20).toString(Charsets.UTF_8),
        )
        for (text in documents) {
            val decoded = BoundedJson.decode(JsonValueSerializer, text, JsonLimits.DOCUMENT)
            assertEquals(decoded, JsonValue.parse(text, JsonLimits.DOCUMENT), text.take(40))
        }
    }

    @Test
    fun readsEscapesAndUnicode() {
        val text = """["\"\\\/\b\f\n\r\t","${U}00e9${U}20AC","${U}D83D${U}DE00","é€😀","${U}0000",""]"""
        val expected = listOf("\"\\/\b${FORM_FEED}\n\r\t", "é€", "😀", "é€😀", NUL, "")
        assertEquals(JsonValue.Arr(expected.map(JsonValue::Str)), JsonValue.parse(text))
    }

    @Test
    fun brokenTextBecomesReplacementCharacters() {
        val surrogates = JsonValue.parse("""["${U}D800","${U}DC00x","${U}D800${U}0041","${U}DBFF${U}DBFF"]""")
        val expected = listOf(REPLACEMENT, "${REPLACEMENT}x", "${REPLACEMENT}A", REPLACEMENT + REPLACEMENT)
        assertEquals(JsonValue.Arr(expected.map(JsonValue::Str)), surrogates)
        // "a", an invalid byte, "b".
        val invalid = byteArrayOf(0x22, 0x61, 0xFF.toByte(), 0x62, 0x22)
        assertEquals(JsonValue.Str("a${REPLACEMENT}b"), JsonValue.parse(invalid))
    }

    @Test
    fun readsWhitespaceLiteralsAndTopLevelValues() {
        assertEquals(
            jsonArray(JsonValue.Bool(true), JsonValue.Bool(false), JsonValue.Null),
            JsonValue.parse(" \t\n\r[ true , false , null ] \n"),
        )
        assertEquals(JsonValue.Num(5), JsonValue.parse("5"))
        assertEquals(JsonValue.Str("x"), JsonValue.parse("\"x\""))
        assertEquals(JsonValue.Null, JsonValue.parse("null"))
        val withByteOrderMark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "[1]".toByteArray()
        assertEquals(jsonArray(JsonValue.Num(1)), JsonValue.parse(withByteOrderMark))
        assertEquals(2, JsonValue.parse("""{"a":1,"a":2}""")["a"]?.intValue)
        val numbers = listOf(-0.0, 0.5, 100.0, 0.01, 10.0, -12_500.0).map(JsonValue::Num)
        assertEquals(JsonValue.Arr(numbers), JsonValue.parse("[-0,0.5,1E+2,1e-2,10,-12.5e3]"))
    }

    /** Foundation's `JSONDecoder` accepts one trailing comma before `]` or `}`; the reader keeps that. */
    @Test
    fun acceptsOneTrailingCommaLikeTheIosDecoder() {
        assertEquals(jsonArray(JsonValue.Num(1)), JsonValue.parse("[1, ]"))
        val expected = jsonObject {
            put("a", jsonArray(jsonObject {}))
            put("b", 2)
        }
        assertEquals(expected, JsonValue.parse("""{"a":[{},],"b":2 , }"""))
        for (text in listOf("[1, ]", """{"a":[{},],"b":2 , }""")) {
            assertEquals(BoundedJson.decode(JsonValueSerializer, text), JsonValue.parse(text))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", " ", "[,]", "[,1]", "[1,,]", "{,}", """{"a":1,,}""", """{"a":1 "b":2}""", "[01]", "[1.]", "[.5]",
            "[+1]", "[1e]", "[1e+]", "[-]", "[NaN]", "[Infinity]", "[0x10]", "[1e400]", "[-1e400]", "tru", "True",
            "nul", "[1] x", "[1][2]", """{"a" 1}""", "{1:2}", """{"a":}""", "// c\n1", "[1 2]", "\"tab\tinside\"",
            "\"bad \\x escape\"", "\"\\u12G4\"", "\"\\u12\"", "\"\\", "\"open",
        ],
    )
    fun rejectsWhatIsNotJson(text: String) {
        assertFailsWith<TVError.ProtocolViolation> { JsonValue.parse(text) }
    }

    @Test
    fun rejectsANulByte() {
        assertFailsWith<TVError.ProtocolViolation> { JsonValue.parse(NUL) }
    }

    @Test
    fun theReaderAlsoChecksTheDepth() {
        val shallow = JsonReader.read("[[1]]".toByteArray(), maximumDepth = 2)
        assertEquals(jsonArray(jsonArray(JsonValue.Num(1))), shallow)
        assertNull(JsonReader.read("[[[1]]]".toByteArray(), maximumDepth = 2))
        assertNull(JsonReader.read("""{"a":{"b":{}}}""".toByteArray(), maximumDepth = 2))
    }

    companion object {
        /** A backslash and `u`: written apart, so no source line holds a literal escape. */
        const val U = "\\u"
        val FORM_FEED = 12.toChar().toString()
        val NUL = 0.toChar().toString()
        val REPLACEMENT = 0xFFFD.toChar().toString()
        const val DEEP_LINK_PARAMETERS = "{\"contentTarget\":\"\$CONTENTID\"}"

        /**
         * An app list shaped like an LG `listApps` reply, about 940 bytes per app: 1,250 apps make
         * about 1.18 MB, more than the 1.15 MB list LG measured on a TV with many apps.
         */
        fun appList(count: Int): ByteArray {
            val apps = (0 until count).map { number ->
                val resources = "http://192.168.1.20:3000/resources/com.example.app$number/"
                jsonObject {
                    put("id", "com.example.app$number")
                    put("title", "Example App $number")
                    put("version", "1.4.$number")
                    put("vendor", "Example Vendor Ltd.")
                    put("icon", resources + "icon.png")
                    put("largeIcon", resources + "largeIcon.png")
                    put("mediumIcon", resources + "mediumIcon.png")
                    put("bgImage", resources + "bg.jpg")
                    put("splashBackground", resources + "splash.png")
                    put("folderPath", "/mnt/lg/apps/usr/palm/applications/com.example.app$number")
                    put("main", "index.html")
                    put("type", "web")
                    put("visible", true)
                    put("removable", true)
                    put("systemApp", false)
                    put("trustLevel", "default")
                    put("iconColor", "#1a2b3c")
                    put("nativeLifeCycleInterfaceVersion", 2)
                    put("uiRevision", 2.5)
                    put("requiredPermissions", jsonArray(JsonValue.Str("time.query"), JsonValue.Str("media.operation")))
                    put("deeplinkingParams", DEEP_LINK_PARAMETERS)
                    putObject("locale") {
                        put("title", "Appli d’exemple")
                        put("titleLarge", "Example App $number – HD")
                    }
                }
            }
            return jsonObject {
                put("returnValue", true)
                put("apps", JsonValue.Arr(apps))
            }.jsonBytes().toByteArray()
        }
    }
}
