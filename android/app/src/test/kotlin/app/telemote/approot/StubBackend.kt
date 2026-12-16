package app.telemote.approot

import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.TokenStore
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/**
 * A local backend for the app's tests (the iOS `StubBackend`'s role): `GET /v1/config` with an
 * ETag, answering `304` to a request that sends the current one back. Anything else is a `404`.
 */
internal class StubBackend(initialConfig: String = config()) : AutoCloseable {
    private val server = MockWebServer()
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()
    private var isClosed = false

    /** The configuration document `GET /v1/config` returns; its ETag follows its content. */
    @Volatile
    var config: String = initialConfig

    /** Every request so far, in order. */
    val requests: List<RecordedRequest> get() = recorded.toList()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                if (request.url.encodedPath != "/v1/config") return MockResponse.Builder().code(404).build()
                val document = this@StubBackend.config
                val etag = "\"" + Integer.toHexString(document.hashCode()) + "\""
                val response = MockResponse.Builder().addHeader("ETag", etag)
                return if (request.headers["If-None-Match"] == etag) {
                    response.code(304).build()
                } else {
                    response.code(200).addHeader("Content-Type", "application/json").body(document).build()
                }
            }
        }
        server.start()
    }

    /** A client of this backend, as the app builds it. */
    fun client(appVersion: String = "0.1.0", tokenStore: TokenStore = InMemoryTokenStore()): BackendClient =
        BackendClient(BackendConfiguration(baseUrl = server.url("/").toString(), appVersion = appVersion, build = "1"), tokenStore)

    override fun close() {
        if (isClosed) return
        isClosed = true
        server.close()
    }

    companion object {
        /** A `GET /v1/config` document. */
        fun config(
            minimumAppVersion: String = "0.1.0",
            freeWindowHours: Int = 24,
            killSwitches: Set<String> = emptySet(),
        ): String = buildString {
            append("""{"minimumAppVersion":"$minimumAppVersion","freeWindowHours":$freeWindowHours,"killSwitches":{""")
            append(killSwitches.sorted().joinToString(",") { "\"$it\":true" })
            append("""},"features":{}}""")
        }
    }
}
