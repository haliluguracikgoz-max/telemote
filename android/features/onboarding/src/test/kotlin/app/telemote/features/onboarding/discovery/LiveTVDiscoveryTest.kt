package app.telemote.features.onboarding.discovery

import app.cash.turbine.test
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.discovery.DiscoveryResult
import app.telemote.discovery.DiscoveryService
import app.telemote.discovery.DiscoverySnapshot
import app.telemote.discovery.DiscoverySource
import app.telemote.discovery.IdentificationResult
import app.telemote.discovery.ManualAddressError
import app.telemote.discovery.SettingChange
import app.telemote.discovery.TVSupport
import app.telemote.discovery.UnreachableTV
import app.telemote.discovery.UnsupportedReason
import app.telemote.features.onboarding.Samples
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A discovery service the test drives: each `discover` collection reads [snapshots]. */
private class FakeDiscoveryService : DiscoveryService {
    val snapshots = MutableSharedFlow<DiscoverySnapshot>(extraBufferCapacity = 16)
    val knownDevicesSeen = mutableListOf<List<TVDevice>>()
    val identified = mutableListOf<Pair<String, Boolean>>()
    var identification: IdentificationResult = IdentificationResult.NoResponse

    override fun discover(knownDevices: List<TVDevice>): Flow<DiscoverySnapshot> {
        knownDevicesSeen += knownDevices
        return snapshots
    }

    override suspend fun identify(host: String, allowsLoopback: Boolean, knownDevices: List<TVDevice>): IdentificationResult {
        identified += host to allowsLoopback
        knownDevicesSeen += knownDevices
        return identification
    }
}

/** Port of the iOS suite "Live discovery bridge". */
class LiveTVDiscoveryTest {
    private val oldSamsung = Samples.tv(TVProtocol.SamsungTizen, name = "Bedroom TV", host = "192.168.1.62")

    private fun result(device: TVDevice, support: TVSupport = TVSupport.Supported) =
        DiscoveryResult(device = device, sources = setOf(DiscoverySource.Mdns), support = support, isKnown = false)

    @Test
    fun theFirstSnapshotSendsAccessAndBothLists() {
        val updates = DiscoverySnapshotTranslator().updates(DiscoverySnapshot())
        val expected = listOf(
            DiscoveryUpdate.Access(LocalNetworkAccess.Undetermined),
            DiscoveryUpdate.Devices(emptyList()),
            DiscoveryUpdate.Unsupported(emptyList()),
        )
        assertEquals(expected, updates)
    }

