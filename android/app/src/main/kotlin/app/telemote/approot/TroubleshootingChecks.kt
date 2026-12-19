package app.telemote.approot

import app.telemote.core.SessionManager
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.features.onboarding.discovery.DiscoveryUpdate
import app.telemote.features.onboarding.discovery.LocalNetworkAccess
import app.telemote.features.onboarding.discovery.ProbeResult
import app.telemote.features.onboarding.discovery.TVDiscovering
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Test again" in the troubleshooting center (spec §8.3): whether the problem a topic is about looks
 * fixed now. The VPN check reads the phone's networks and the local network check Android's
 * permission; the network topics try the TV when one is known, or scan. A port of the iOS
 * `TroubleshootingChecks`.
 *
 * @param hasLocalNetworkAccess whether the app may use the local network (Android 17's "Nearby
 *   devices" permission; always true before Android 17).
 * @param scanTimeout how long a scan may take before the check gives up.
 * @param connectWithoutPairing for the TV being paired: connects its pairing controller without
 *   pairing UI, so the TV settings check sees what only a connection shows (Roku's "Control by
 *   mobile apps").
 */
class TroubleshootingChecks(
    private val sessions: SessionManager,
    private val discovery: TVDiscovering,
    private val isVpnActive: () -> Boolean,
    private val hasLocalNetworkAccess: () -> Boolean,
    private val scanTimeout: Duration = 10.seconds,
    private val connectWithoutPairing: (suspend () -> Unit)? = null,
) {
    /** Checks [topic] for [device], the TV the center is about (null while no TV is known). */
    suspend fun run(topic: TroubleshootingTopic, device: TVDevice?): TroubleshootingTestResult = when (topic) {
        TroubleshootingTopic.Vpn -> if (isVpnActive()) TroubleshootingTestResult.Failed() else TroubleshootingTestResult.Passed
        TroubleshootingTopic.LocalNetworkPermission ->
            if (hasLocalNetworkAccess()) TroubleshootingTestResult.Passed else TroubleshootingTestResult.Failed()
        TroubleshootingTopic.SameNetwork, is TroubleshootingTopic.TvPower, TroubleshootingTopic.ClientIsolation ->
            if (device != null) reach(device) else findAnyTv()
        // Asks the TV that was restarted, never any TV: another one that answers says nothing about it.
        is TroubleshootingTopic.RestartTv -> if (device != null) reach(device) else TroubleshootingTestResult.Failed()
        is TroubleshootingTopic.TvSettings -> if (device != null) checkSettings(device) else findAnyTv()
        // Actions, never tested.
        is TroubleshootingTopic.FindIpAddress, TroubleshootingTopic.PairAgain -> TroubleshootingTestResult.Failed()
    }

    /**
     * The TV answers: the active TV connects again through the session; another TV (one being paired)
     * answers at its address.
     */
    private suspend fun reach(device: TVDevice): TroubleshootingTestResult {
        if (sessions.state.value.device?.id == device.id) {
            return try {
                sessions.reconnect()
                TroubleshootingTestResult.Passed
            } catch (error: TVError) {
                TroubleshootingTestResult.Failed(error)
            }
        }
        val result = try {
            discovery.probe(device.host)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return TroubleshootingTestResult.Failed(TVError.Unreachable)
        }
        return when (result) {
            is ProbeResult.Found -> TroubleshootingTestResult.Passed
            is ProbeResult.Unsupported -> TroubleshootingTestResult.Failed(TVError.Unsupported)
            ProbeResult.NotFound -> TroubleshootingTestResult.Failed(TVError.Unreachable)
        }
    }

    /**
     * The TV's settings let the app in: the TV answers, and a TV being paired accepts a connection.
     * Asking for pairing passes: the settings allow it, and pairing comes next.
     */
    private suspend fun checkSettings(device: TVDevice): TroubleshootingTestResult {
        val reached = reach(device)
        val connect = connectWithoutPairing
        if (reached != TroubleshootingTestResult.Passed || connect == null) return reached
        return try {
            connect()
            TroubleshootingTestResult.Passed
        } catch (_: TVError.PairingRequired) {
            TroubleshootingTestResult.Passed
        } catch (error: TVError) {
            TroubleshootingTestResult.Failed(error)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            TroubleshootingTestResult.Failed(TVError.Unreachable)
        }
    }

    /** Any TV the app can control answers a scan within [scanTimeout]. */
    private suspend fun findAnyTv(): TroubleshootingTestResult = withTimeoutOrNull(scanTimeout) {
        discovery.scan()
            .map { update ->
                when (update) {
                    is DiscoveryUpdate.Devices -> if (update.devices.isNotEmpty()) TroubleshootingTestResult.Passed else null
                    is DiscoveryUpdate.Access ->
                        if (update.access == LocalNetworkAccess.Denied) TroubleshootingTestResult.Failed() else null
                    is DiscoveryUpdate.Network -> if (update.isAvailable) null else TroubleshootingTestResult.Failed()
                    DiscoveryUpdate.SearchFinished -> TroubleshootingTestResult.Failed()
                    // No TV the app can control now: a TV that does not respond may still answer, as may another.
                    is DiscoveryUpdate.Unsupported, is DiscoveryUpdate.Unresponsive -> null
                }
            }
            .filterNotNull()
            .firstOrNull()
    } ?: TroubleshootingTestResult.Failed()
}
