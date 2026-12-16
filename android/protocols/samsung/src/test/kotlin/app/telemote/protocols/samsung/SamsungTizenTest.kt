// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungTizenTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.ConnectionState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.encodeUtf8
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.WakeOnLan
import app.telemote.transport.testing.Fixtures
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class SamsungTizenTest {
    @Nested
    inner class DeviceInfo {
        @ParameterizedTest
        @ValueSource(strings = [INFO_2015, INFO_2016, INFO_2017, INFO_2020, INFO_2020_STANDBY, INFO_FRAME_2022])
        fun decodesTheFixture(name: String) {
            val expect = assertNotNull(SamsungFixtures.load(name)["expect"])
            val info = SamsungDeviceInfo.parse(SamsungFixtures.infoBody(name))
            val isSupport: JsonValue = info.isSupport?.let(JsonValue::Obj) ?: JsonValue.Null
            assertEquals(expect["supported"]?.boolValue, info.isSupported)
            assertEquals(expect["unsupportedReason"]?.stringValue, info.unsupportedReason?.wireName)
            assertEquals(expect["modelYear"]?.intValue, info.modelYear)
            assertEquals(expect["tokenAuth"]?.boolValue, info.supportsTokenAuth)
            assertEquals(expect["powerState"]?.stringValue, info.powerState?.wireName)
            assertEquals(expect["frameTV"]?.boolValue, info.isFrameTv)
            assertEquals(expect["touchPad"]?.boolValue, info.supportsTouchPad)
            assertEquals(expect["wolMac"]?.stringValue, info.wakeOnLanAddress?.toString()?.lowercase())
            assertEquals(expect["isSupport"], isSupport)
            assertEquals(expect["displayName"]?.stringValue, info.name)
            assertEquals(expect["deviceId"]?.stringValue, info.deviceId)
        }

        @ParameterizedTest
        @ValueSource(strings = [INFO_2015, INFO_2016, INFO_2017, INFO_2020, INFO_2020_STANDBY, INFO_FRAME_2022])
        fun picksTheRemoteChannel(name: String) {
            val remote = SamsungFixtures.load(name)["expect"]?.get("remote")
            val info = SamsungDeviceInfo.parse(SamsungFixtures.infoBody(name))
            val channel = SamsungChannel.of(info)
            when (remote?.get("scheme")?.stringValue ?: "") {
                "wss" -> {
                    // 8002 only, never 8001 as well: 8001 takes no token, so it cannot keep a pairing (#21).
                    assertEquals(SamsungChannel.Secure, channel)
                    assertEquals(SamsungMessages.SECURE_PORT, remote?.get("port")?.intValue)
                }
                "ws" -> {
                    assertEquals(SamsungChannel.Plain, channel)
                    assertEquals(SamsungMessages.PLAIN_PORT, remote?.get("port")?.intValue)
                }
                else -> assertNull(channel)
            }
        }

        @Test
        fun rejectsOtherDevices() {
            val body = """{"device":{"type":"Roku Streaming Player"},"type":"Roku"}""".encodeUtf8()
            val error = assertFailsWith<TVError> { SamsungDeviceInfo.parse(body) }
            assertEquals(TVError.ProtocolViolation("Not a Samsung TV"), error)
        }

        @Test
        fun rejectsOversizedAndMalformedBodies() {
            val oversized = Bytes.wrap(ByteArray(SamsungDeviceInfo.MAXIMUM_BODY_BYTES + 1) { ' '.code.toByte() })
            val bodies = listOf(oversized, "not json".encodeUtf8(), "[]".encodeUtf8(), """{"device":1}""".encodeUtf8(), Bytes.EMPTY)
            for (body in bodies) {
                assertFailsWith<TVError> { SamsungDeviceInfo.parse(body) }
            }
        }

        @Test
        fun readsTheModelYearAndTheEncryptedSeries() {
            assertEquals(2016, SamsungDeviceInfo.modelYear("16_JAZZL_UHD_BASIC"))
            assertEquals(2020, SamsungDeviceInfo.modelYear("20_MUSEL_UHD"))
            assertNull(SamsungDeviceInfo.modelYear("X0_BAD"))
            assertNull(SamsungDeviceInfo.modelYear("2020"))
            assertNull(SamsungDeviceInfo.modelYear(null))
            assertTrue(SamsungDeviceInfo.needsEncryptedPairing("UE48JU6400"))
            assertTrue(SamsungDeviceInfo.needsEncryptedPairing("UE40H6200"))
            assertFalse(SamsungDeviceInfo.needsEncryptedPairing("QE55Q80TATXXU"))
            assertFalse(SamsungDeviceInfo.needsEncryptedPairing("UE4"))
            assertFalse(SamsungDeviceInfo.needsEncryptedPairing(null))
        }

        @Test
        fun namesAndIdsFromTheTvAreSafeToStore() {
            val disguised = "  [TV] Living\nroom‮  "
            assertEquals("[TV] Living room", SamsungText.displayText(disguised, 100))
            assertNull(SamsungText.displayText("\u0007‏", 100))
            assertEquals(40, SamsungText.displayText("a".repeat(300), 40)?.let(SamsungText::characterCount))
            assertNull(SamsungText.displayText(null, 40))
            val uuid = "3f688ac0-3687-4145-b4ff-da4c40c6eb6d"
            assertEquals(uuid, SamsungDeviceInfo.uuid("uuid:" + uuid.uppercase()))
            assertEquals(uuid, SamsungDeviceInfo.uuid(uuid))
            assertNull(SamsungDeviceInfo.uuid("uuid:not a uuid"))
            assertNull(SamsungDeviceInfo.uuid(null))
        }
    }

    @Nested
    inner class Keys {
        /** `keys.json` names that differ from the `RemoteKey` serial names. */
        private val aliases = mapOf("ok" to RemoteKey.Select, "source" to RemoteKey.Input)

        @Test
        fun mapsExactlyTheVerifiedFixtureKeys() {
            val verified = HashMap<RemoteKey, String>()
            for (entry in SamsungFixtures.load("keys")["canonical"]?.arrayValue.orEmpty()) {
                if (entry["evidence"]?.stringValue != "V2") continue
                val name = entry["remoteKey"]?.stringValue ?: continue
                val key = aliases[name] ?: SamsungFixtures.remoteKey(name) ?: continue
                val code = entry["key"]?.stringValue ?: continue
                verified[key] = code
            }
            assertTrue(verified.size > 20)
            for (key in RemoteKey.entries) {
                assertEquals(verified[key], SamsungKeys.code(key), "$key")
            }
            assertEquals(verified.keys, SamsungKeys.SUPPORTED)
        }
    }

    @Nested
    inner class Messages {
        @ParameterizedTest
        @MethodSource("app.telemote.protocols.samsung.SamsungTizenTest#sessionFixtures")
        fun appFramesMatchTheEncoders(name: String) {
            for (text in SamsungFixtures.frames(SamsungFixtures.load(name), "app")) {
                val frame = assertNotNull(SamsungFixtures.json(text))
                val encoded = encodeLike(frame) ?: continue
                assertEquals(frame, SamsungFixtures.json(encoded), "$name: $text")
            }
        }

        @ParameterizedTest
        @MethodSource("app.telemote.protocols.samsung.SamsungTizenTest#sessionFixtures")
        fun channelUrlsMatchTheFixtures(name: String) {
            val connection = assertNotNull(SamsungFixtures.load(name)["connection"])
            val query = HashMap<String, String>()
            for (pair in connection["query"]?.arrayValue.orEmpty()) {
                val key = pair[0]?.stringValue ?: continue
                val value = pair[1]?.stringValue ?: continue
                query[key] = value
            }
            val clientName = assertNotNull(SamsungEvent.decodeBase64Utf8(query["name"]))
            val url = SamsungMessages.channelUrl(
                host = SamsungTestTv.HOST,
                secure = connection["scheme"]?.stringValue == "wss",
                clientName = clientName,
                token = query["token"],
            )
            val expected = connection["url"]?.stringValue?.replace("{host}", SamsungTestTv.HOST)
            assertEquals(expected, url?.toString())
        }

        @Test
        fun theTokenGoesOnlyToTheSecurePort() {
            val plain = SamsungMessages.channelUrl(host = "10.0.0.2", secure = false, clientName = "Telemote", token = "1")
            val expected = "ws://10.0.0.2:8001/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU%3D"
            assertEquals(expected, plain?.toString())
            assertNull(SamsungMessages.channelUrl(host = "evil.com/x", secure = true, clientName = "a", token = null))
            assertEquals("a%2Bb%2Fc%3Dd%26e%20f~", SamsungMessages.percentEncoded("a+b/c=d&e f~"))
            assertEquals("http://10.0.0.2:8001/api/v2/", SamsungMessages.deviceInfoUrl("10.0.0.2")?.toString())
        }

        @Test
        fun textEncodingMatchesTheFixture() {
            val cases = SamsungFixtures.load("ws-text-input")["encodingCases"]?.arrayValue.orEmpty()
            assertTrue(cases.isNotEmpty())
            for (entry in cases) {
                val text = assertNotNull(entry["text"]?.stringValue)
                val base64 = assertNotNull(entry["base64"]?.stringValue)
                assertEquals(base64, SamsungMessages.base64(text))
                assertEquals(text, SamsungEvent.decodeBase64Utf8(base64))
            }
        }

        /**
         * What the adapter's encoder makes for the message [frame] describes; null for messages the
         * adapter never sends (icons, unknown methods).
         */
        private fun encodeLike(frame: JsonValue): String? {
            val params = frame["params"]
            val method = frame["method"]?.stringValue ?: ""
            val kind = params?.get("TypeOfRemote")?.stringValue ?: params?.get("event")?.stringValue ?: ""
            return when (method to kind) {
                "ms.remote.control" to "SendRemoteKey" -> {
                    val command = assertNotNull(SamsungKeyCommand.entries.firstOrNull { it.wireName == params?.get("Cmd")?.stringValue })
                    SamsungMessages.key(params?.get("DataOfCmd")?.stringValue ?: "", command)
                }
                "ms.remote.control" to "SendInputString" ->
                    SamsungMessages.inputString(assertNotNull(SamsungEvent.decodeBase64Utf8(params?.get("Cmd")?.stringValue)))
                "ms.remote.control" to "SendInputEnd" -> SamsungMessages.inputEnd()
                "ms.remote.control" to "ProcessMouseDevice" -> {
                    if (params?.get("Cmd")?.stringValue != "Move") return SamsungMessages.pointerClick()
                    val position = params["Position"]
                    SamsungMessages.pointerMove(position?.get("x")?.intValue ?: 0, position?.get("y")?.intValue ?: 0)
                }
                "ms.channel.emit" to "custom.remote.textReceived" -> SamsungMessages.textReceived()
                "ms.channel.emit" to SamsungEvent.INSTALLED_APPS_EVENT -> SamsungMessages.installedAppsRequest()
                "ms.channel.emit" to SamsungEvent.LAUNCH_EVENT -> {
                    val data = params?.get("data")
                    val type = assertNotNull(SamsungLaunchType.entries.firstOrNull { it.wireName == data?.get("action_type")?.stringValue })
                    SamsungMessages.launch(
                        appId = data?.get("appId")?.stringValue ?: "",
                        type = type,
                        metaTag = data?.get("metaTag")?.stringValue ?: "",
                    )
                }
                else -> null
            }
        }
    }

    @Nested
    inner class WakeOnLanPackets {
        @Test
        fun parsesMacsAndBuildsTheFixturePackets() {
            val fixture = SamsungFixtures.load("wol-magic-packet")
            val cases = fixture["cases"]?.arrayValue.orEmpty()
            assertTrue(cases.size > 5)
            for (entry in cases) {
                val id = entry["id"]?.stringValue ?: ""
                val mac = SamsungWakeOnLan.parseMac(entry["mac"]?.stringValue ?: "")
                assertEquals(entry["canonical"]?.stringValue, mac?.toString()?.lowercase(), id)
                val packetHex = entry["packetHex"]?.stringValue
                if (mac != null && packetHex != null) {
                    assertEquals(Fixtures.hexBytes(packetHex), WakeOnLan.magicPacket(mac), id)
                }
            }
            assertEquals(SamsungWakeOnLan.REPEAT_COUNT, fixture["send"]?.get("repeat")?.intValue)
            assertEquals(100, fixture["send"]?.get("intervalMs")?.intValue)
            assertEquals(100.milliseconds, SamsungWakeOnLan.INTERVAL)
        }

        @Test
        fun toleratesSurroundingWhitespaceOnly() {
            assertEquals("02:00:00:12:34:56", SamsungWakeOnLan.parseMac("  02:00:00:12:34:56\n")?.toString())
            assertNull(SamsungWakeOnLan.parseMac("02:00:00:12:34:5"))
            assertNull(SamsungWakeOnLan.parseMac("02.00.00.12.34.56"))
            assertNull(SamsungWakeOnLan.parseMac("0200001234567"))
        }
    }

    @Nested
    inner class PairingRules {
        @Test
        fun tokenActions() {
            assertEquals(SamsungTokenAction.None, SamsungTokenAction.of(received = null, stored = null))
            assertEquals(SamsungTokenAction.Keep, SamsungTokenAction.of(received = null, stored = "1"))
            assertEquals(SamsungTokenAction.Store("1"), SamsungTokenAction.of(received = "1", stored = null))
            assertEquals(SamsungTokenAction.Keep, SamsungTokenAction.of(received = "1", stored = "1"))
            assertEquals(SamsungTokenAction.Replace("2"), SamsungTokenAction.of(received = "2", stored = "1"))
            assertEquals("2", SamsungTokenAction.Replace("2").apply("1"))
            assertEquals("1", SamsungTokenAction.Keep.apply("1"))
            assertNull(SamsungTokenAction.None.apply(null))
        }

        @Test
        fun pairingResultsOfAFirstPairing() {
            assertEquals("1", SamsungHandshake.token(SamsungHandshake.Outcome.Connected("1"), paired = false, promptShown = true))
            assertThrowsTv(TVError.PairingRejected) {
                SamsungHandshake.token(SamsungHandshake.Outcome.Denied, paired = false, promptShown = true)
            }
            for (promptShown in listOf(false, true)) {
                assertThrowsTv(TVError.PairingTimedOut) {
                    SamsungHandshake.token(SamsungHandshake.Outcome.TimedOut, paired = false, promptShown = promptShown)
                }
            }
            assertThrowsTv(TVError.ProtocolViolation("No pairing result")) {
                SamsungHandshake.token(SamsungHandshake.Outcome.GaveUp, paired = false, promptShown = false)
            }
            assertEquals(TVError.PairingRejected, SamsungHandshake.closedBeforeResult(paired = false))
            assertEquals(TVError.PairingTimedOut, SamsungHandshake.expired(paired = false))
        }

        /** Only a refusal or an unanswered prompt ends the pairing of a TV we paired with (#21). */
        @Test
        fun pairingResultsOfAPairedTv() {
            assertNull(SamsungHandshake.token(SamsungHandshake.Outcome.Connected(null), paired = true, promptShown = true))
            assertThrowsTv(TVError.Unauthorized) {
                SamsungHandshake.token(SamsungHandshake.Outcome.Denied, paired = true, promptShown = false)
            }
            assertThrowsTv(TVError.TimedOut) {
                SamsungHandshake.token(SamsungHandshake.Outcome.TimedOut, paired = true, promptShown = false)
            }
            assertThrowsTv(TVError.PairingTimedOut) {
                SamsungHandshake.token(SamsungHandshake.Outcome.TimedOut, paired = true, promptShown = true)
            }
            assertEquals(TVError.ProtocolViolation("Closed before the pairing result"), SamsungHandshake.closedBeforeResult(paired = true))
            // Silence until our own limit: the TV ends a real prompt itself, so this one is asleep.
            assertEquals(TVError.TimedOut, SamsungHandshake.expired(paired = true))
        }

        @Test
        fun failedConnectionsMapToStates() {
            assertEquals(ConnectionState.Disconnected, SamsungTizenController.connectionState(TVError.Cancelled))
            assertEquals(ConnectionState.Asleep, SamsungTizenController.connectionState(TVError.TimedOut))
            assertEquals(ConnectionState.Asleep, SamsungTizenController.connectionState(TVError.Unreachable))
            assertEquals(
                ConnectionState.Failed(TVError.PairingRejected),
                SamsungTizenController.connectionState(TVError.PairingRejected),
            )
        }

        @Test
        fun pointerDeltasAreWholeClampedPixels() {
            assertEquals(2, pointerDelta(2.4))
            assertEquals(-3, pointerDelta(-2.6))
            assertEquals(10_000, pointerDelta(1e9))
            assertNull(pointerDelta(Double.NEGATIVE_INFINITY))
            assertNull(pointerDelta(Double.NaN))
        }
    }

    companion object {
        const val INFO_2015 = "rest-device-info-2015-unsupported"
        const val INFO_2016 = "rest-device-info-2016"
        const val INFO_2017 = "rest-device-info-2017"
        const val INFO_2020 = "rest-device-info-2020"
        const val INFO_2020_STANDBY = "rest-device-info-2020-standby"
        const val INFO_FRAME_2022 = "rest-device-info-frame-2022"

        @JvmStatic
        fun sessionFixtures(): List<String> = SAMSUNG_SESSION_FIXTURES
    }
}

/** Runs [block] and checks that it throws exactly [expected]. */
inline fun assertThrowsTv(expected: TVError, block: () -> Unit) {
    val error = assertFailsWith<TVError> { block() }
    assertEquals(expected, error)
}
