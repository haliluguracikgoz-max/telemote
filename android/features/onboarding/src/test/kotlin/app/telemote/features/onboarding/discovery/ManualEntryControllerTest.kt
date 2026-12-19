@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.onboarding.discovery

import app.cash.turbine.test
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.FakeDiscovery
import app.telemote.features.onboarding.ProbeFailure
import app.telemote.features.onboarding.Samples
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A manual entry sheet with a fake prober; it records how the entry ended. */
private class EntryHarness(scope: CoroutineScope, allowsLoopback: Boolean = false) {
    val discovery = FakeDiscovery()
    val outcomes = mutableListOf<ManualEntryOutcome>()
    val entry = ManualEntryController(
        scope = scope,
        discovery = discovery,
        supportedProtocols = Samples.phaseOneProtocols,
        allowsLoopback = allowsLoopback,
        timeout = 10.seconds,
        onOutcome = { outcomes += it },
    )

    /** A prober that answers only when cancelled. */
    fun probeNeverAnswers() {
        discovery.probeHandler = { awaitCancellation() }
    }
}

private fun TestScope.harness(allowsLoopback: Boolean = false) = EntryHarness(backgroundScope, allowsLoopback)

/** Port of the iOS suite "Manual address entry". */
class ManualEntryControllerTest {
    @Test
    fun rejectsTextThatIsNotAnAddress() = runTest {
        val harness = harness()
        harness.entry.text = "living room"
        assertNull(harness.entry.submit())
        assertEquals(ManualEntryStatus.Invalid(ManualHostError.InvalidFormat), harness.entry.status)
        assertEquals(ManualEntryStatus.Invalid(ManualHostError.InvalidFormat), harness.entry.visibleStatus)
        assertTrue(harness.discovery.probedHosts.isEmpty())
    }

    @Test
    fun rejectsAddressesOutsideTheHomeNetwork() = runTest {
        val harness = harness()
        harness.entry.text = "8.8.8.8"
        harness.entry.submit()
        assertEquals(ManualEntryStatus.Invalid(ManualHostError.NotLocal), harness.entry.status)
        harness.entry.text = "127.0.0.1"
        harness.entry.submit()
        assertEquals(ManualEntryStatus.Invalid(ManualHostError.Reserved), harness.entry.status)
    }

    @Test
    fun acceptsLoopbackForMockTVsWhenAllowed() = runTest {
        val harness = harness(allowsLoopback = true)
        harness.entry.text = "127.0.0.1"
        harness.entry.submit()?.join()
        assertEquals(listOf("127.0.0.1"), harness.discovery.probedHosts)
    }

    @Test
    fun connectNeedsSomeText() = runTest {
        val harness = harness()
        assertFalse(harness.entry.canSubmit)
        harness.entry.text = "   "
        assertFalse(harness.entry.canSubmit)
        harness.entry.text = "192.168.1.20"
        assertTrue(harness.entry.canSubmit)
    }

    @Test
    fun findsASupportedTVAtTheAddress() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { ProbeResult.Found(Samples.samsung) }
        harness.entry.text = " 192,168,1,20 "
        val check = harness.entry.submit()
        assertEquals(ManualEntryStatus.Checking("192.168.1.20"), harness.entry.status)
        assertTrue(harness.entry.isChecking)
        assertFalse(harness.entry.canSubmit)

        check?.join()
        assertEquals(ManualEntryStatus.Found("192.168.1.20"), harness.entry.status)
        assertEquals(listOf(ManualEntryOutcome.Found(Samples.samsung)), harness.outcomes)
        assertEquals(listOf("192.168.1.20"), harness.discovery.probedHosts)

