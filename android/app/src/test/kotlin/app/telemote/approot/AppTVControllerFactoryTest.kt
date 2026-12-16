package app.telemote.approot

import app.telemote.core.Bytes
import app.telemote.core.Command
import app.telemote.core.ControllerState
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.PairingInteraction
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.DatagramSending
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.StreamConnecting
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnecting
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A port of the iOS `AppTVControllerFactoryTests`. */
class AppTVControllerFactoryTest {
    private val samsung = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
    private val lg = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Bedroom", host = "192.168.1.21")
    private val demo = TVDevice(tvProtocol = TVProtocol.Demo, name = "Demo TV", host = "demo")

    private fun factory(killSwitches: Set<TVProtocol> = emptySet()) = AppTVControllerFactory(
        adapters = listOf(FakeAdapter(TVProtocol.SamsungTizen), FakeAdapter(TVProtocol.Demo)),
        dependencies = unusedDependencies(),
        killSwitches = FixedKillSwitches(killSwitches),
    )

    @Test
    fun createsTheControllerOfTheDevicesProtocol() = runTest {
        val controller = factory().makeController(samsung)
        assertEquals(samsung, controller.device)
        assertTrue(controller is FakeController)
    }

    @Test
    fun listsTheProtocolsItSupports() {
        assertEquals(setOf(TVProtocol.SamsungTizen, TVProtocol.Demo), factory().supportedProtocols)
    }

    @Test
    fun aLaterAdapterForTheSameProtocolWins() = runTest {
        val later = FakeAdapter(TVProtocol.SamsungTizen)
        val factory = AppTVControllerFactory(
            adapters = listOf(FakeAdapter(TVProtocol.SamsungTizen), later),
            dependencies = unusedDependencies(),
            killSwitches = FixedKillSwitches(),
        )
        val controller = factory.makeController(samsung) as FakeController
        assertSame(later, controller.adapter)
    }

    @Test
    fun refusesAProtocolThisBuildDoesNotShip() = runTest {
        val error = runCatching { factory().makeController(lg) }.exceptionOrNull()
        assertEquals(TVError.Unsupported, error)
    }

    @Test
    fun refusesAProtocolTheBackendSwitchedOff() = runTest {
        val error = runCatching { factory(setOf(TVProtocol.SamsungTizen)).makeController(samsung) }.exceptionOrNull()
        assertEquals(TVError.DisabledRemotely, error)
    }

    @Test
    fun neverSwitchesOffTheDemoTV() = runTest {
        val controller = factory(setOf(TVProtocol.Demo)).makeController(demo)
        assertEquals(demo, controller.device)
    }

    private class FakeAdapter(override val tvProtocol: TVProtocol) : TVAdapter {
        override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
            FakeController(device, this)
    }

    private class FakeController(override val device: TVDevice, val adapter: FakeAdapter) : TVController {
        override val state: StateFlow<ControllerState> = MutableStateFlow(ControllerState())

        override suspend fun connect(pairing: PairingInteraction?) = Unit

        override suspend fun disconnect() = Unit

        override suspend fun perform(command: Command) = Unit
    }
}

/** Adapter dependencies whose transports refuse every call: for code that never reaches a TV. */
internal fun unusedDependencies(): AdapterDependencies = AdapterDependencies(
    webSockets = object : WebSocketConnecting {
        override suspend fun connect(request: WebSocketRequest): WebSocketConnection =
            throw TransportError.UnsupportedOnThisPlatform
    },
    http = object : HttpClient {
        override suspend fun send(request: HttpRequest): HttpResponse = throw TransportError.UnsupportedOnThisPlatform
    },
    streams = object : StreamConnecting {
        override suspend fun connect(request: StreamRequest): StreamConnection =
            throw TransportError.UnsupportedOnThisPlatform
    },
    datagrams = object : DatagramSending {
        override suspend fun send(payload: Bytes, host: String, port: Int) = throw TransportError.UnsupportedOnThisPlatform
    },
    clientIdentities = object : ClientIdentityProviding {
        override suspend fun identity(label: String, commonName: String): ClientIdentity =
            throw TransportError.UnsupportedOnThisPlatform

        override suspend fun deleteIdentity(label: String) = Unit
    },
    credentials = InMemoryCredentialStore(),
    clientName = "Telemote (Test)",
)
