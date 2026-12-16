// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPHostileAnswerTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

/**
 * The controller under hostile answers: mutated, cut, random, token-soup and oversized bodies, while
 * connecting and while connected. It never crashes or hangs. A bad device-info fails the connect
 * with [TVError.ProtocolViolation]; bad optional answers are skipped; a bad list or query answer
 * throws without dropping the connection; good answers afterwards work again. Seeded, so a failure
 * repeats exactly.
 */
class RokuEcpHostileAnswerTest {
    @Test
    fun hostileAnswersWhileConnecting() = runTest {
        val tv = fixtureTv()
        val controller = tv.controller()
        val generator = SplitMix64(0x5EED_0009)
        for (round in 0 until 150) {
            val (request, fixture) = CONNECT_ANSWERS[round % CONNECT_ANSWERS.size]
            val kind = round / CONNECT_ANSWERS.size
            val body = hostileBody(bodyOf(fixture), kind, generator)
            tv.respond(request, FixtureTv.Answer.Raw(200, Bytes.wrap(body)))
            connectFailure(controller, request)?.let { fail("round $round: $it for ${sample(body)}") }
            tv.respond(request, FixtureTv.Answer.Fixture(fixture))
            controller.connect(null)
            controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
            yield()
        }
    }

    @Test
    fun hostileListAndQueryAnswersKeepTheConnection() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val generator = SplitMix64(0x5EED_000A)
        for (round in 0 until 150) {
            val (request, fixture) = QUERY_ANSWERS[round % QUERY_ANSWERS.size]
            val kind = round / QUERY_ANSWERS.size
            val body = hostileBody(bodyOf(fixture), kind, generator)
            tv.respond(request, FixtureTv.Answer.Raw(200, Bytes.wrap(body)))
            queryFailure(controller, request)?.let { fail("round $round: $it for ${sample(body)}") }
            assertEquals(
                ConnectionState.Connected,
                controller.state.value.connection,
                "round $round: a bad answer to $request dropped the connection",
            )
            tv.respond(request, FixtureTv.Answer.Fixture(fixture))
            yield()
        }
        controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        assertTrue(controller.apps().isNotEmpty())
    }

    private companion object {
        /** The answers connect reads, and the fixture each one normally comes from. */
        val CONNECT_ANSWERS = listOf(
            "GET /query/device-info" to "device-info-tv",
            "GET /query/apps" to "apps-tv",
            "GET /query/active-app" to "active-app-home",
            "GET /query/tv-channels" to "tv-channels",
            "GET /query/audio-device" to "audio-device",
        )

        /** The answers lists and queries read while connected. */
        val QUERY_ANSWERS = listOf(
            "GET /query/apps" to "apps-tv",
            "GET /query/tv-channels" to "tv-channels",
            "GET /query/active-app" to "active-app-home",
            "GET /query/media-player" to "media-player-close",
            "GET /query/icon/12" to "icon-app",
        )

        fun bodyOf(fixture: String): ByteArray = RokuFixtures.manifest.httpCase(fixture).responseBody().toByteArray()

        fun sample(body: ByteArray): String = Base64.getEncoder().encodeToString(body.copyOf(minOf(body.size, 512)))

        /**
         * By [kind], in turn: a mutation of the normal answer, a cut of it, random bytes, a soup of XML
         * pieces, and the normal answer padded past every size limit. The rounds step through the
         * answers first and the kinds second, so every answer meets every kind.
         */
        fun hostileBody(normal: ByteArray, kind: Int, generator: SplitMix64): ByteArray = when (kind % 5) {
            0 -> EcpFuzzTest.mutate(normal, generator)
            1 -> normal.copyOf(generator.nextInt(0, maxOf(1, normal.size)))
            2 -> ByteArray(generator.nextInt(0, 257)) { generator.nextInt(256).toByte() }
            3 -> {
                val bytes = ArrayList<Byte>()
                repeat(generator.nextInt(1, 49)) {
                    bytes.addAll((generator.pick(EcpFuzzTest.TOKENS) ?: ByteArray(0)).asList())
                }
                bytes.toByteArray()
            }
            else -> normal + ByteArray(EcpXml.MAXIMUM_BYTES) { ' '.code.toByte() }
        }

        /**
         * Null when connect followed the rules: device-info that cannot be read fails it with a
         * protocol violation; any other bad answer is optional and skipped. A mutation may leave an
         * answer readable, so a connect that succeeds is always right, and so is LimitedMode for a
         * device-info that still reads and says control is refused.
         */
        suspend fun connectFailure(controller: RokuEcpController, request: String): String? {
            val error = thrownBy { controller.connect(null) } ?: return null
            val isDeviceInfoFailure = error.isProtocolViolation || error == TVError.LimitedMode
            if (request == "GET /query/device-info" && isDeviceInfoFailure) {
                return null
            }
            return "connect threw $error with a bad answer to $request"
        }

        /** Null when the list or query read the answer or refused it as a protocol violation. */
        suspend fun queryFailure(controller: RokuEcpController, request: String): String? {
            if (request == "GET /query/active-app") {
                // The input list reads active-app alongside: a bad answer there must not fail it.
                thrownBy { controller.inputs() }?.let { return "inputs() threw $it for a bad active-app answer" }
            }
            val error = thrownBy {
                when (request) {
                    "GET /query/apps" -> {
                        controller.apps()
                        controller.inputs()
                    }
                    "GET /query/tv-channels" -> controller.channels()
                    "GET /query/active-app" -> controller.activeApp()
                    "GET /query/media-player" -> controller.mediaPlayer()
                    else -> controller.iconData("12")
                }
            } ?: return null
            return if (error.isProtocolViolation) null else "$request threw $error"
        }
    }
}
