// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungSourceKeyTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.DeviceCredentials
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.samsung.SamsungTestTv.Companion.PAIRED_CREDENTIALS
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2016
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2017
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2020
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_FRAME_2022
import app.telemote.protocols.support.JsonValue
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * A supported model year as the tests connect to it: its info fixture, what pairing stored, the
 * session fixture whose handshake the TV answers with, and the port it is reached on.
 */
data class SamsungModelYear(
    val info: String,
    val credentials: DeviceCredentials,
    val handshake: String,
    val port: Int,
) {
    override fun toString(): String = info
}

/**
 * The Source key (#27, docs/protocols/samsung.md §4.6): [RemoteKey.Input] sends `KEY_SOURCE` alone
 * on every supported model year, and there is no input list, because no local API offers one.
 */
class SamsungSourceKeyTest {
    @ParameterizedTest
    @MethodSource("years")
    fun theSourceKeyGoesOutOnEverySupportedYear(year: SamsungModelYear) = samsungTest(year.info, year.credentials) { tv ->
        val socket = tv.connectPaired(year.handshake)
        val state = tv.controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertEquals(listOf(year.port), tv.connector.requests.map { it.url.port })
        assertTrue(RemoteKey.Input in state.supportedKeys)
        assertFalse(Capability.InputList in state.capabilities)
        tv.controller.perform(Command.Key(RemoteKey.Input, KeyAction.Tap))
        // After the app list request that every connection starts with: one KEY_SOURCE click and
        // nothing else, no arrows or Enter to pick an input.
        assertEquals(sourceFrames(), commandFrames(socket))
    }

    @Test
    fun aHeldSourceKeyIsPressedAndReleased() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        tv.controller.perform(Command.Key(RemoteKey.Input, KeyAction.Down))
        tv.controller.perform(Command.Key(RemoteKey.Input, KeyAction.Up))
        val expected = listOf(
            SamsungMessages.key("KEY_SOURCE", SamsungKeyCommand.Press),
            SamsungMessages.key("KEY_SOURCE", SamsungKeyCommand.Release),
        )
        assertEquals(expected, socket.sentText.drop(1))
    }

    @Test
    fun thereIsNoInputListToReadOrSwitch() = samsungTest(INFO_2020, PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.SwitchInput("HDMI1")) }
        assertThrowsTv(TVError.Unsupported) { tv.controller.inputs() }
        // Nothing went to the TV for either: only the app list request of the connection.
        assertEquals(1, socket.sentText.size)
    }

    companion object {
        /** 2016 sets are paired by name on port 8001; later sets keep a token for port 8002 (§4.1). */
        val YEARS: List<SamsungModelYear> = listOf(
            SamsungModelYear(
                INFO_2016,
                DeviceCredentials(extras = mapOf("paired" to "1")),
                "ws-key-source",
                SamsungMessages.PLAIN_PORT,
            ),
            SamsungModelYear(INFO_2017, PAIRED_CREDENTIALS, "ws-connect-token-reuse", SamsungMessages.SECURE_PORT),
            SamsungModelYear(INFO_2020, PAIRED_CREDENTIALS, "ws-connect-token-reuse", SamsungMessages.SECURE_PORT),
            SamsungModelYear(INFO_FRAME_2022, PAIRED_CREDENTIALS, "ws-connect-pre-events", SamsungMessages.SECURE_PORT),
        )

        @JvmStatic
        fun years(): List<SamsungModelYear> = YEARS

        /** What the app sends for the Source key (`ws-key-source.json`). */
        fun sourceFrames(): List<JsonValue?> = appFrames("ws-key-source")
    }
}
