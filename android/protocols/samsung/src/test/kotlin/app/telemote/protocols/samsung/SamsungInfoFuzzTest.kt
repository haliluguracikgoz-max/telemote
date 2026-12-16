// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungInfoFuzzTests.swift (device info part).
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import org.junit.jupiter.api.Test

/**
 * Fixed-seed fuzz of the device info body (`GET http://<ip>:8001/api/v2/`): every body cut at every
 * byte, damaged bytes, every value given a wrong type or removed, a broken `isSupport`, oversized
 * and deeply nested bodies (docs/protocols/samsung.md §3 and §8).
 */
class SamsungInfoFuzzTest {
    /** A body cut at any byte is refused. */
    @Test
    fun everyCutBodyIsRefused() {
        val findings = FuzzFindings()
        for (body in bodies()) {
            for (end in SamsungEventFuzzTest.cutPoints(body.size)) {
                val cut = body.copyOfRange(0, end)
                if (parsed(cut) != null) findings.note("read", text(cut))
            }
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Damaged bytes (NUL, quotes, brackets, bytes that break UTF-8, a byte order mark, cuts and
     * repeats) never break the limits.
     */
    @Test
    fun damagedBytesKeepTheLimits() {
        val random = SplitMix64(0x0000_B17E_5000)
        val bodies = bodies().map { it.toByteArray() }
        val findings = FuzzFindings()
        var read = 0
        repeat(3_000) {
            val body = Bytes.wrap(FuzzBytes.damage(random.pick(bodies), random))
            val info = parsed(body) ?: return@repeat
            read += 1
            findings.note(violation(info), text(body))
        }
        assertTrue(read > 20, "$read")
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Any value given another type or removed: the body is refused exactly when `device` is no object
     * or no `type` says "Samsung SmartTV", flags read true only from the string "true", and nothing
     * breaks the limits.
     */
    @Test
    fun wrongTypesAnywhereFollowTheRules() {
        val findings = FuzzFindings()
        var variants = 0
        for (body in bodies()) {
            val tree = JsonValue.parse(body, JsonLimits.DOCUMENT)
            for (path in tree.paths(limit = 64)) {
                for (edit in FuzzJson.edits) {
                    val mutated = tree.applying(edit, path)
                    variants += 1
                    findings.note(problem(mutated), mutated.jsonString())
                }
            }
        }
        assertTrue(variants > 3_000)
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * `isSupport` is JSON inside a string: whole, it is kept; damaged, wrongly typed or too deep, it
     * is dropped and the rest of the info still decodes the same.
     */
    @Test
    fun aBrokenIsSupportIsDropped() {
        val body = SamsungFixtures.infoBody(SamsungTizenTest.INFO_2020)
        val tree = JsonValue.parse(body, JsonLimits.DOCUMENT)
        val inner = assertNotNull(tree["isSupport"]?.stringValue)
        val reference = SamsungDeviceInfo.parse(body)
        val limits = JsonLimits(maximumBytes = SamsungDeviceInfo.MAXIMUM_BODY_BYTES, maximumDepth = 16)
        val random = SplitMix64(0x0000_1550_0127)
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        val variants = mutableListOf(inner, deep, "", "null", "[]", "\"{}\"", inner.dropLast(1))
        repeat(500) { variants.add(SamsungEventTest.mutate(inner, random)) }
        val findings = FuzzFindings()
        for (variant in variants) {
            val data = tree.applying(JsonEdit.Put(JsonValue.Str(variant)), listOf(JsonStep.Key("isSupport"))).jsonBytes()
            val info = parsed(data)
            val rest = info?.copy(isSupport = reference.isSupport, supportsTouchPad = reference.supportsTouchPad)
            val expected = try {
                JsonValue.parse(variant, limits).objectValue
            } catch (_: TVError) {
                null
            }
            if (info?.isSupport != expected || rest != reference) findings.note("isSupport", variant)
        }
        assertTrue(reference.isSupport != null)
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Too deep is refused before it is read, over 256 KiB is refused, exactly 256 KiB is read, and a
     * 200 000-character name is capped; all in bounded time.
     */
    @Test
    fun hugeBodiesEndQuickly() {
        val limit = SamsungDeviceInfo.MAXIMUM_BODY_BYTES
        val body = SamsungFixtures.infoBody(SamsungTizenTest.INFO_2020)
        val padded = body + Bytes.wrap(ByteArray(limit - body.size) { ' '.code.toByte() })
        val nesting = "[".repeat(100_000) + "]".repeat(100_000)
        val deep = Bytes.wrap(SamsungText.utf8("""{"device":$nesting,"type":"Samsung SmartTV"}"""))
        val name = listOf(JsonStep.Key("device"), JsonStep.Key("name"))
        val tree = JsonValue.parse(body, JsonLimits.DOCUMENT)
        val named = tree.applying(JsonEdit.Put(JsonValue.Str("A".repeat(200_000))), name).jsonBytes()
        var read = emptyList<Boolean>()
        var longName: SamsungDeviceInfo? = null
        val time = measureTime {
            read = listOf(padded, padded + Bytes.of(0x20), deep).map { parsed(it) != null }
            longName = parsed(named)
        }
        assertTrue(time < 20.seconds, "$time")
        assertEquals(listOf(true, false, false), read)
        assertEquals(SamsungDeviceInfo.parse(body), SamsungDeviceInfo.parse(padded))
        assertEquals("A".repeat(100), SamsungText.displayText(longName?.name, 100))
    }

    companion object {
        private val INFO_FIXTURES = listOf(
            SamsungTizenTest.INFO_2015, SamsungTizenTest.INFO_2016, SamsungTizenTest.INFO_2017,
            SamsungTizenTest.INFO_2020, SamsungTizenTest.INFO_2020_STANDBY, SamsungTizenTest.INFO_FRAME_2022,
        )

        fun bodies(): List<Bytes> = INFO_FIXTURES.map(SamsungFixtures::infoBody)

        private fun text(body: Bytes): String = SamsungTextFuzzTest.strictUtf8(body.toByteArray())
            ?: "${body.size} bytes, not UTF-8"

        private fun parsed(body: Bytes): SamsungDeviceInfo? = try {
            SamsungDeviceInfo.parse(body)
        } catch (_: TVError) {
            null
        }

        /**
         * The flag rule written out again: the string "true" in any case is true, any other string
         * false, anything else unknown.
         */
        private fun flag(value: JsonValue?): Boolean? = (value as? JsonValue.Str)?.value?.let { it.lowercase() == "true" }

        /**
         * What in a decoded info breaks the limits, or null: the year, the name, model, id and MAC as
         * the controller takes them for `TVDevice`.
         */
        internal fun violation(info: SamsungDeviceInfo): String? {
            val year = info.modelYear
            if (year != null && year !in 2_000..2_099) return "model year"
            val name = SamsungText.displayText(info.name, 100)
            if (name != null && !SamsungParserRules.isShowable(name, 100)) return "name"
            val model = SamsungText.displayText(info.modelName, 40)
            if (model != null && !SamsungParserRules.isShowable(model, 40)) return "model"
            val uuid = SamsungDeviceInfo.uuid(info.deviceId)
            if (uuid != null && !SamsungTextFuzzTest.isUuid(uuid)) return "device id"
            val mac = info.wakeOnLanAddress
            if (mac != null && !SamsungTextFuzzTest.isUsable(mac)) return "MAC"
            return if (info.supportsTouchPad != null && info.isSupport == null) "touch pad without isSupport" else null
        }

        /** What the parser gets wrong about [body] by the rules of the fixtures README, or null. */
        fun problem(body: JsonValue): String? {
            val info = parsed(body.jsonBytes())
            val smartTv = JsonValue.Str("Samsung SmartTV")
            val device = body["device"]?.objectValue
            if (device == null || (body["type"] != smartTv && device["type"] != smartTv)) {
                return if (info == null) null else "accepted"
            }
            if (info == null) return "refused"
            if (info.supportsTokenAuth != (flag(device["TokenAuthSupport"]) == true)) return "token flag"
            if (info.isFrameTv != flag(device["FrameTVSupport"])) return "frame flag"
            val power = device["PowerState"]?.stringValue?.lowercase()
            if (info.powerState?.wireName != (if (power == "on" || power == "standby") power else null)) return "power state"
            return violation(info)
        }
    }
}
