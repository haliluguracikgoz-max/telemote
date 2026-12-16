// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungTestSupport.swift (the test TV).
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.CredentialStore
import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.MacAddress
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.HttpResponse
import app.telemote.transport.PeerCertificate
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** Records what the controller asks of the pairing screen. */
class RecordingPairing : PairingInteraction {
    private val lock = Any()
    private val shown = ArrayList<PairingPrompt>()
    private var finishes = 0

    val prompts: List<PairingPrompt> get() = synchronized(lock) { shown.toList() }
    val finishCount: Int get() = synchronized(lock) { finishes }

    override suspend fun show(prompt: PairingPrompt) {
        synchronized(lock) { shown.add(prompt) }
    }

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String = throw TVError.Cancelled

    override suspend fun finish() {
        synchronized(lock) { finishes += 1 }
    }
}

/** Controller work a test started, like a Swift `Task`: its failure is the test's to check. */
class TestTask<T>(private val deferred: Deferred<Result<T>>) {
    /** The result of the work; rethrows its failure. */
    suspend fun finish(): T = deferred.await().getOrThrow()
}

/**
 * A fake Samsung TV for controller tests: the device info comes from a fixture through the fake
 * HTTP client, every connection attempt gets a new fake socket, time is the test's virtual time
 * and the credentials live in memory. The default 2017 info has no `PowerState`, so no standby
 * poll runs.
 *
 * Unlike the iOS harness, nothing here waits in real time: the controller runs on the test's
 * scheduler, so [run] (`runCurrent`) does everything that is due, and [advance] moves the virtual
 * clock as `ManualClock.advance` did.
 */
