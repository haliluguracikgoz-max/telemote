package app.telemote.analytics

import app.telemote.backend.AnalyticsEvent
import app.telemote.core.TVProtocol
import app.telemote.features.pairing.PairingFailure
import app.telemote.features.remote.RemoteIssue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The events of ADR 0004 v1 on the wire: their names, and properties drawn only from closed enums and
 * durations, in the form `POST /v1/events` accepts. A port of the iOS `UsageEventTests`.
 */
class UsageEventTest {
    @Test
    fun theNamesAreTheApprovedOnes() {
        val events = listOf(
            UsageEvent.OnboardingCompleted,
            UsageEvent.PairingSucceeded(TVProtocol.LgWebOs, 4.seconds),
            UsageEvent.PairingFailed(TVProtocol.RokuEcp, PairingFailure.Reason.TimedOut),
            UsageEvent.Reconnected(TVProtocol.SamsungTizen, 900.milliseconds),
            UsageEvent.CommandFailed(TVProtocol.AndroidTvRemote, RemoteIssue.Unreachable),
            UsageEvent.PaywallShown(PaywallShowReason.Banner),
            UsageEvent.PurchaseCompleted,
            UsageEvent.DemoStarted,
            UsageEvent.UpdateRequiredShown,
        )
        val approved = listOf(
            "onboarding_completed",
            "pairing_succeeded",
            "pairing_failed",
            "reconnected",
            "command_failed",
            "paywall_shown",
            "purchase_completed",
            "demo_started",
            "update_required_shown",
        )
        assertEquals(approved, events.map { it.name })
        assertTrue(UsageEvent.OnboardingCompleted.properties.isEmpty())
        assertTrue(UsageEvent.PurchaseCompleted.properties.isEmpty())
    }

    @Test
    fun pairingAndReconnectionsCarryTheBrandAndWholeMilliseconds() {
        val paired = UsageEvent.PairingSucceeded(TVProtocol.LgWebOs, 4_250.milliseconds + 900.microseconds)
        assertEquals(mapOf("brand" to text("lg"), "duration_ms" to number(4_250)), paired.properties)
        val reconnected = UsageEvent.Reconnected(TVProtocol.AndroidTvRemote, 1_200.milliseconds)
        assertEquals(mapOf("brand" to text("androidtv"), "duration_ms" to number(1_200)), reconnected.properties)
    }

    @Test
    fun failuresCarryTheBrandAndAReasonName() {
        val pairing = UsageEvent.PairingFailed(TVProtocol.SamsungTizen, PairingFailure.Reason.ConnectionRefused)
        assertEquals(mapOf("brand" to text("samsung"), "reason" to text("connection_refused")), pairing.properties)
        val command = UsageEvent.CommandFailed(TVProtocol.RokuEcp, RemoteIssue.PausedRemotely)
        assertEquals(mapOf("brand" to text("roku"), "reason" to text("paused_remotely")), command.properties)
        assertEquals(
            mapOf("reason" to text("free_window_ended")),
            UsageEvent.PaywallShown(PaywallShowReason.FreeWindowEnded).properties,
        )
    }

    @Test
    fun durationsAreClampedToADay() {
        assertEquals(0L, UsageEvent.milliseconds(Duration.ZERO))
        assertEquals(0L, UsageEvent.milliseconds((-5).milliseconds))
        assertEquals(0L, UsageEvent.milliseconds(999_999.nanoseconds))
        assertEquals(2_005L, UsageEvent.milliseconds(2.seconds + 5.milliseconds))
        assertEquals(86_400_000L, UsageEvent.milliseconds(1.days))
        assertEquals(86_400_000L, UsageEvent.milliseconds(1_000_000.seconds))
    }

    @Test
    fun everyReasonIsAShortDistinctToken() {
        val pairing = PairingFailure.Reason.entries.map { UsageEvent.reasonName(it) }
        val remote = RemoteIssue.entries.map { UsageEvent.reasonName(it) }
        val shown = PaywallShowReason.entries.map { it.rawValue }
        for (names in listOf(pairing, remote, shown)) {
            assertEquals(names.size, names.toSet().size)
            for (name in names) assertTrue(name, isWireToken(name))
        }
    }

    @Test
    fun everyPropertyValueIsOneTheServerAccepts() {
        val events = TVProtocol.entries.flatMap { tv ->
            listOf(UsageEvent.PairingSucceeded(tv, 3.seconds), UsageEvent.Reconnected(tv, 1.seconds))
        } +
            PairingFailure.Reason.entries.map { UsageEvent.PairingFailed(TVProtocol.PhilipsJointSpace, it) } +
            RemoteIssue.entries.map { UsageEvent.CommandFailed(TVProtocol.VizioSmartCast, it) } +
            PaywallShowReason.entries.map { UsageEvent.PaywallShown(it) }
        for (event in events) {
            assertTrue(event.properties.size <= 20)
            for ((key, value) in event.properties) {
                assertTrue(key, isWireToken(key))
                if (value is AnalyticsEvent.Value.StringValue) {
                    assertTrue("${event.name}.$key = ${value.value}", isWireToken(value.value))
                }
            }
        }
    }

    @Test
    fun theWireEventTakesTheGivenTime() {
        assertEquals(AnalyticsEvent("demo_started", SERVER_TIME), UsageEvent.DemoStarted.event(SERVER_TIME))
    }

    private fun text(value: String) = AnalyticsEvent.Value.StringValue(value)

    private fun number(value: Long) = AnalyticsEvent.Value.IntValue(value)

    /** 1 to 64 letters, digits, `.`, `_` or `-` (docs/API.md). */
    private fun isWireToken(text: String): Boolean =
        text.length in 1..64 && text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" }
}
