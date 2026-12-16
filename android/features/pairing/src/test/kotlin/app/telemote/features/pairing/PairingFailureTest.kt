package app.telemote.features.pairing

import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PairingFailureTest {
    private class UnknownError : Exception("unknown")

    private data class Row(
        val error: TVError,
        val reason: PairingFailure.Reason,
        val primary: PairingAction,
        val secondary: List<PairingAction>,
    )

    @Test
    fun `every TVError maps to a reason and a clear next step`() {
        val troubleshoot = listOf(PairingAction.Troubleshoot)
        val table = listOf(
            Row(TVError.Unreachable, PairingFailure.Reason.Unreachable, PairingAction.TryAgain, troubleshoot),
            Row(TVError.ConnectionRefused, PairingFailure.Reason.ConnectionRefused, PairingAction.TryAgain, troubleshoot),
            Row(TVError.TimedOut, PairingFailure.Reason.TimedOut, PairingAction.TryAgain, troubleshoot),
            Row(TVError.PairingRequired, PairingFailure.Reason.PairingRequired, PairingAction.TryAgain, emptyList()),
            Row(TVError.PairingRejected, PairingFailure.Reason.Rejected, PairingAction.TryAgain, troubleshoot),
            Row(TVError.PairingTimedOut, PairingFailure.Reason.PromptExpired, PairingAction.TryAgain, troubleshoot),
            Row(TVError.InvalidPairingCode, PairingFailure.Reason.WrongCode, PairingAction.TryAgain, emptyList()),
            Row(TVError.Unauthorized, PairingFailure.Reason.Unauthorized, PairingAction.PairAgain, listOf(PairingAction.Close)),
            Row(TVError.Unsupported, PairingFailure.Reason.Unsupported, PairingAction.Close, emptyList()),
            Row(TVError.LimitedMode, PairingFailure.Reason.LimitedMode, PairingAction.TryAgain, troubleshoot),
            Row(
                TVError.CertificateChanged,
                PairingFailure.Reason.CertificateChanged,
                PairingAction.PairAgain,
                listOf(PairingAction.Close),
            ),
            Row(TVError.UntrustedHost, PairingFailure.Reason.UntrustedHost, PairingAction.Troubleshoot, listOf(PairingAction.Close)),
            Row(TVError.ProtocolViolation("bad frame"), PairingFailure.Reason.UnexpectedReply, PairingAction.TryAgain, troubleshoot),
            Row(TVError.DisabledRemotely, PairingFailure.Reason.DisabledRemotely, PairingAction.Close, emptyList()),
        )
        for (row in table) {
            val failure = PairingFailure.of(row.error)
            assertEquals("${row.error}", row.reason, failure.reason)
            assertEquals("${row.error}", row.error, failure.error)
            assertEquals("${row.error}", row.primary, failure.primaryAction)
            assertEquals("${row.error}", row.secondary, failure.secondaryActions)
            assertEquals("${row.error}", row.primary, failure.actions.first())
            assertEquals("${row.error}", row.error == TVError.LimitedMode, failure.retestsOnForeground)
        }
    }

    @Test
    fun `a cancellation is not a failure`() {
        assertNull(PairingFailure.from(TVError.Cancelled))
        assertNull(PairingFailure.from(CancellationException("cancelled")))
    }

    @Test
    fun `a coroutine timeout that escaped an adapter is a timeout`() {
        val timeout = runBlocking {
            try {
                withTimeout(1) { kotlinx.coroutines.awaitCancellation() }
            } catch (error: CancellationException) {
                error
            }
        }
        assertEquals(PairingFailure.Reason.TimedOut, PairingFailure.from(timeout)?.reason)
    }

    @Test
    fun `a foreign error becomes an unknown failure with retry and help`() {
        val failure = PairingFailure.from(UnknownError())
        assertNotNull(failure)
        assertEquals(PairingFailure.Reason.Unknown, failure?.reason)
        assertNull(failure?.error)
        assertEquals(listOf(PairingAction.TryAgain, PairingAction.Troubleshoot), failure?.actions)
    }

    @Test
    fun `default timing follows each protocol's prompt window`() {
        assertEquals(30.seconds, PairingTiming.standard(TVProtocol.SamsungTizen).acceptWindow)
        assertEquals(120.seconds, PairingTiming.standard(TVProtocol.LgWebOs).acceptWindow)
        assertEquals(60.seconds, PairingTiming.standard(TVProtocol.AndroidTvRemote).acceptWindow)
        assertEquals(45.seconds, PairingTiming.standard(TVProtocol.RokuEcp).connectTimeout)
    }

    @Test
    fun `brand families group protocols`() {
        assertEquals(TVBrandFamily.Samsung, TVBrandFamily.of(TVProtocol.SamsungTizen))
        assertEquals(TVBrandFamily.Lg, TVBrandFamily.of(TVProtocol.LgWebOs))
        assertEquals(TVBrandFamily.Roku, TVBrandFamily.of(TVProtocol.RokuEcp))
        assertEquals(TVBrandFamily.AndroidTv, TVBrandFamily.of(TVProtocol.AndroidTvRemote))
        assertEquals(TVBrandFamily.Other, TVBrandFamily.of(TVProtocol.FireTv))
        assertEquals(TVBrandFamily.Other, TVBrandFamily.of(TVProtocol.Demo))
    }
}
