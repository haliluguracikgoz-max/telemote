// Ported from the MockRoku helper of ios/Packages/Protocols/Tests/RokuECPTests/RokuECPIntegrationTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.transport.DatagramSending
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.Fixtures
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient.Version
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.HttpTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.toJavaDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The mock Roku (`tools/mock-tvs/roku`, Node), started by one integration test on ephemeral ports of
 * 127.0.0.1 and stopped by [close]: ECP with its admin API (the `/__mock` paths, test control only, never
 * ECP) and a Wake-on-LAN listener.
 */
internal class MockRoku private constructor(
    private val process: Process,
    val port: Int,
    val wakeOnLanPort: Int,
) : AutoCloseable {
    /** What `GET /__mock/state` reports. */
    data class State(
        val mode: String,
        val power: String,
        val activeApp: String?,
        val volume: Int?,
        val muted: Boolean?,
        val channel: String?,
        val textBuffer: String,
        val heldKeys: List<String>,
    )

    val http: HttpClient = JdkHttpClient()

    fun controller(): RokuEcpController =
        RokuEcpController(TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Mock Roku", host = HOST, port = port), http)

    /** Changes mock settings, for example `mode=limited` or `power=deep`. */
    suspend fun set(query: String) {
        admin(HttpRequest.Method.Post, "/__mock/set?$query")
    }

    suspend fun state(): State {
        val json = Json.parseToJsonElement(admin(HttpRequest.Method.Get, "/__mock/state").decodeUtf8()).jsonObject
        return State(
            mode = json.text("mode") ?: "",
            power = json.text("power") ?: "",
            activeApp = json.text("activeApp"),
            volume = (json["volume"] as? JsonPrimitive)?.intOrNull,
            muted = (json["muted"] as? JsonPrimitive)?.booleanOrNull,
            channel = json.text("channel"),
            textBuffer = json.text("textBuffer") ?: "",
            heldKeys = json["heldKeys"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
        )
    }

    private suspend fun admin(method: HttpRequest.Method, target: String): Bytes {
        val request = HttpRequest(
            method = method,
            url = URI("http://$HOST:$port$target"),
            body = if (method == HttpRequest.Method.Post) Bytes.EMPTY else null,
        )
        val response = http.send(request)
        check(response.status in 200..299) { "mock admin $target answered ${response.status}" }
        return response.body
    }

    override fun close() {
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }

    companion object {
        const val HOST = "127.0.0.1"

        private val ECP_LINE = Regex("""ECP on http://[^/\s]+:(\d+)/""")
        private val WAKE_ON_LAN_LINE = Regex("""Wake-on-LAN: UDP (\d+)""")

        /** Starts a mock with [profile] `tv` or `stick` and waits until it listens. */
        fun start(profile: String = "tv"): MockRoku {
            val server = Fixtures.file("tools/mock-tvs/roku/server.mjs")
            val command = listOf(
                "node", server.path, "--profile", profile, "--port", "0", "--ssdp-port", "off", "--wol-port", "0",
                "--quiet",
            )
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val ports = CompletableFuture<Pair<Int, Int>>()
            // Reads the start-up lines, then drains the output until the mock exits.
            thread(isDaemon = true, name = "roku-mock-output") {
                var foundEcp: Int? = null
                var foundWakeOnLan: Int? = null
                val output = StringBuilder()
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!ports.isDone) {
                            output.appendLine(line)
                        }
                        ECP_LINE.find(line)?.let { foundEcp = it.groupValues[1].toInt() }
                        WAKE_ON_LAN_LINE.find(line)?.let { foundWakeOnLan = it.groupValues[1].toInt() }
                        val ecp = foundEcp
                        val wake = foundWakeOnLan
                        if (ecp != null && wake != null) {
                            ports.complete(ecp to wake)
                        }
                    }
                }
                ports.completeExceptionally(IllegalStateException("the mock Roku exited:\n$output"))
            }
            try {
                val (ecpPort, wakeOnLanPort) = ports.get(30, TimeUnit.SECONDS)
                return MockRoku(process, ecpPort, wakeOnLanPort)
            } catch (error: Exception) {
                process.destroyForcibly()
                throw error
            }
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/**
 * The HTTP transport of the integration tests, on java.net.http (part of the JDK, no dependency): it
 * derives `Host` from the URL, the IP literal, as Roku requires. It stands in for the app's OkHttp
 * client, which :transport does not have yet.
 */
internal class JdkHttpClient : HttpClient {
    private val client = java.net.http.HttpClient.newBuilder()
        .version(Version.HTTP_1_1)
        .connectTimeout(java.time.Duration.ofSeconds(5))
        .build()

    override suspend fun send(request: HttpRequest): HttpResponse {
        val body = request.body?.let { BodyPublishers.ofByteArray(it.toByteArray()) } ?: BodyPublishers.noBody()
        val builder = java.net.http.HttpRequest.newBuilder(request.url)
            .method(request.method.verb, body)
            .timeout(request.timeout.toJavaDuration())
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val response = try {
            client.sendAsync(builder.build(), BodyHandlers.ofByteArray()).await()
        } catch (_: HttpTimeoutException) {
            throw TransportError.TimedOut
        } catch (_: ConnectException) {
            throw TransportError.ConnectionRefused
        } catch (_: IOException) {
            throw TransportError.ConnectionFailed
        }
        val bytes = response.body()
        if (bytes.size > request.maximumResponseBytes) {
            throw TransportError.ResponseTooLarge
        }
        val headers = response.headers().map().entries.associate { (name, values) ->
            name.lowercase() to values.joinToString(", ")
        }
        return HttpResponse(response.statusCode(), headers, Bytes.wrap(bytes))
    }
}

/**
 * Sends every datagram to the mock's Wake-on-LAN listener on 127.0.0.1, whatever port it was meant
 * for: the real ports (9 and 7) need root.
 */
internal class MockWakeOnLanSender(private val wakeOnLanPort: Int) : DatagramSending {
    override suspend fun send(payload: Bytes, host: String, port: Int) {
        withContext(Dispatchers.IO) {
            DatagramSocket().use { socket ->
                val bytes = payload.toByteArray()
                socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), wakeOnLanPort))
            }
        }
    }
}
