package app.telemote.approot

import app.telemote.core.SessionManager
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.features.onboarding.discovery.DiscoveryUpdate
import app.telemote.features.onboarding.discovery.LocalNetworkAccess
import app.telemote.features.onboarding.discovery.ProbeResult
import app.telemote.features.onboarding.discovery.StaticTVDiscovery
import app.telemote.features.onboarding.discovery.TVDiscovering
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Test again" in the troubleshooting center (spec §8.3). */
class TroubleshootingChecksTest {
    private val tv = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")

    @Test
    fun theVpnCheckPassesOnceTheVpnIsOff() = runTest {
        var isVpnActive = true
        val checks = checks(isVpnActive = { isVpnActive })

        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.Vpn, tv))
        isVpnActive = false
        assertEquals(TroubleshootingTestResult.Passed, checks.run(TroubleshootingTopic.Vpn, tv))
    }

    @Test
    fun theLocalNetworkCheckFollowsThePermission() = runTest {
        var isGranted = false
        val checks = checks(hasLocalNetworkAccess = { isGranted })

        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.LocalNetworkPermission, null))
        isGranted = true
        assertEquals(TroubleshootingTestResult.Passed, checks.run(TroubleshootingTopic.LocalNetworkPermission, null))
    }

    @Test
    fun aTvThatAnswersAtItsAddressPassesTheNetworkChecks() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(tv)))

        for (topic in listOf(TroubleshootingTopic.SameNetwork, TroubleshootingTopic.TvPower(null), TroubleshootingTopic.ClientIsolation)) {
            assertEquals(TroubleshootingTestResult.Passed, checks.run(topic, tv))
        }
    }

    @Test
    fun aTvThatDoesNotAnswerIsUnreachable() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(emptyList()))

        assertEquals(TroubleshootingTestResult.Failed(TVError.Unreachable), checks.run(TroubleshootingTopic.SameNetwork, tv))
    }

    @Test
    fun aDeviceThatIsNoTvTheAppControlsIsUnsupported() = runTest {
        val discovery = probing(ProbeResult.Unsupported(tv))

        assertEquals(TroubleshootingTestResult.Failed(TVError.Unsupported), checks(discovery = discovery).run(TroubleshootingTopic.SameNetwork, tv))
    }

    @Test
    fun withoutATvAScanThatFindsOnePasses() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(tv)))

        assertEquals(TroubleshootingTestResult.Passed, checks.run(TroubleshootingTopic.SameNetwork, null))
    }

    @Test
    fun withoutATvAScanThatFindsNoneFailsAfterItsTime() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(emptyList()))

        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.ClientIsolation, null))
    }

    @Test
    fun aScanWithoutLocalNetworkAccessFails() = runTest {
        val discovery = scanning(flowOf(DiscoveryUpdate.Access(LocalNetworkAccess.Denied)))

        assertEquals(TroubleshootingTestResult.Failed(), checks(discovery = discovery).run(TroubleshootingTopic.SameNetwork, null))
    }

    @Test
    fun theTvSettingsCheckPassesWhenTheTvAsksForPairing() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(tv)), connectWithoutPairing = { throw TVError.PairingRequired })

        assertEquals(TroubleshootingTestResult.Passed, checks.run(TroubleshootingTopic.TvSettings(null), tv))
    }

    @Test
    fun theTvSettingsCheckFailsWhenTheTvRefusesTheApp() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(tv)), connectWithoutPairing = { throw TVError.ConnectionRefused })

        assertEquals(
            TroubleshootingTestResult.Failed(TVError.ConnectionRefused),
            checks.run(TroubleshootingTopic.TvSettings(null), tv),
        )
    }

    @Test
    fun actionsAreNeverTested() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(tv)))

        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.PairAgain, tv))
        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.FindIpAddress(null), tv))
    }

    private fun TestScope.checks(
        discovery: TVDiscovering = StaticTVDiscovery(emptyList()),
        isVpnActive: () -> Boolean = { false },
        hasLocalNetworkAccess: () -> Boolean = { true },
        connectWithoutPairing: (suspend () -> Unit)? = null,
    ) = TroubleshootingChecks(
        sessions = sessions(backgroundScope),
        discovery = discovery,
        isVpnActive = isVpnActive,
        hasLocalNetworkAccess = hasLocalNetworkAccess,
        connectWithoutPairing = connectWithoutPairing,
    )

    private fun sessions(scope: CoroutineScope) = SessionManager(FakeFactory(), FakeKillSwitches(), scope)

    private fun probing(result: ProbeResult) = object : TVDiscovering {
        override fun scan(): Flow<DiscoveryUpdate> = flowOf()

        override suspend fun probe(host: String): ProbeResult = result
    }

    private fun scanning(updates: Flow<DiscoveryUpdate>) = object : TVDiscovering {
        override fun scan(): Flow<DiscoveryUpdate> = updates

        override suspend fun probe(host: String): ProbeResult = ProbeResult.NotFound
    }
}
