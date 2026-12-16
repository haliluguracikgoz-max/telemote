// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.KeyAction
import app.telemote.core.MacAddress
import app.telemote.core.TVError
import app.telemote.core.encodeUtf8
import app.telemote.transport.WakeOnLan
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail

/**
 * Replays every case of `shared/protocol-fixtures/roku/manifest.json`. The mock TV's self-test
 * checks the same cases against the reference client (`tools/mock-tvs/roku/lib/reference.mjs`), so
 * the adapter parses, classifies and encodes exactly like it.
 */
class RokuFixtureReplayTest {
    @Test
    fun manifestLoads() {
        val manifest = RokuFixtures.manifest
        assertEquals(1, manifest.formatVersion)
        assertEquals("roku", manifest.brand)
        assertTrue(manifest.http.size >= 65)
        assertTrue(manifest.parsing.size >= 45)
        assertTrue(manifest.encoding.size >= 20)
    }

    @TestFactory
    fun parsingCases(): List<DynamicTest> =
        RokuFixtures.manifest.parsing.map { fixture -> dynamicTest(fixture.id) { checkParsing(fixture) } }

    private fun checkParsing(fixture: ParsingFixture) {
        val body = fixture.bodyData()
        val expected = ParsedValues.expected(fixture.parser, fixture.expect)
        val parsed = try {
            ParsedValues.parse(fixture.parser, body)
        } catch (error: TVError) {
            assertEquals("reject", fixture.result, "rejected ($error), but the reference accepts it")
            assertTrue(error.isProtocolViolation)
            return
        }
        assertEquals("accept", fixture.result, "accepted, but the reference rejects it")
        if (expected != null) {
            assertEquals(expected, parsed)
        }
    }

    @TestFactory
    fun httpCases(): List<DynamicTest> =
        RokuFixtures.manifest.http.map { fixture -> dynamicTest(fixture.id) { checkHttp(fixture) } }

    private fun checkHttp(fixture: HttpFixture) {
        val response = fixture.httpResponse()
        if (response == null) {
            assertEquals(EcpOutcome.Unreachable.rawValue, fixture.outcome)
            return
        }
        val outcome = EcpOutcome.classify(response.status, response.body)
        assertEquals(fixture.outcome, outcome.rawValue)
        assertEquals(outcome == EcpOutcome.Ok, outcome.error == null)
        val parser = fixture.parser ?: return
        val expected = ParsedValues.expected(parser, fixture.expect) ?: return
        assertEquals(expected, ParsedValues.parse(parser, response.body))
    }

    @TestFactory
    fun encodingCases(): List<DynamicTest> =
        RokuFixtures.manifest.encoding.map { fixture -> dynamicTest(fixture.id) { checkEncoding(fixture) } }

    private fun checkEncoding(fixture: EncodingFixture) {
        when (fixture.kind) {
            "key" -> {
                val action = KeyAction.entries.firstOrNull { EcpTarget.command(it) == fixture.action }
                    ?: fail("Unknown action ${fixture.action}")
                val key = fixture.key ?: fail("No key")
                assertEquals(fixture.targets, listOf(EcpTarget.key(key, action)))
            }
            "text" -> assertEquals(fixture.targets, EcpTarget.literals(fixture.text ?: fail("No text")))
            "launch" -> {
                val appId = fixture.appId ?: fail("No app id")
                val parameters = (fixture.params ?: emptyList()).mapNotNull { pair ->
                    if (pair.size == 2) EcpParameter(pair[0], pair[1]) else null
                }
                assertEquals(fixture.targets, listOf(EcpTarget.launch(appId, parameters)))
            }
            "icon" -> assertEquals(fixture.targets, listOf(EcpTarget.icon(fixture.appId ?: fail("No app id"))))
            "magicPacket" -> {
                // The app wakes the TV with Transport's packet (the adapter sends none itself).
                val mac = MacAddress.parse(fixture.mac ?: "") ?: fail("Bad MAC address")
                assertEquals(fixture.packetBase64, WakeOnLan.magicPacket(mac).base64())
            }
            else -> fail("Unknown encoding kind ${fixture.kind}")
        }
    }

    @Test
    fun deepLinksBecomeLaunchParameters() {
        val reserved = "contentId=s1%3Ae2%20%26%20more%2Fx%3Fy%3Dz&mediaType=series"
        val parameters = EcpTarget.launchParameters(reserved) ?: fail("No parameters")
        val expected = listOf(
            EcpParameter("contentId", "s1:e2 & more/x?y=z"),
            EcpParameter("mediaType", "series"),
        )
        assertEquals(expected, parameters)
        // The deep-link-reserved fixture's target, built from the deep link.
        assertEquals("/launch/12?$reserved", EcpTarget.launch("12", parameters))
        fun contentId(value: String) = listOf(EcpParameter("contentId", value))
        assertEquals(contentId("abc"), EcpTarget.launchParameters("?contentId=abc"))
        assertEquals(contentId("a1b2c3"), EcpTarget.launchParameters("a1b2c3"))
        // An invalid escape is kept as typed, and `+` is not a space.
        assertEquals(contentId("100%"), EcpTarget.launchParameters("contentId=100%"))
        assertEquals(contentId("a+b"), EcpTarget.launchParameters("contentId=a+b"))
        assertEquals(emptyList<EcpParameter>(), EcpTarget.launchParameters(null))
        assertEquals(emptyList<EcpParameter>(), EcpTarget.launchParameters(""))
        assertNull(EcpTarget.launchParameters("=x"))
        assertNull(EcpTarget.launchParameters(List(17) { "a=1" }.joinToString("&")))
        assertNull(EcpTarget.launchParameters("a".repeat(2_049)))
    }
}

