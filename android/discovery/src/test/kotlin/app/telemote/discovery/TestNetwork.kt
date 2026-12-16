// Ported from the fakes in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift and the
// BrandAnswers of BrandProberTests.swift.
package app.telemote.discovery

import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.Fixtures

/** The transport fakes behind discovery. Everything fails unless a test says otherwise. */
class TestNetwork {
    var http = FakeHttpClient { throw TransportError.ConnectionFailed }
    var webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionFailed)
    var streams = FakeStreamConnector(failingWith = TransportError.ConnectionFailed)

    internal fun prober(ports: ProbePorts = ProbePorts.STANDARD): BrandProber = BrandProber(http, webSockets, streams, ports)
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
