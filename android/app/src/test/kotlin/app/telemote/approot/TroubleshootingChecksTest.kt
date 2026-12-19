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
import app.telemote.features.onboarding.discovery.UnresponsiveTV
import app.telemote.features.pairing.TVBrandFamily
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
    private val anotherTv = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Bedroom", host = "192.168.1.30")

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

    /** The remote's TV: its session connects again, so the remote shows what came of it. */
    @Test
    fun theRemotesTvIsTriedThroughItsSession() = runTest {
        val sessions = sessions(backgroundScope)
        sessions.connect(tv)
        val checks = checks(sessionManager = sessions, discovery = probing(ProbeResult.NotFound))

        for (topic in listOf(TroubleshootingTopic.SameNetwork, TroubleshootingTopic.RestartTv(TVBrandFamily.Samsung))) {
            assertEquals(TroubleshootingTestResult.Passed, checks.run(topic, tv))
        }
    }

    /** "Restart the TV" (#48): the TV that was restarted has to answer, whatever other TVs do. */
    @Test
    fun aRestartedTvPassesOnceItAnswersItself() = runTest {
        val topic = TroubleshootingTopic.RestartTv(TVBrandFamily.Samsung)

        val restarting = checks(discovery = StaticTVDiscovery(listOf(anotherTv)))
        assertEquals(TroubleshootingTestResult.Failed(TVError.Unreachable), restarting.run(topic, tv))
        val restarted = checks(discovery = StaticTVDiscovery(listOf(anotherTv, tv)))
        assertEquals(TroubleshootingTestResult.Passed, restarted.run(topic, tv))
    }

    @Test
    fun withoutATvTheRestartCheckFailsAlthoughATvAnswers() = runTest {
        val checks = checks(discovery = StaticTVDiscovery(listOf(anotherTv)))

        assertEquals(TroubleshootingTestResult.Failed(), checks.run(TroubleshootingTopic.RestartTv(null), null))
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

    /** It only announces itself: that is no TV that answers, and the scan goes on (#48). */
    @Test
    fun aTvThatDoesNotRespondPassesNoCheck() = runTest {
        val silent = DiscoveryUpdate.Unresponsive(listOf(UnresponsiveTV("uuid:tv-1", tv.tvProtocol, tv.host)))

        val alone = checks(discovery = scanning(flowOf(silent)))
        assertEquals(TroubleshootingTestResult.Failed(), alone.run(TroubleshootingTopic.SameNetwork, null))
        val withAnother = checks(discovery = scanning(flowOf(silent, DiscoveryUpdate.Devices(listOf(anotherTv)))))
        assertEquals(TroubleshootingTestResult.Passed, withAnother.run(TroubleshootingTopic.SameNetwork, null))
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
        sessionManager: SessionManager = sessions(backgroundScope),
        discovery: TVDiscovering = StaticTVDiscovery(emptyList()),
        isVpnActive: () -> Boolean = { false },
        hasLocalNetworkAccess: () -> Boolean = { true },
        connectWithoutPairing: (suspend () -> Unit)? = null,
    ) = TroubleshootingChecks(
        sessions = sessionManager,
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