/** Parser and classifier details beyond the fixtures. */
class EcpParsingTest {
    private fun deviceInfo(inner: String): Bytes = "<device-info>$inner</device-info>".encodeUtf8()

    @Test
    fun nestingIsLimitedTo64Levels() {
        // The root is level 1: 63 nested elements reach the limit, 64 pass it.
        EcpParser.deviceInfo(deviceInfo("<a>".repeat(63) + "</a>".repeat(63)))
        val tooDeep = deviceInfo("<a>".repeat(64) + "</a>".repeat(64))
        assertThrows<TVError.ProtocolViolation> { EcpParser.deviceInfo(tooDeep) }
        // Self-closing elements open no level.
        EcpParser.deviceInfo(deviceInfo("<a>".repeat(63) + "<b/>" + "</a>".repeat(63)))
    }

    @Test
    fun entitiesFollowTheXmlRules() {
        val decoded = EcpXml.parse("<a>&amp;&lt;&gt;&quot;&apos;&#65;&#x1F600;&#x10FFFF;</a>".encodeUtf8())
        assertEquals("&<>\"'A😀􏿿", decoded.text)
        for (body in listOf("<a>&#xD800;</a>", "<a>&#X41;</a>", "<a>&#x110000;</a>", "<a>&#0;</a>", "<a>&abcdefghijk;</a>")) {
            assertThrows<TVError.ProtocolViolation>(body) { EcpXml.parse(body.encodeUtf8()) }
        }
    }

    @Test
    fun textIsTrimmedWithJavaScriptWhitespace() {
        val info = EcpParser.deviceInfo(deviceInfo("<user-device-name>　  Den  </user-device-name>"))
        assertEquals("Den", info.displayName)
        assertEquals("x", EcpText.trimmed("﻿\t x  "))
        assertEquals("", EcpText.trimmed(" \n "))
    }

    @Test
    fun valuesAreReadDefensively() {
        expectEquals(-15L, EcpValue.integer("-15"))
        assertNull(EcpValue.integer("+15"))
        assertNull(EcpValue.integer("1234567890123456"))
        expectEquals(123_456_789_012_345L, EcpValue.integer("123456789012345"))
        expectEquals(6_916L, EcpValue.milliseconds("6916 MS"))
        assertNull(EcpValue.milliseconds("-1"))
        assertEquals("02:1a:2b:3c:4d:5e", EcpValue.mac("02-1A-2B-3C-4D-5E"))
        assertNull(EcpValue.mac("02:1a-2b:3c:4d:5e"))
        assertEquals(true, EcpValue.bool(" TRUE "))
        assertNull(EcpValue.bool("yes"))
    }

    @Test
    fun limitedModeMarkerMatchesAnyCase() {
        val shouted = "ECP COMMAND NOT ALLOWED IN LIMITED MODE.".encodeUtf8()
        assertEquals(EcpOutcome.LimitedMode, EcpOutcome.classify(403, shouted))
        assertEquals(EcpOutcome.Forbidden, EcpOutcome.classify(403, "Limited".encodeUtf8()))
        assertEquals(EcpOutcome.OtherError, EcpOutcome.classify(500, Bytes.EMPTY))
        assertEquals(EcpOutcome.Ok, EcpOutcome.classify(204, Bytes.EMPTY))
    }

    @Test
    fun iconsAreRecognizedByContent() {
        assertTrue(EcpImage.isImage(Bytes.of(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)))
        assertTrue(EcpImage.isImage(Bytes.of(0xFF, 0xD8, 0xFF, 0xE0)))
        assertTrue(EcpImage.isImage("GIF89a".encodeUtf8()))
        assertTrue(EcpImage.isImage("RIFF\u0000\u0000\u0000\u0000WEBP".encodeUtf8()))
        assertFalse(EcpImage.isImage("<html></html>".encodeUtf8()))
        assertFalse(EcpImage.isImage(Bytes.EMPTY))
    }

    @Test
    fun controlModeAndVersionsAreRead() {
        assertEquals(RokuControlMode.Enabled, RokuControlMode.of("Default"))
        assertEquals(RokuControlMode.Limited, RokuControlMode.of("LIMITED"))
        assertEquals(RokuControlMode.Unknown, RokuControlMode.of("something-new"))
        assertEquals(RokuControlMode.Unknown, RokuControlMode.of(null))
        val info = EcpParser.deviceInfo(deviceInfo("<software-version>16.1.0</software-version>"))
        assertTrue(info.isSoftwareVersionAtLeast(16, 1))
        assertFalse(info.isSoftwareVersionAtLeast(16, 2))
        assertTrue(info.isSoftwareVersionAtLeast(15, 9))
        // Digits of other scripts are no version number (as Swift's `Int(_:)` reads them).
        val arabic = EcpParser.deviceInfo(deviceInfo("<software-version>١٦.1</software-version>"))
        assertFalse(arabic.isSoftwareVersionAtLeast(1, 0))
    }

    @Test
    fun deviceInfoDescriptionHidesIdentifiers() {
        val info = EcpParser.deviceInfo(RokuFixtures.manifest.httpCase("device-info-tv").responseBody())
        val text = info.toString()
        for (secret in listOf("X01900ABC123", "02:1a:2b:3c:4d:5e", "Living Room", "Oturma")) {
            assertFalse(text.contains(secret), secret)
        }
    }
}
