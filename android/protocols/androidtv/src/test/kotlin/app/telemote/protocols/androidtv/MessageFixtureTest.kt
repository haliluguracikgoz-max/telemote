package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class MessageFixtureTest {
    @Serializable
    private data class KeyFile(val count: Int, val keys: List<KeyFixture>)

    @Serializable
    private data class KeyFixture(
        val key: String,
        val code: Int,
        @SerialName("short_frame_hex") val shortFrameHex: String,
        @SerialName("start_long_frame_hex") val startLongFrameHex: String,
        @SerialName("end_long_frame_hex") val endLongFrameHex: String,
    )

    @Serializable
    private data class CaptureFile(val captures: List<Capture>)

    @Serializable
    private data class Capture(
        val id: String,
        val port: Int,
        @SerialName("payload_hex") val payloadHex: String,
        val roundtrip: Boolean,
    )

    @Test
    fun everyControlMessageDecodesAndRoundTrips() {
        val messages = AndroidTvFixtures.controlFile().messages
        assertTrue(messages.size >= 30)
        for (fixture in messages) {
            val message = RemoteMessage.decode(fixture.payload)
            if (fixture.roundtrip) assertEquals(fixture.payloadHex, message.serialized().toHex(), fixture.id)
            assertEquals(fixture.frameHex, Framing.frame(fixture.payload).hex(), fixture.id)
        }
    }

    @Test
    fun everyPairingMessageDecodesAndRoundTrips() {
        for (fixture in AndroidTvFixtures.pairingMessages()) {
            val message = PoloOuterMessage.decode(fixture.payload)
            assertEquals(2u, message.protocolVersion, fixture.id)
            if (fixture.roundtrip) assertEquals(fixture.payloadHex, message.serialized().toHex(), fixture.id)
            assertEquals(fixture.frameHex, Framing.frame(fixture.payload).hex(), fixture.id)
        }
    }

    @Test
    fun realDeviceCapturesDecode() {
        val file = AndroidTvFixtures.decode<CaptureFile>("real-device-captures.json")
        assertTrue(file.captures.isNotEmpty())
        for (capture in file.captures) {
            val payload = hexBytes(capture.payloadHex)
            val encoded = if (capture.port == 6_467) {
                PoloOuterMessage.decode(payload).serialized()
            } else {
                RemoteMessage.decode(payload).serialized()
            }
            if (capture.roundtrip) assertEquals(capture.payloadHex, encoded.toHex(), capture.id)
        }
    }

    @Test
    fun decodedFieldsMatchTheFixtures() {
        val configure = RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_configure").payload)
        assertEquals(639, configure.configure?.code1)
        assertEquals("Telemote Mock TV", configure.configure?.deviceInfo?.model)
        val volume = RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_volume").payload)
        assertEquals(100u, volume.setVolumeLevel?.volumeMax)
        assertEquals(10u, volume.setVolumeLevel?.volumeLevel)
        val error = RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_remote_error").payload)
        assertEquals(true, error.error?.value)
        assertEquals(RemoteKeyInject(keyCode = 19, direction = 3), error.error?.message?.keyInject)
        val field = RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_ime_key_inject_text_field").payload)
        assertEquals(5, field.imeKeyInject?.appInfo?.counter)
        assertEquals(68, field.imeKeyInject?.textFieldStatus?.counterField)
        val status = PoloOuterMessage.decode(AndroidTvFixtures.pairingMessage("tv2c_status_bad_secret").payload)
        assertEquals(PoloStatus.BadSecret, status.status)
    }

    @Test
    fun clientPairingMessagesMatchTheFixtures() {
        val alpha = Bytes.wrap(hexBytes(AndroidTvFixtures.vector("telemote_client__shield_style_tv").secretHex))
        val expected = mapOf(
            "c2tv_pairing_request" to PairingHandshake.request("Telemote"),
            "c2tv_options" to PoloOuterMessage.options(),
            "c2tv_configuration" to PoloOuterMessage.configuration(),
            "c2tv_secret" to PoloOuterMessage.secret(alpha),
        )
        for ((id, message) in expected) {
            assertEquals(AndroidTvFixtures.pairingMessage(id).payloadHex, message.serialized().toHex(), id)
        }
    }

    @Test
    fun clientControlMessagesMatchTheFixtures() {
        val expected = mapOf(
            "c2tv_key_dpad_up_short" to CommandEncoder.keyInject(19, RemoteDirection.Short),
            "c2tv_key_dpad_center_start_long" to CommandEncoder.keyInject(23, RemoteDirection.StartLong),
            "c2tv_key_dpad_center_end_long" to CommandEncoder.keyInject(23, RemoteDirection.EndLong),
            "c2tv_key_power_short" to CommandEncoder.keyInject(AndroidKeyCode.POWER, RemoteDirection.Short),
            "c2tv_app_link_https" to CommandEncoder.appLink(
                id = "com.google.android.youtube.tv",
                deepLink = "https://www.youtube.com/results?search_query=telemote",
            ),
            "c2tv_app_link_market" to CommandEncoder.appLink(id = "com.google.android.youtube.tv", deepLink = null),
            "c2tv_ping_response_negative" to RemoteMessage(pingResponse = RemotePingResponse(val1 = -1)),
        )
        for ((id, message) in expected) {
            assertEquals(AndroidTvFixtures.controlMessage(id).payloadHex, message.serialized().toHex(), id)
        }
    }

    @Test
    fun keyTableMatchesTheFixture() {
        val file = AndroidTvFixtures.decode<KeyFile>("control/keys.json")
        assertEquals(68, file.count)
        assertEquals(68, file.keys.size)
        for (key in file.keys) {
            val short = Framing.frame(CommandEncoder.keyInject(key.code, RemoteDirection.Short).serialized())
            val start = Framing.frame(CommandEncoder.keyInject(key.code, RemoteDirection.StartLong).serialized())
            val end = Framing.frame(CommandEncoder.keyInject(key.code, RemoteDirection.EndLong).serialized())
            assertEquals(key.shortFrameHex, short.hex(), key.key)
            assertEquals(key.startLongFrameHex, start.hex(), key.key)
            assertEquals(key.endLongFrameHex, end.hex(), key.key)
        }
        val tvKeys = file.keys.map { it.code }.toSet()
        for (remoteKey in AndroidKeyCode.supportedKeys) {
            val code = assertNotNull(AndroidKeyCode.code(remoteKey))
            assertTrue(code in tvKeys, "$remoteKey maps to a code outside TvKeys.h")
        }
        assertTrue(AndroidKeyCode.ENTER in tvKeys)
        assertTrue(AndroidKeyCode.DELETE in tvKeys)
        assertEquals(46, AndroidKeyCode.supportedKeys.size)
    }

    @Test
    fun aRealSizeVoiceChunkHasTheFixtureFrame() {
        val samples = Bytes.wrap(ByteArray(20_480))
        val message = RemoteMessage(voicePayload = RemoteVoicePayload(sessionId = 1, samples = samples))
        val frame = Framing.frame(message.serialized())
        assertEquals(20_494, frame.size)
        assertEquals("8ba001fa0186a00108011280a0010000", frame.copyOfRange(0, 16).hex())
        val digest = MessageDigest.getInstance("SHA-256").digest(frame.toByteArray()).toHex()
        assertTrue(digest.startsWith("b6b58cb47b3c1b3af31294e40191c00d"))
    }
}
