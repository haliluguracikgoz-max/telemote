package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.ConnectionState
import app.telemote.core.DeviceCredentials
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeClientIdentity
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/**
 * A controller wired to a [FakeAndroidTv], an in-memory credential store and the test's scheduler:
 * every delay and timeout runs on virtual time.
 */
internal class ControllerHarness(
    scope: TestScope,
    script: FakeAndroidTv.Script = FakeAndroidTv.Script(),
    credentials: DeviceCredentials? = null,
) {
    val vector: SecretVector = AndroidTvFixtures.vector("telemote_client__shield_style_tv")
    val tv = FakeAndroidTv(vector, script)
    val device = TVDevice(tvProtocol = TVProtocol.AndroidTvRemote, name = "Living room TV", host = "192.168.1.20", port = 6_466)
    val store = InMemoryCredentialStore(if (credentials == null) emptyMap() else mapOf(device.id to credentials))

    private val lock = Any()
    private val labels = ArrayList<String>()

    /** The labels the controller asked `clientIdentities` for. */
    val identityRequests: List<String> get() = synchronized(lock) { labels.toList() }

    val identities = FakeClientIdentityProvider { label, _ ->
        synchronized(lock) { labels.add(label) }
        FakeClientIdentity(vector.clientCertificate)
    }

    val dependencies = AdapterDependencies(
        webSockets = FakeWebSocketConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
        http = FakeHttpClient { throw TransportError.UnsupportedOnThisPlatform },
        streams = FakeStreamConnector { request -> tv.connect(request) },
        datagrams = FakeDatagramSender(),
        clientIdentities = identities,
        credentials = store,
        clientName = "Telemote",
        dispatcher = StandardTestDispatcher(scope.testScheduler),
        timeSource = scope.testScheduler.timeSource,
    )

    val controller = AndroidTvRemoteController(device, dependencies)

    val connection: ConnectionState get() = controller.state.value.connection

    suspend fun storedCredentials(): DeviceCredentials? = store.credentials(device.id)

    fun control(): FakeStreamConnection = tv.controlConnections.last()

    companion object {
        val PIN: Bytes = Bytes.wrap(ByteArray(32) { 0x5A })
        val PAIRED = DeviceCredentials(pinnedCertificateSha256 = PIN, extras = mapOf(CredentialKey.PAIRING to "polo-v2"))
    }
}

/** Fails unless [block] throws [expected]. */
internal inline fun assertTvError(expected: TVError, block: () -> Unit) {
    assertEquals(expected, assertFailsWith<TVError> { block() })
}

/** The frame for a payload, as hex. */
internal fun frame(payloadHex: String): String = Framing.frame(hexBytes(payloadHex)).hex()