internal class SamsungTestTv(
    val test: TestScope,
    info: String? = DEFAULT_INFO,
    device: TVDevice = device(),
    /**
     * The secrets of the saved TVs. Test TVs that share it are one TV across installations of the
     * app, since the Keystore outlives a reinstall (#29). The fakes answer only at [HOST], so
     * `device.host` must be that address.
     */
    val store: InMemoryCredentialStore = InMemoryCredentialStore(),
) {
    /** The device info body; null when the TV does not answer. */
    @Volatile
    var infoBody: Bytes? = info?.let(SamsungFixtures::infoBody)

    @Volatile
    var certificate: PeerCertificate = CERTIFICATE

    /** Makes every `wss://` attempt fail. */
    @Volatile
    var secureFailure: Throwable? = null

    /** Answers the app's frames on every new socket. */
    @Volatile
    var responder: (WebSocketMessage) -> List<WebSocketMessage> = { emptyList() }

    /** Make the credential store fail reads or writes (a locked or broken Keystore). */
    @Volatile
    var failsCredentialReads: Boolean = false

    @Volatile
    var failsCredentialWrites: Boolean = false

    private val sockets = CopyOnWriteArrayList<FakeWebSocketConnection>()
    val pairing: RecordingPairing = RecordingPairing()
    val datagrams: FakeDatagramSender = FakeDatagramSender()

    val http: FakeHttpClient = FakeHttpClient { request ->
        val body = infoBody
        // The whole URL is compared, trailing slash included.
        if (request.url.toString() != INFO_URL || body == null) throw TransportError.TimedOut
        HttpResponse(status = 200, headers = mapOf("content-type" to "application/json"), body = body)
    }

    val connector: FakeWebSocketConnector = FakeWebSocketConnector { request ->
        val secure = request.url.scheme == "wss"
        if (secure) secureFailure?.let { throw it }
        FakeWebSocketConnection(if (secure) certificate else null, responder).also { sockets.add(it) }
    }

    val controller: SamsungTizenController = SamsungTizenController(
        device,
        AdapterDependencies(
            webSockets = connector,
            http = http,
            streams = FakeStreamConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
            datagrams = datagrams,
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
            credentials = TestCredentialStore(),
            clientName = "Telemote",
            dispatcher = StandardTestDispatcher(test.testScheduler),
            timeSource = test.testScheduler.timeSource,
        ),
    )

    val socketCount: Int get() = sockets.size

    /** Runs everything that is due at the current virtual time. */
    fun run() {
        test.testScheduler.runCurrent()
    }

    /** Moves virtual time forward by [duration], running what falls due on the way and at its end. */
    fun advance(duration: Duration) {
        test.testScheduler.advanceTimeBy(duration)
        test.testScheduler.runCurrent()
    }

    /** The socket of connection attempt [index], once the controller opened it. */
    fun socket(index: Int = 0): FakeWebSocketConnection {
        run()
        return sockets.getOrNull(index) ?: fail("Connection attempt ${index + 1} was not made")
    }

    suspend fun storedCredentials(): DeviceCredentials? = store.credentials(controller.device.id)

    /** Starts [block] on the test's scheduler; it runs once the test runs what is due. */
    fun <T> start(block: suspend () -> T): TestTask<T> = TestTask(test.async { runCatching { block() } })

    /**
     * Connects with the stored credentials: the TV answers at once with the TV frames that open
     * [fixture]. [pairing] is the pairing screen when the app connects from one, null for a
     * reconnect.
     */
    suspend fun connectPaired(
        fixture: String = "ws-connect-token-reuse",
        pairing: PairingInteraction? = null,
    ): FakeWebSocketConnection {
        val frames = SamsungFixtures.handshakeFrames(SamsungFixtures.load(fixture))
        val index = socketCount
        val task = start { controller.connect(pairing) }
        val socket = socket(index)
        for (frame in frames) socket.receive(WebSocketMessage.Text(frame))
        task.finish()
        return socket
    }

    /** Runs what is due, then checks that the controller's state satisfies [condition]. */
    fun waitForState(condition: (ControllerState) -> Boolean) {
        run()
        val state = controller.state.value
        assertTrue(condition(state), "Unexpected controller state $state")
    }

    fun waitForConnection(connection: ConnectionState) {
        run()
        assertEquals(connection, controller.state.value.connection)
    }

    /** Runs what is due, then checks that the socket carries at least [count] frames from the app. */
    fun waitForSent(count: Int, socket: FakeWebSocketConnection) {
        waitUntil("$count frames from the app") { socket.sentText.size >= count }
    }

    /** Runs what is due, then checks the text the controller holds for the focused field. */
    fun waitForText(text: String) {
        run()
        assertEquals(text, controller.session?.text)
    }

    fun waitUntil(what: String, condition: () -> Boolean) {
        run()
        assertTrue(condition(), "Gave up waiting for $what")
    }

    /** Ends the controller's background work (reader, timers, polls), so the test can finish. */
    fun close() {
        controller.scope.cancel()
    }

    /** The in-memory store, failing reads or writes while the test says so. */
    private inner class TestCredentialStore : CredentialStore {
        override suspend fun credentials(device: DeviceId): DeviceCredentials? {
            if (failsCredentialReads) throw StoreFailure()
            return store.credentials(device)
        }

        override suspend fun setCredentials(credentials: DeviceCredentials?, device: DeviceId) {
            if (failsCredentialWrites) throw StoreFailure()
            store.setCredentials(credentials, device)
        }
    }

    /** Carries a token on purpose: the adapter must never pass the store's error on. */
    class StoreFailure : Exception("keystore item for token $TOKEN")

    companion object {
        const val DEFAULT_INFO: String = "rest-device-info-2017"
        const val HOST: String = "192.168.1.20"
        const val TOKEN: String = "48213750"
        const val ROTATED_TOKEN: String = "73920516"
        const val MAC: String = "02:00:00:12:34:56"
        const val INFO_URL: String = "http://192.168.1.20:8001/api/v2/"
        val DEVICE_ID: DeviceId = DeviceId("samsung-test")
        val CERTIFICATE: PeerCertificate = PeerCertificate(
            der = Bytes.of(0x30, 0x03, 0x02, 0x01, 0x01),
            sha256 = Bytes.of(ByteArray(32) { 0xAB.toByte() }),
        )

        /** What a TV paired over port 8002 has in the store. */
        val PAIRED_CREDENTIALS: DeviceCredentials = DeviceCredentials(
            token = TOKEN,
            pinnedCertificateSha256 = CERTIFICATE.sha256,
            extras = mapOf("paired" to "1", "mac" to MAC),
        )

        fun device(macAddress: MacAddress? = null): TVDevice = TVDevice(
            id = DEVICE_ID,
            tvProtocol = TVProtocol.SamsungTizen,
            name = "Test TV",
            host = HOST,
            macAddress = macAddress,
        )

        fun store(credentials: DeviceCredentials?): InMemoryCredentialStore =
            InMemoryCredentialStore(if (credentials == null) emptyMap() else mapOf(DEVICE_ID to credentials))
    }
}

/**
 * A controller test on virtual time against a [SamsungTestTv] with the device info of fixture
 * [info] (null: the TV does not answer) and [credentials] in its store. The controller's background
 * work ends with the test.
 */
internal fun samsungTest(
    info: String? = SamsungTestTv.DEFAULT_INFO,
    credentials: DeviceCredentials? = null,
    macAddress: MacAddress? = null,
    body: suspend TestScope.(SamsungTestTv) -> Unit,
): TestResult = runTest {
    val tv = SamsungTestTv(this, info, SamsungTestTv.device(macAddress), SamsungTestTv.store(credentials))
    try {
        body(tv)
    } finally {
        tv.close()
    }
}
