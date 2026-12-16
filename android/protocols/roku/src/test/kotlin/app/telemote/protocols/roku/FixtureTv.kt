// Ported from ios/Packages/Protocols/Tests/RokuECPTests/FixtureTV.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.encodeUtf8
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * A fake Roku for controller tests. It answers each request with the response of a fixture HTTP
 * case, chosen by the device's profile, mode and power state like the mock TV, and logs every
 * request as `METHOD target` (for example `POST /keypress/Home`). Controllers run on [dispatcher],
 * so [Configuration.latency] passes on the test scheduler's virtual time.
 */
internal class FixtureTv(
    configuration: Configuration = Configuration(),
    private val dispatcher: CoroutineDispatcher,
) {
    enum class Profile { Tv, Stick }

    enum class Mode {
        Enabled,

        /** Firmware without `ecp-setting-mode` (Roku OS 14.1.4), control allowed. */
        EnabledWithoutModeField,

        /** "Control by mobile apps" Limited, as observed (only device-info and active-app answer). */
        Limited,

        /** Firmware without `ecp-setting-mode`, Limited. */
        LimitedWithoutModeField,

        /** Every request answers 401. */
        Disabled,

        /** No HTTP answer at all (deep standby, another network). */
        Unreachable,
    }

    sealed interface Answer {
        /** The response of a fixture HTTP case. */
        data class Fixture(val id: String) : Answer

        data class Text(val status: Int, val body: String) : Answer

        data class Raw(val status: Int, val body: Bytes) : Answer

        /** No HTTP answer: the transport fails with this error. */
        data class Failure(val error: TransportError) : Answer
    }

    data class Configuration(
        val profile: Profile = Profile.Tv,
        val mode: Mode = Mode.Enabled,
        val isStandby: Boolean = false,
        /** Answers for exact requests (`POST /launch/99`), before the routing rules. */
        val overrides: Map<String, Answer> = emptyMap(),
        val latency: Duration = Duration.ZERO,
    )

    private val lock = Any()
    private var current = configuration
    private val requestLog = ArrayList<String>()
    private var inFlight = 0
    private var maximumInFlight = 0

    val http = FakeHttpClient { request -> answer(request) }

    fun controller(): RokuEcpController =
        RokuEcpController(TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Roku", host = HOST), http, dispatcher)

    /** A controller that has connected; the log starts empty. */
    suspend fun connectedController(): RokuEcpController {
        val controller = controller()
        controller.connect(null)
        clearLog()
        return controller
    }

    /** Requests since the start or the last [clearLog], in the order they arrived. */
    val log: List<String> get() = synchronized(lock) { requestLog.toList() }

    /** The most requests that were answered at the same time since the last [clearLog]. */
    val maximumConcurrentRequests: Int get() = synchronized(lock) { maximumInFlight }

    fun clearLog() = synchronized(lock) {
        requestLog.clear()
        maximumInFlight = inFlight
    }

    fun setMode(mode: Mode) = synchronized(lock) {
        current = current.copy(mode = mode)
    }

    fun setStandby(isStandby: Boolean) = synchronized(lock) {
        current = current.copy(isStandby = isStandby)
    }

    fun respond(request: String, answer: Answer) = synchronized(lock) {
        current = current.copy(overrides = current.overrides + (request to answer))
    }

    private suspend fun answer(request: HttpRequest): HttpResponse {
        val line = describe(request)
        val configuration = synchronized(lock) {
            requestLog.add(line)
            inFlight += 1
            maximumInFlight = maxOf(maximumInFlight, inFlight)
            current
        }
        try {
            if (configuration.latency > Duration.ZERO) {
                delay(configuration.latency)
            }
            return when (val answer = route(line, configuration) ?: throw TransportError.ConnectionFailed) {
                is Answer.Fixture ->
                    RokuFixtures.manifest.httpCase(answer.id).httpResponse() ?: throw TransportError.ConnectionFailed
                is Answer.Text -> HttpResponse(answer.status, body = answer.body.encodeUtf8())
                is Answer.Raw -> HttpResponse(answer.status, body = answer.body)
                is Answer.Failure -> throw answer.error
            }
        } finally {
            synchronized(lock) { inFlight -= 1 }
        }
    }

    companion object {
        const val HOST = "192.168.1.134"
        const val ORIGIN = "http://192.168.1.134:8060"

        fun describe(request: HttpRequest): String = "${request.method.verb} ${request.url.toString().removePrefix(ORIGIN)}"

        /** The answer for a request, or null for no answer at all. */
        fun route(request: String, configuration: Configuration): Answer? {
            configuration.overrides[request]?.let { return it }
            val isCommand = request.startsWith("POST ")
            return when (configuration.mode) {
                Mode.Unreachable -> null
                Mode.Disabled -> Answer.Fixture(if (isCommand) "keypress-disabled" else "device-info-disabled")
                Mode.Limited, Mode.LimitedWithoutModeField ->
                    Answer.Fixture(limitedCase(request) ?: enabledCase(request, configuration))
                Mode.Enabled, Mode.EnabledWithoutModeField -> Answer.Fixture(enabledCase(request, configuration))
            }
        }

        private val LIMITED_REFUSALS = mapOf(
            "POST /launch/" to "launch-limited-strict",
            "POST /" to "keypress-limited",
            "GET /query/apps" to "apps-limited",
            "GET /query/media-player" to "media-player-limited",
            "GET /query/icon/" to "icon-limited",
            "GET /query/tv-channels" to "tv-channels-limited",
            "GET /query/tv-active-channel" to "tv-active-channel-limited",
            "GET /query/audio-device" to "audio-device-limited",
        )

        /** The refusal for a request Limited does not allow; null for one it allows. */
        private fun limitedCase(request: String): String? =
            LIMITED_REFUSALS.keys.filter { request.startsWith(it) }.maxByOrNull { it.length }?.let { LIMITED_REFUSALS[it] }

        private val PREFIXES = listOf(
            "GET /query/icon/" to "icon-unknown-app",
            "POST /launch/" to "launch-app",
            "POST /keypress/" to "keypress-home",
            "POST /keydown/" to "keypress-home",
            "POST /keyup/" to "keypress-home",
        )

        private fun enabledCase(request: String, configuration: Configuration): String {
            if (request == "GET /query/device-info") {
                return deviceInfoCase(configuration)
            }
            val isTv = configuration.profile == Profile.Tv
            val exact = mapOf(
                "GET /query/apps" to if (isTv) "apps-tv" else "apps-stick",
                "GET /query/active-app" to if (configuration.mode == Mode.Limited) "active-app-limited" else "active-app-home",
                "GET /query/media-player" to "media-player-close",
                "GET /query/icon/12" to "icon-app",
                "GET /query/tv-channels" to if (isTv) "tv-channels" else "tv-channels-stick",
                "GET /query/tv-active-channel" to "tv-active-channel-tuner",
                "GET /query/audio-device" to if (isTv) "audio-device" else "audio-device-older-firmware",
                "GET /" to "root-description",
            )
            exact[request]?.let { return it }
            return PREFIXES.firstOrNull { request.startsWith(it.first) }?.second ?: "unknown-endpoint"
        }

        private fun deviceInfoCase(configuration: Configuration): String {
            if (configuration.profile != Profile.Tv) {
                return "device-info-stick"
            }
            return when (configuration.mode) {
                Mode.Limited -> "device-info-tv-limited"
                Mode.EnabledWithoutModeField, Mode.LimitedWithoutModeField -> "device-info-tv-no-ecp-setting-mode"
                else -> if (configuration.isStandby) "device-info-tv-standby" else "device-info-tv"
            }
        }
    }
}

/** A [FixtureTv] whose controllers run on this test's scheduler. */
internal fun TestScope.fixtureTv(configuration: FixtureTv.Configuration = FixtureTv.Configuration()): FixtureTv =
    FixtureTv(configuration, StandardTestDispatcher(testScheduler))

/** What [block] threw, or null when it returned. */
internal suspend fun thrownBy(block: suspend () -> Unit): Throwable? =
    try {
        block()
        null
    } catch (error: Throwable) {
        error
    }

/** Checks that [block] throws [expected]. */
internal suspend fun assertThrowsError(expected: Throwable, message: String? = null, block: suspend () -> Unit) {
    assertEquals(expected, thrownBy(block), message)
}