        // The timeout was stopped with the check.
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(ManualEntryStatus.Found("192.168.1.20"), harness.entry.status)
        assertEquals(1, harness.outcomes.size)
    }

    @Test
    fun publishesEachStepOfACheck() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { ProbeResult.NotFound }
        harness.entry.check.test {
            assertEquals(ManualEntryCheck(), awaitItem())
            harness.entry.text = "192.168.1.77"
            harness.entry.submit()
            assertEquals(ManualEntryCheck(ManualEntryStatus.Checking("192.168.1.77"), "192.168.1.77"), awaitItem())
            assertEquals(ManualEntryCheck(ManualEntryStatus.NotFound("192.168.1.77"), "192.168.1.77"), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun explainsWhenTheDeviceIsNotSupported() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { host -> ProbeResult.Found(Samples.tv(TVProtocol.FireTv, name = "Fire TV", host = host)) }
        harness.entry.text = "192.168.1.60"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.Unsupported("192.168.1.60", TVProtocol.FireTv), harness.entry.status)
        assertTrue(harness.outcomes.isEmpty())

        harness.entry.needHelpTapped()
        val request = DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.DeviceNotSupported, TVProtocol.FireTv)
        assertEquals(listOf(ManualEntryOutcome.NeedsHelp(request)), harness.outcomes)
        assertEquals(TVError.Unsupported, request.issue)
    }

    @Test
    fun explainsATVTheAppCanNeverControl() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { host ->
            ProbeResult.Unsupported(Samples.tv(TVProtocol.SamsungTizen, name = "Bedroom", host = host))
        }
        harness.entry.text = "192.168.1.61"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.Unsupported("192.168.1.61", TVProtocol.SamsungTizen), harness.entry.status)
        assertTrue(harness.outcomes.isEmpty())

        harness.entry.needHelpTapped()
        val request = DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.DeviceNotSupported, TVProtocol.SamsungTizen)
        assertEquals(listOf(ManualEntryOutcome.NeedsHelp(request)), harness.outcomes)
    }

    @Test
    fun reportsWhenNothingAnswers() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { ProbeResult.NotFound }
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.status)

        harness.entry.needHelpTapped()
        val request = DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.AddressNotAnswering)
        assertEquals(listOf(ManualEntryOutcome.NeedsHelp(request)), harness.outcomes)
        assertEquals(TVError.Unreachable, request.issue)
    }

    @Test
    fun aFailedCheckCountsAsNoAnswer() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { throw ProbeFailure() }
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.status)
    }

    @Test
    fun givesUpWhenTheAddressNeverAnswers() = runTest {
        val harness = harness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        val check = harness.entry.submit()
        advanceTimeBy(9.seconds)
        runCurrent()
        assertEquals(ManualEntryStatus.Checking("192.168.1.77"), harness.entry.status)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.status)
        check?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.status)
        assertTrue(harness.outcomes.isEmpty())
    }

    @Test
    fun ignoresASecondSubmitWhileChecking() = runTest {
        val harness = harness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        val check = harness.entry.submit()
        runCurrent()
        assertEquals(1, harness.discovery.probedHosts.size)
        assertNull(harness.entry.submit())

        harness.entry.cancel()
        check?.join()
        assertEquals(1, harness.discovery.probedHosts.size)
    }

    @Test
    fun cancelStopsTheCheck() = runTest {
        val harness = harness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        val check = harness.entry.submit()
        harness.entry.cancel()
        assertEquals(ManualEntryStatus.Editing, harness.entry.status)
        assertFalse(harness.entry.isChecking)

        check?.join()
        advanceUntilIdle()
        assertEquals(ManualEntryStatus.Editing, harness.entry.status)
        assertTrue(harness.outcomes.isEmpty())
    }

    @Test
    fun editingHidesAnOlderResult() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { ProbeResult.NotFound }
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.visibleStatus)

        harness.entry.text = "192.168.1.78"
        assertEquals(ManualEntryStatus.Editing, harness.entry.visibleStatus)
        harness.entry.text = "192.168.1.77"
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.visibleStatus)
    }

    @Test
    fun aCheckInProgressShowsWhileTyping() = runTest {
        val harness = harness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()
        harness.entry.text = "192.168.1.7"
        assertEquals(ManualEntryStatus.Checking("192.168.1.77"), harness.entry.visibleStatus)
        harness.entry.cancel()
    }

    @Test
    fun preparingForANewEntryKeepsTheTextAndDropsTheResult() = runTest {
        val harness = harness()
        harness.discovery.probeHandler = { ProbeResult.NotFound }
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()?.join()
        harness.entry.prepareForPresentation()
        assertEquals("192.168.1.77", harness.entry.text)
        assertEquals(ManualEntryStatus.Editing, harness.entry.visibleStatus)
    }
}

/**
 * The typed address is that of a TV that announces itself but does not respond: the advice is to restart
 * it, not to check the address or whether the TV is on (#48). Port of "Manual address entry, a TV that
 * does not respond".
 */
class ManualEntryUnresponsiveTest {
    private val tv = Samples.unresponsiveSamsung
    private val explained = ManualEntryStatus.NotResponding(tv.host, tv)

    @Test
    fun saysThatTheTVDoesNotRespond() = runTest {
        val harness = harness()
        harness.entry.unresponsiveTVs = listOf(tv)
        harness.entry.text = tv.host
        harness.entry.submit()?.join()
        assertEquals(explained, harness.entry.status)
        assertEquals(explained, harness.entry.visibleStatus)

        harness.entry.needHelpTapped()
        assertEquals(listOf(ManualEntryOutcome.NeedsHelp(DiscoveryHelpRequest(tv))), harness.outcomes)
    }

    @Test
    fun explainsAnEarlierResultOnceTheTVIsReported() = runTest {
        val harness = harness()
        harness.entry.text = tv.host
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound(tv.host), harness.entry.status)

        harness.entry.unresponsiveTVs = listOf(tv)
        assertEquals(explained, harness.entry.status)
        assertEquals("still the result for the typed text", explained, harness.entry.visibleStatus)
        // The steps stay once the TV restarted or the list forgot it: trying again is up to the user.
        harness.entry.unresponsiveTVs = emptyList()
        assertEquals(explained, harness.entry.status)
    }

    @Test
    fun aTimeoutIsExplainedToo() = runTest {
        val harness = harness()
        harness.probeNeverAnswers()
        harness.entry.unresponsiveTVs = listOf(tv)
        harness.entry.text = tv.host
        val check = harness.entry.submit()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(explained, harness.entry.status)
        check?.join()
        assertEquals(explained, harness.entry.status)
    }

    @Test
    fun anotherAddressIsNotExplainedByIt() = runTest {
        val harness = harness()
        harness.entry.unresponsiveTVs = listOf(tv)
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.entry.status)
    }

    @Test
    fun tryingAgainAfterTheRestartFindsTheTV() = runTest {
        val harness = harness()
        harness.entry.unresponsiveTVs = listOf(tv)
        harness.entry.text = tv.host
        harness.entry.submit()?.join()
        assertEquals(explained, harness.entry.status)

        harness.discovery.probeHandler = { ProbeResult.Found(Samples.samsung) }
        harness.entry.submit()?.join()
        assertEquals(ManualEntryStatus.Found(tv.host), harness.entry.status)
        assertEquals(listOf(ManualEntryOutcome.Found(Samples.samsung)), harness.outcomes)
    }
}
