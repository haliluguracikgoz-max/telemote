package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteControlsTest {
    @Test
    fun aFullRemoteShowsEveryGroup() {
        val controls = RemoteControls(Fixtures.typicalKeys)
        assertEquals(RemoteKey.Power, controls.powerKey)
        assertTrue(controls.hasDPad)
        assertTrue(controls.hasSelect)
        assertEquals(listOf(RemoteKey.Back, RemoteKey.Home, RemoteKey.Menu), controls.navigationKeys)
        assertTrue(controls.hasVolume)
        assertTrue(controls.hasMute)
        assertTrue(controls.hasChannel)
        assertTrue(controls.hasNumberPad)
        assertTrue(controls.hasPreviousChannel)
        assertEquals(listOf(RemoteKey.Rewind, RemoteKey.PlayPause, RemoteKey.FastForward), controls.transportKeys)
        assertEquals(listOf(RemoteKey.SkipBackward, RemoteKey.Stop, RemoteKey.SkipForward), controls.secondaryTransportKeys)
        assertEquals(Fixtures.typicalKeys, controls.visibleKeys)
    }

    @Test
    fun incompleteGroupsStayHidden() {
        val keys = setOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Select, RemoteKey.VolumeUp, RemoteKey.Digit1,
            RemoteKey.Digit2, RemoteKey.ChannelUp, RemoteKey.ChannelDown,
        )
        val controls = RemoteControls(keys)
        assertFalse(controls.hasDPad)
        assertTrue(controls.hasSelect)
        assertFalse(controls.hasVolume)
        assertFalse(controls.hasNumberPad)
        assertTrue(controls.hasChannel)
        assertFalse(controls.shows(RemoteKey.Up))
        assertFalse(controls.shows(RemoteKey.Digit1))
        assertTrue(controls.shows(RemoteKey.ChannelUp))
    }

    @Test
    fun separatePlayAndPauseWithoutAToggle() {
        val controls = RemoteControls(setOf(RemoteKey.Play, RemoteKey.Pause, RemoteKey.Stop, RemoteKey.PowerOff))
        assertEquals(listOf(RemoteKey.Play, RemoteKey.Pause), controls.transportKeys)
        assertEquals(listOf(RemoteKey.Stop), controls.secondaryTransportKeys)
        assertEquals(RemoteKey.PowerOff, controls.powerKey)
    }

    @Test
    fun noKeysMeansAnEmptyRemote() {
        assertTrue(RemoteControls.EMPTY.isEmpty)
        assertNull(RemoteControls.EMPTY.powerKey)
        assertTrue(RemoteControls.EMPTY.navigationKeys.isEmpty())
    }

    @Test
    fun storedCapabilitiesImplyTheirKeys() {
        val keys = RemoteControls.impliedKeys(setOf(Capability.Dpad, Capability.Volume, Capability.Mute, Capability.MediaTransport))
        val controls = RemoteControls(keys)
        assertTrue(controls.hasDPad)
        assertTrue(controls.hasVolume)
        assertTrue(controls.hasMute)
        assertEquals(listOf(RemoteKey.Rewind, RemoteKey.PlayPause, RemoteKey.FastForward), controls.transportKeys)
        assertFalse(controls.hasChannel)
        assertFalse(controls.hasNumberPad)
        assertNull(controls.powerKey)
    }

    @Test
    fun pressBehaviorFollowsTheKeyAndTheTv() {
        val holdable = setOf(RemoteKey.Select, RemoteKey.Power, RemoteKey.Up)
        val expected = mapOf(
            RemoteKey.Up to PressBehavior.Repeating,
            RemoteKey.VolumeDown to PressBehavior.Repeating,
            RemoteKey.FastForward to PressBehavior.Repeating,
            RemoteKey.Select to PressBehavior.LongPress,
            RemoteKey.Home to PressBehavior.Tap,
            RemoteKey.Power to PressBehavior.Tap,
            RemoteKey.Digit5 to PressBehavior.Tap,
        )
        for ((key, behavior) in expected) {
            assertEquals("$key", behavior, PressBehavior.of(key, holdable))
        }
    }
}

class ConnectionChipTest {
    @Test
    fun connectedHasNoAction() {
        val chip = ConnectionChip(ConnectionState.Connected, canWake = true, isWaking = true)
        assertEquals(ConnectionChip.Status.Connected, chip.status)
        assertNull(chip.action)
        assertEquals(ConnectionChip.Tone.Positive, chip.tone)
    }

