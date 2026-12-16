package app.telemote.protocols.demotv

import app.cash.turbine.test
import app.telemote.core.Command
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class DemoTvStationTest {
    private val demo = DemoTvController.makeDevice("Demo TV")
    private val second = TVDevice(
        id = DeviceId("demo-second"),
        tvProtocol = TVProtocol.Demo,
        name = "Second Demo TV",
        host = "demo.invalid",
    )

    @Test
    fun theAdapterServesTheDemoProtocolFromTheSharedStation() {
        assertEquals(TVProtocol.Demo, DemoTvAdapter.tvProtocol)
        val shared = DemoTvStation.shared.controller(demo)
        assertSame(shared, DemoTvStation.shared.controller(demo))
        assertSame(shared, DemoTvAdapter.makeController(demo, unusedDependencies()))
    }

    @Test
    fun keepsOneDemoTvPerDevice() {
        val station = DemoTvStation()
        val first = station.controller(demo)
        assertSame(first, station.controller(demo))
        assertNotSame(first, station.controller(second))
        assertEquals(demo, first.device)
    }

    @Test
    fun namesReachDemoTvsMadeBeforeAndAfter() = runTest {
        val station = DemoTvStation(makeController = { device, names ->
            DemoTvController(device, names, scope = backgroundScope, timeSource = testScheduler.timeSource)
        })
        val early = station.controller(demo)
        station.useNames(Fixtures.names)
        assertEquals(Fixtures.names, early.screen.value.names)
        val late = station.controller(second)
        assertEquals(Fixtures.names, late.screen.value.names)
    }

    @Test
    fun newNamesReachTheScreen() = runTest {
        val controller = makeController(names = DemoTvNames())
        controller.screen.test {
            assertEquals("music", awaitItem().names.name(DemoApp.Music))
            controller.setNames(Fixtures.names)
            assertEquals("Müzik", awaitItem().names.name(DemoApp.Music))
            controller.setNames(Fixtures.names)
            expectNoEvents()
        }
        assertEquals(Fixtures.names, controller.screen.value.names)
    }

    @Test
    fun searchUsesTheNewNames() = runTest {
        val controller = makeController(names = DemoTvNames())
        controller.connect(pairing = null)
        controller.setNames(Fixtures.names)
        controller.perform(Command.LaunchApp(DemoApp.Search.id))
        controller.perform(Command.Text("müz"))
        assertEquals(listOf(DemoApp.Music), controller.screen.value.searchResults)
    }

    /** The Demo TV needs no network: every transport fails if it is ever used. */
    private fun unusedDependencies(): AdapterDependencies =
        AdapterDependencies(
            webSockets = FakeWebSocketConnector { throw TransportError.UnsupportedOnThisPlatform },
            http = FakeHttpClient { throw TransportError.UnsupportedOnThisPlatform },
            streams = FakeStreamConnector { throw TransportError.UnsupportedOnThisPlatform },
            datagrams = FakeDatagramSender(failure = TransportError.UnsupportedOnThisPlatform),
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
            credentials = InMemoryCredentialStore(),
            clientName = "Telemote (Test)",
        )
}