    @Test
    fun listsTVsThatNeedASettingAndCountsTVsTheAppCanNeverControl() {
        val snapshot = DiscoverySnapshot(
            results = listOf(
                result(Samples.samsung),
                result(Samples.roku, TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl)),
                result(oldSamsung, TVSupport.Unsupported(UnsupportedReason.EncryptedPairing)),
            ),
            access = DiscoverySnapshot.Access.Granted,
            network = DiscoverySnapshot.NetworkStatus.Available,
        )
        val expected = listOf(
            DiscoveryUpdate.Access(LocalNetworkAccess.Granted),
            DiscoveryUpdate.Network(isAvailable = true),
            DiscoveryUpdate.Devices(listOf(Samples.samsung, Samples.roku)),
            DiscoveryUpdate.Unsupported(listOf(oldSamsung)),
        )
        assertEquals(expected, DiscoverySnapshotTranslator().updates(snapshot))
    }

    @Test
    fun sendsOnlyWhatChanged() {
        val translator = DiscoverySnapshotTranslator()
        val snapshot = DiscoverySnapshot(
            results = listOf(result(Samples.samsung)),
            access = DiscoverySnapshot.Access.Granted,
            network = DiscoverySnapshot.NetworkStatus.Available,
        )
        translator.updates(snapshot)
        assertTrue(translator.updates(snapshot).isEmpty())

        val grown = translator.updates(snapshot.copy(results = snapshot.results + result(Samples.lg)))
        assertEquals(listOf(DiscoveryUpdate.Devices(listOf(Samples.samsung, Samples.lg))), grown)
    }

    @Test
    fun reportsTheTVsThatDoNotRespondWhenTheyChange() {
        val translator = DiscoverySnapshotTranslator()
        val quiet = DiscoverySnapshot(access = DiscoverySnapshot.Access.Granted)
        assertTrue(translator.updates(quiet).none { it is DiscoveryUpdate.Unresponsive })

        val reported = quiet.copy(
            unreachableTVs = listOf(
                UnreachableTV("uuid:1", TVProtocol.SamsungTizen, "192.168.1.20", knownDevice = Samples.samsung),
                UnreachableTV("uuid:2", TVProtocol.SamsungTizen, "192.168.1.21"),
            ),
        )
        val expected = listOf(
            UnresponsiveTV("uuid:1", TVProtocol.SamsungTizen, "192.168.1.20", knownDevice = Samples.samsung),
            UnresponsiveTV("uuid:2", TVProtocol.SamsungTizen, "192.168.1.21"),
        )
        assertEquals(listOf(DiscoveryUpdate.Unresponsive(expected)), translator.updates(reported))
        assertTrue(translator.updates(reported).isEmpty())
        assertEquals(listOf(DiscoveryUpdate.Unresponsive(emptyList())), translator.updates(quiet))
    }

    @Test
    fun theAnswerOfSuchATVComesFirst() {
        // The list takes the TV over at once: nothing in between says that it only fell silent.
        val translator = DiscoverySnapshotTranslator()
        val quiet = DiscoverySnapshot(access = DiscoverySnapshot.Access.Granted)
        translator.updates(
            quiet.copy(unreachableTVs = listOf(UnreachableTV("uuid:1", TVProtocol.SamsungTizen, "192.168.1.20"))),
        )

        val expected = listOf(
            DiscoveryUpdate.Devices(listOf(Samples.samsung)),
            DiscoveryUpdate.Unresponsive(emptyList()),
        )
        assertEquals(expected, translator.updates(quiet.copy(results = listOf(result(Samples.samsung)))))
    }

    @Test
    fun theStaticScannerReportsThemToo() = runTest {
        val tv = Samples.unresponsiveSamsung
        StaticTVDiscovery(listOf(Samples.lg), unresponsiveTVs = listOf(tv)).scan().test {
            assertEquals(DiscoveryUpdate.Access(LocalNetworkAccess.Granted), awaitItem())
            assertEquals(DiscoveryUpdate.Devices(listOf(Samples.lg)), awaitItem())
            assertEquals(DiscoveryUpdate.Unresponsive(listOf(tv)), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun reportsTheEndOfTheFirstSearchOnce() {
        val translator = DiscoverySnapshotTranslator()
        val searching = DiscoverySnapshot(
            results = listOf(result(Samples.samsung)),
            access = DiscoverySnapshot.Access.Granted,
            isSearching = true,
        )
        assertFalse(DiscoveryUpdate.SearchFinished in translator.updates(searching))
        assertEquals(listOf(DiscoveryUpdate.SearchFinished), translator.updates(searching.copy(isSearching = false)))
        assertTrue(translator.updates(searching).isEmpty())
        assertTrue(translator.updates(searching.copy(isSearching = false)).isEmpty())
    }

    @Test
    fun reportsTheNetworkOnlyOnceItIsKnown() {
        val translator = DiscoverySnapshotTranslator()
        val first = translator.updates(DiscoverySnapshot(network = DiscoverySnapshot.NetworkStatus.Unknown))
        assertTrue(first.none { it is DiscoveryUpdate.Network })

        val offline = translator.updates(DiscoverySnapshot(network = DiscoverySnapshot.NetworkStatus.Unavailable))
        assertEquals(listOf(DiscoveryUpdate.Network(isAvailable = false)), offline)
        val online = translator.updates(DiscoverySnapshot(network = DiscoverySnapshot.NetworkStatus.Available))
        assertEquals(listOf(DiscoveryUpdate.Network(isAvailable = true)), online)
    }

    @Test
    fun mapsLocalNetworkAccess() {
        assertEquals(LocalNetworkAccess.Undetermined, DiscoverySnapshotTranslator.localNetworkAccess(DiscoverySnapshot.Access.Undetermined))
        assertEquals(LocalNetworkAccess.Granted, DiscoverySnapshotTranslator.localNetworkAccess(DiscoverySnapshot.Access.Granted))
        // Android 17 without the permission: the list shows the recovery screen.
        assertEquals(LocalNetworkAccess.Denied, DiscoverySnapshotTranslator.localNetworkAccess(DiscoverySnapshot.Access.PermissionNeeded))
    }

    @Test
    fun identificationBecomesAProbeResult() {
        assertEquals(ProbeResult.Found(Samples.samsung), LiveTVDiscovery.probeResult(IdentificationResult.Found(result(Samples.samsung))))

        val roku = result(Samples.roku, TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl))
        assertEquals(ProbeResult.Found(Samples.roku), LiveTVDiscovery.probeResult(IdentificationResult.Found(roku)))

        val old = result(oldSamsung, TVSupport.Unsupported(UnsupportedReason.EncryptedPairing))
        assertEquals(ProbeResult.Unsupported(oldSamsung), LiveTVDiscovery.probeResult(IdentificationResult.Found(old)))

        assertEquals(ProbeResult.NotFound, LiveTVDiscovery.probeResult(IdentificationResult.UnrecognizedDevice))
        assertEquals(ProbeResult.NotFound, LiveTVDiscovery.probeResult(IdentificationResult.NoResponse))
        assertEquals(ProbeResult.NotFound, LiveTVDiscovery.probeResult(IdentificationResult.Refused(ManualAddressError.NotLocal)))
    }

    @Test
    fun aScanPassesTheSavedTVsAndSendsUpdates() = runTest {
        val service = FakeDiscoveryService()
        val discovery = LiveTVDiscovery(service) { listOf(Samples.lg) }
        discovery.scan().test {
            service.snapshots.emit(
                DiscoverySnapshot(results = listOf(result(Samples.samsung)), access = DiscoverySnapshot.Access.Granted),
            )
            assertEquals(DiscoveryUpdate.Access(LocalNetworkAccess.Granted), awaitItem())
            assertEquals(DiscoveryUpdate.Devices(listOf(Samples.samsung)), awaitItem())
            assertEquals(DiscoveryUpdate.Unsupported(emptyList()), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(listOf(Samples.lg)), service.knownDevicesSeen)
    }

    @Test
    fun aProbeAsksDiscoveryWithTheSavedTVs() = runTest {
        val service = FakeDiscoveryService()
        service.identification = IdentificationResult.Found(result(Samples.samsung))
        val discovery = LiveTVDiscovery(service) { listOf(Samples.lg) }
        assertEquals(ProbeResult.Found(Samples.samsung), discovery.probe("192.168.1.20"))
        assertEquals(listOf("192.168.1.20" to true), service.identified)
        assertEquals(listOf(listOf(Samples.lg)), service.knownDevicesSeen)
    }
}