    @Test
    fun asleepOffersWakeOnlyWhenPossible() {
        assertEquals(ConnectionChip.Action.Wake, ConnectionChip(ConnectionState.Asleep, canWake = true).action)
        assertEquals(ConnectionChip.Action.Reconnect, ConnectionChip(ConnectionState.Asleep, canWake = false).action)
        assertEquals(ConnectionChip.Tone.Inactive, ConnectionChip(ConnectionState.Asleep, canWake = true).tone)
    }

    @Test
    fun wakingAndReconnectingShowProgress() {
        val waking = ConnectionChip(ConnectionState.Asleep, canWake = true, isWaking = true)
        assertEquals(ConnectionChip.Status.Waking, waking.status)
        assertNull(waking.action)
        assertEquals(ConnectionChip.Tone.Progress, waking.tone)
        val retrying = ConnectionChip(ConnectionState.Failed(TVError.TimedOut), canWake = false, isReconnecting = true)
        assertEquals(ConnectionChip.Status.Reconnecting, retrying.status)
        assertEquals(ConnectionChip.Tone.Progress, retrying.tone)
    }

    @Test
    fun failuresOfferTheRightWayOut() {
        fun action(error: TVError) = ConnectionChip(ConnectionState.Failed(error), canWake = false).action
        assertEquals(ConnectionChip.Action.PairAgain, action(TVError.Unauthorized))
        assertEquals(ConnectionChip.Action.Reconnect, action(TVError.Unreachable))
        assertEquals(ConnectionChip.Action.Reconnect, action(TVError.ProtocolViolation("Bad frame")))
        assertEquals(ConnectionChip.Action.Troubleshoot, action(TVError.LimitedMode))
        assertEquals(
            ConnectionChip.Tone.Critical,
            ConnectionChip(ConnectionState.Failed(TVError.CertificateChanged), canWake = false).tone,
        )
        val paused = ConnectionChip(ConnectionState.Failed(TVError.DisabledRemotely), canWake = false)
        assertEquals(ConnectionChip.Status.Paused, paused.status)
        assertNull(paused.action)
        assertEquals(ConnectionChip.Tone.Attention, paused.tone)
        assertNull(ConnectionChip(ConnectionState.Pairing(PairingPrompt.AcceptOnTV), canWake = false).action)
    }

    @Test
    fun availabilityFollowsTheConnection() {
        assertEquals(RemoteAvailability.Ready, RemoteAvailability.of(ConnectionState.Reconnecting(attempt = 2)))
        assertEquals(RemoteAvailability.Ready, RemoteAvailability.of(ConnectionState.Disconnected))
        assertEquals(RemoteAvailability.Asleep, RemoteAvailability.of(ConnectionState.Asleep))
        assertEquals(RemoteAvailability.Unavailable, RemoteAvailability.of(ConnectionState.Pairing(PairingPrompt.AcceptOnTV)))
        assertEquals(RemoteAvailability.Unavailable, RemoteAvailability.of(ConnectionState.Failed(TVError.Unreachable)))
    }

    @Test
    fun issuesGroupErrorsAndPickActions() {
        assertEquals(RemoteIssue.Unreachable, RemoteIssue.of(TVError.ConnectionRefused))
        assertEquals(RemoteIssue.UnansweredPrompt, RemoteIssue.of(TVError.PairingTimedOut))
        assertEquals(RemoteIssue.Unreachable, RemoteIssue.of(TVError.InvalidPairingCode))
        assertEquals(RemoteIssue.PairingLost, RemoteIssue.of(TVError.Unauthorized))
        assertEquals(RemoteIssue.UnexpectedReply, RemoteIssue.of(TVError.ProtocolViolation("Bad frame")))
        assertEquals(RemoteIssue.PausedRemotely, RemoteIssue.of(TVError.DisabledRemotely))
        assertNull(RemoteIssue.of(TVError.Cancelled))
        assertEquals(RemoteIssueAction.Troubleshoot, RemoteIssue.Unreachable.action)
        assertEquals(RemoteIssueAction.PairAgain, RemoteIssue.PairingLost.action)
        assertNull(RemoteIssue.Unsupported.action)
    }
}
