@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.pairing.troubleshooting

import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.Suspension
import app.telemote.features.pairing.Recorder
import app.telemote.features.pairing.TVBrandFamily
import app.telemote.features.pairing.screenScope
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext.EntryPoint
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.ClientIsolation
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.FindIpAddress
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.LocalNetworkPermission
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.PairAgain
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.RestartTv
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.SameNetwork
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.TvPower
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.TvSettings
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic.Vpn
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TroubleshootingModelTest {
    private fun TestScope.makeModel(
        context: TroubleshootingContext,
        hasLocalNetworkPermission: Boolean = true,
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
    ) = TroubleshootingModel(context, test, screenScope(), hasLocalNetworkPermission)

    // Brand-aware topics

    @Test
    fun `Roku Limited mode leads with the Roku setting, suggested and focused`() = runTest {
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.RokuEcp, TVError.LimitedMode)) {
            TroubleshootingTestResult.Passed
        }
        assertEquals(TvSettings(TVBrandFamily.Roku), model.items.first().topic)
        assertTrue(model.items.first().isSuggested)
        assertTrue(model.items.drop(1).none { it.isSuggested })
        assertEquals(TvSettings(TVBrandFamily.Roku), model.focusedTopic)
    }

    @Test
    fun `discovery without a TV starts with the permission and shows every brand`() = runTest {
        val topics = TroubleshootingTopic.topics(TroubleshootingContext(EntryPoint.Discovery))
        assertEquals(
            listOf(
                LocalNetworkPermission,
                SameNetwork,
                TvPower(null),
                RestartTv(null),
                Vpn,
                ClientIsolation,
                TvSettings(null),
                FindIpAddress(null),
            ),
            topics,
        )
        val model = makeModel(TroubleshootingContext(EntryPoint.Discovery)) { TroubleshootingTestResult.Passed }
        assertNull(model.focusedTopic)
        assertTrue(model.items.none { it.isSuggested })
    }

    @Test
    fun `without a local network permission (before Android 17) that topic is never listed`() = runTest {
        val discovery = TroubleshootingTopic.topics(TroubleshootingContext(EntryPoint.Discovery), hasLocalNetworkPermission = false)
        assertEquals(
            listOf(SameNetwork, TvPower(null), RestartTv(null), Vpn, ClientIsolation, TvSettings(null), FindIpAddress(null)),
            discovery,
        )
        val unreachable = TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unreachable)
        assertFalse(LocalNetworkPermission in TroubleshootingTopic.topics(unreachable, hasLocalNetworkPermission = false))
        val model = makeModel(TroubleshootingContext(EntryPoint.Discovery), hasLocalNetworkPermission = false) {
            TroubleshootingTestResult.Passed
        }
        assertNull(model.item(LocalNetworkPermission))
    }

    @Test
    fun `Samsung Deny points to the TV's device list first`() {
        val context = TroubleshootingContext(EntryPoint.Pairing, TVProtocol.SamsungTizen, TVError.PairingRejected)
        assertEquals(listOf(TvSettings(TVBrandFamily.Samsung), PairAgain, SameNetwork), TroubleshootingTopic.topics(context))
    }

    @Test
    fun `a prompt nobody answered on a paired TV points to the TV's settings first`() {
        val remote = TroubleshootingContext(EntryPoint.Remote, TVProtocol.SamsungTizen, TVError.PairingTimedOut)
        assertEquals(
            listOf(
                TvSettings(TVBrandFamily.Samsung),
                PairAgain,
                SameNetwork,
                TvPower(TVBrandFamily.Samsung),
                ClientIsolation,
                Vpn,
            ),
            TroubleshootingTopic.topics(remote),
        )
        val pairing = TroubleshootingContext(EntryPoint.Pairing, TVProtocol.SamsungTizen, TVError.PairingTimedOut)
        assertEquals(SameNetwork, TroubleshootingTopic.topics(pairing).first())
    }

    @Test
    fun `a known TV that gives no answer is restarted first, with the brand's steps (#28)`() {
        for (entryPoint in EntryPoint.entries) {
            for (issue in listOf(TVError.Unreachable, TVError.TimedOut)) {
                assertEquals(
                    "$entryPoint $issue",
                    listOf(
                        RestartTv(TVBrandFamily.Lg),
                        TvPower(TVBrandFamily.Lg),
                        SameNetwork,
                        LocalNetworkPermission,
                        Vpn,
                        ClientIsolation,
                        TvSettings(TVBrandFamily.Lg),
                        FindIpAddress(TVBrandFamily.Lg),
                    ),
                    TroubleshootingTopic.topics(TroubleshootingContext(entryPoint, TVProtocol.LgWebOs, issue)),
                )
            }
        }
    }

    @Test
    fun `a TV that looks off and a silent address start with turning the TV on, then a restart`() {
        // The remote shows a TV that may be off without an error.
        val off = TroubleshootingContext(EntryPoint.Remote, TVProtocol.SamsungTizen)
        assertEquals(
            listOf(
                TvPower(TVBrandFamily.Samsung),
                RestartTv(TVBrandFamily.Samsung),
                SameNetwork,
                LocalNetworkPermission,
                Vpn,
                ClientIsolation,
                TvSettings(TVBrandFamily.Samsung),
                FindIpAddress(TVBrandFamily.Samsung),
            ),
            TroubleshootingTopic.topics(off),
        )
        val typedAddress = TroubleshootingContext(EntryPoint.Discovery, issue = TVError.Unreachable)
        assertEquals(
            listOf(
                TvPower(null),
                RestartTv(null),
                SameNetwork,
                LocalNetworkPermission,
                Vpn,
                ClientIsolation,
                TvSettings(null),
                FindIpAddress(null),
            ),
            TroubleshootingTopic.topics(typedAddress),
        )
    }

    @Test
    fun `a TV that refuses the connection is restarted after its settings were checked`() {
        val context = TroubleshootingContext(EntryPoint.Pairing, TVProtocol.RokuEcp, TVError.ConnectionRefused)
        assertEquals(
            listOf(
                TvSettings(TVBrandFamily.Roku),
                RestartTv(TVBrandFamily.Roku),
                TvPower(TVBrandFamily.Roku),
                SameNetwork,
                LocalNetworkPermission,
                Vpn,
                ClientIsolation,
                FindIpAddress(TVBrandFamily.Roku),
            ),
            TroubleshootingTopic.topics(context),
        )
    }

    @Test
    fun `Pair again needs a known TV and never shows on the discovery screen`() {
        val discovery = TroubleshootingContext(EntryPoint.Discovery, TVProtocol.LgWebOs, TVError.Unauthorized)
        assertFalse(PairAgain in TroubleshootingTopic.topics(discovery))
        val remote = TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unauthorized)
        assertEquals(PairAgain, TroubleshootingTopic.topics(remote).first())
    }

    @Test
    fun `every error opens a non-empty checklist without duplicates`() {
        val issues = listOf(
            null, TVError.Unreachable, TVError.ConnectionRefused, TVError.TimedOut, TVError.PairingRequired,
            TVError.PairingRejected, TVError.PairingTimedOut, TVError.InvalidPairingCode, TVError.Unauthorized,
            TVError.Unsupported, TVError.LimitedMode, TVError.CertificateChanged, TVError.UntrustedHost,
            TVError.ProtocolViolation("x"), TVError.DisabledRemotely, TVError.Cancelled,
        )
        for (issue in issues) {
            for (entryPoint in EntryPoint.entries) {
                for (permission in listOf(true, false)) {
                    val topics = TroubleshootingTopic.topics(
                        TroubleshootingContext(entryPoint, TVProtocol.AndroidTvRemote, issue),
                        hasLocalNetworkPermission = permission,
                    )
                    assertTrue("$issue $entryPoint", topics.isNotEmpty())
                    assertEquals("$issue $entryPoint", topics.size, topics.toSet().size)
                }
            }
        }
    }

    // Test again

    @Test
    fun `Test again runs the injected check and shows its progress and result`() = runTest {
        val checks = Recorder<TroubleshootingTopic>()
        val release = Suspension()
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.SamsungTizen, TVError.Unreachable)) { topic ->
            checks.append(topic)
            release.await()
            TroubleshootingTestResult.Passed
        }
        model.testAgain(SameNetwork)
        assertTrue(model.isTesting)
        assertEquals(TroubleshootingTestStatus.Testing, model.item(SameNetwork)?.status)
        assertEquals(SameNetwork, model.focusedTopic)

        model.testAgain(Vpn)
        assertEquals(TroubleshootingTestStatus.NotTested, model.item(Vpn)?.status)

        release.resume()
        runCurrent()
        assertFalse(model.isTesting)
        assertEquals(TroubleshootingTestStatus.Passed, model.item(SameNetwork)?.status)
        assertTrue(model.isResolved)
        assertEquals(listOf<TroubleshootingTopic>(SameNetwork), checks.values)
    }

    @Test
    fun `a failed check keeps the error and leaves the problem unresolved`() = runTest {
        val model = makeModel(TroubleshootingContext(EntryPoint.Pairing, TVProtocol.RokuEcp, TVError.LimitedMode)) {
            TroubleshootingTestResult.Failed(TVError.LimitedMode)
        }
        model.testAgain(TvSettings(TVBrandFamily.Roku))
        runCurrent()
        assertFalse(model.isTesting)
        assertEquals(TroubleshootingTestStatus.Failed(TVError.LimitedMode), model.item(TvSettings(TVBrandFamily.Roku))?.status)
        assertFalse(model.isResolved)
    }

    @Test
    fun `a check that throws, or whose own timeout escapes, counts as failed`() = runTest {
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unreachable)) { topic ->
            when (topic) {
                Vpn -> throw IllegalStateException("no VPN service")
                else -> withTimeout(1.seconds) { delay(5.seconds) }
            }
            TroubleshootingTestResult.Passed
        }
        model.testAgain(Vpn)
        runCurrent()
        assertEquals(TroubleshootingTestStatus.Failed(null), model.item(Vpn)?.status)
        model.testAgain(SameNetwork)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(TroubleshootingTestStatus.Failed(TVError.TimedOut), model.item(SameNetwork)?.status)
        assertFalse(model.isTesting)
        assertFalse(model.isResolved)
    }

    @Test
    fun `items without a check and topics the center does not list are ignored`() = runTest {
        val model = makeModel(TroubleshootingContext(EntryPoint.Discovery)) { TroubleshootingTestResult.Passed }
        model.testAgain(FindIpAddress(null))
        model.testAgain(PairAgain)
        // No TV is known: any other TV that answers would pass the check.
        model.testAgain(RestartTv(null))
        assertFalse(model.isTesting)
        model.focus(PairAgain)
        assertNull(model.focusedTopic)
    }

    @Test
    fun `back in the foreground, the focused item is tested again until it passes`() = runTest {
        val checks = Recorder<TroubleshootingTopic>()
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.RokuEcp, TVError.LimitedMode)) { topic ->
            checks.append(topic)
            if (checks.values.size == 1) TroubleshootingTestResult.Failed(TVError.LimitedMode) else TroubleshootingTestResult.Passed
        }
        val roku = TvSettings(TVBrandFamily.Roku)
        model.appDidBecomeActive()
        runCurrent()
        assertEquals(TroubleshootingTestStatus.Failed(TVError.LimitedMode), model.item(roku)?.status)
        model.appDidBecomeActive()
        runCurrent()
        assertEquals(TroubleshootingTestStatus.Passed, model.item(roku)?.status)
        model.appDidBecomeActive()
        assertFalse(model.isTesting)
        assertEquals(listOf<TroubleshootingTopic>(roku, roku), checks.values)
    }

    @Test
    fun `back from restarting the TV, the app asks that TV without a tap`() = runTest {
        val checks = Recorder<TroubleshootingTopic>()
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.SamsungTizen, TVError.Unreachable)) { topic ->
            checks.append(topic)
            TroubleshootingTestResult.Passed
        }
        assertEquals(RestartTv(TVBrandFamily.Samsung), model.items.first().topic)
        assertTrue(model.items.first().isSuggested)
        model.appDidBecomeActive()
        runCurrent()
        assertTrue(model.isResolved)
        assertEquals(listOf<TroubleshootingTopic>(RestartTv(TVBrandFamily.Samsung)), checks.values)
    }

    @Test
    fun `cancel stops a running check and ignores its late result`() = runTest {
        val release = Suspension()
        val model = makeModel(TroubleshootingContext(EntryPoint.Discovery)) {
            release.await()
            TroubleshootingTestResult.Passed
        }
        model.focus(LocalNetworkPermission)
        model.testAgain(LocalNetworkPermission)
        assertTrue(model.isTesting)
        model.cancel()
        assertFalse(model.isTesting)
        assertEquals(TroubleshootingTestStatus.NotTested, model.item(LocalNetworkPermission)?.status)
        release.resume()
        runCurrent()
        assertFalse(model.isResolved)
    }

    @Test
    fun `the state flow publishes every change`() = runTest {
        val model = makeModel(TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unreachable)) {
            TroubleshootingTestResult.Passed
        }
        model.focus(Vpn)
        assertEquals(Vpn, model.state.value.focusedTopic)
        model.testAgain(Vpn)
        assertTrue(model.state.value.isTesting)
        runCurrent()
        assertTrue(model.state.value.isResolved)
    }
}
