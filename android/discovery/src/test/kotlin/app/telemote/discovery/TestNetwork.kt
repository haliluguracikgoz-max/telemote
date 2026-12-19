// Ported from the fakes in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift and the
// BrandAnswers of BrandProberTests.swift.
package app.telemote.discovery

import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.Fixtures
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/**
 * The fakes behind discovery. Everything fails or stays silent unless a test says otherwise; the
 * local network permission is granted and multicast is off (the platform has none).
 */
class TestNetwork {
    var http = FakeHttpClient { throw TransportError.ConnectionFailed }
    var webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionFailed)
    var streams = FakeStreamConnector(failingWith = TransportError.ConnectionFailed)
    var mdns: MdnsBrowsing = FakeMdnsBrowser()
    var interfaces = TestInterfaces()
    var channel = FakeDatagramChannel()

    /** Opens the SSDP channel of each network: [channel], unless a test needs one each. */
    var makeDatagramChannel: () -> DatagramChannel = { channel }

    /** Heard only with a [makeMulticastLock]. */
    var announcements = FakeAnnouncements()
    var makeMulticastLock: (() -> MulticastLockHolding)? = null
    var permission: LocalNetworkPermission = LocalNetworkPermission.ALWAYS_GRANTED

    internal fun prober(ports: ProbePorts = ProbePorts.STANDARD): BrandProber =
        BrandProber(http, webSockets, streams, ports = ports)

    fun dependencies(dispatcher: CoroutineDispatcher, timeSource: TimeSource.WithComparableMarks): LocalNetworkDiscovery.Dependencies =
        LocalNetworkDiscovery.Dependencies(
            http = http,
            webSockets = webSockets,
            streams = streams,
            mdns = mdns,
            interfaces = interfaces,
            makeDatagramChannel = makeDatagramChannel,
            makeAnnouncementChannel = announcements::open,
            makeMulticastLock = makeMulticastLock,
            permission = permission,
            dispatcher = dispatcher,
            timeSource = timeSource,
            wallClock = { LAST_SEEN },
        )

    /** The service on the test's virtual time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun service(
        test: TestScope,
        configuration: LocalNetworkDiscovery.Configuration = TestConfiguration.FAST,
        timeSource: TimeSource.WithComparableMarks = test.testScheduler.timeSource,
    ): LocalNetworkDiscovery =
        LocalNetworkDiscovery(dependencies(StandardTestDispatcher(test.testScheduler), timeSource), configuration)

    companion object {
        /** The wall clock of every test scan, in milliseconds since the Unix epoch. */
        const val LAST_SEEN = 1_800_000_000_000L
    }
}

/** A TV that accepts TCP connections on [port] while [isOn] holds; no other connection gets an answer. */
fun tvStreams(host: String, port: Int, isOn: () -> Boolean = { true }): FakeStreamConnector = FakeStreamConnector { request ->
    if (request.host != host || request.port != port || !isOn()) throw TransportError.ConnectionFailed
    FakeStreamConnection()
}

/** Answers the fixture's device-info for one Roku address; every other request fails. */
fun rokuHttp(host: String, bodyFile: String = "bodies/device-info-tv.xml"): FakeHttpClient {
    val body = Fixtures.bytes(FixtureFiles.rokuBody(bodyFile))
    val headers = mapOf("server" to "Roku/16.1.0 UPnP/1.0 Roku/16.1.0", "content-type" to "text/xml; charset=\"utf-8\"")
    return FakeHttpClient { request ->
        if (request.url.host != host || request.url.port != BrandProber.ROKU_PORT || request.url.path != "/query/device-info") {
            throw TransportError.ConnectionFailed
        }
        HttpResponse(status = 200, headers = headers, body = body)
    }
}

/** The fixture answers each brand endpoint gives. */
object BrandAnswers {
    fun samsungJson(name: String = "2020"): ByteArray {
        val fixture = Fixtures.json(FixtureFiles.samsungDeviceInfo(name))
        return required(fixture["exchanges"]?.get(0)?.get("response")?.get("json"), "json of $name").jsonText.toByteArray()
    }

    /** The TV's message in step [index] of an LG handshake case, as text. */
    fun lgMessage(name: String, index: Int = 1): String {
        val cases = required(Fixtures.json(FixtureFiles.LG_HANDSHAKE)["cases"])
        return required(cases.element("name", name)?.get("steps")?.get(index)?.get("json"), name).jsonText
    }

    /** An LG TV: answers `hello`, and `getSystemInfo` unless [answersSystemInfo] is false. */
    fun lgConnection(answersSystemInfo: Boolean = true): FakeWebSocketConnection {
        val hello = lgMessage("hello.webos26")
        val systemInfo = lgMessage("getSystemInfo.before-register").replace("get_sys_info", LgHandshake.SYSTEM_INFO_ID)
        return FakeWebSocketConnection { message ->
            when ((message as? WebSocketMessage.Text)?.text) {
                LgHandshake.HELLO -> listOf(
                    WebSocketMessage.Text("""{"type":"registered","id":"other"}"""),
                    WebSocketMessage.Text(hello),
                )
                LgHandshake.SYSTEM_INFO_REQUEST -> if (answersSystemInfo) listOf(WebSocketMessage.Text(systemInfo)) else emptyList()
                else -> emptyList()
            }
        }
    }
}
