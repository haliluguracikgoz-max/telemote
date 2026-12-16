package app.telemote.features.onboarding.discovery

import app.telemote.features.onboarding.discovery.LocalNetworkPermission.Event
import app.telemote.features.onboarding.discovery.LocalNetworkPermission.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite "Local network permission". */
class LocalNetworkPermissionTest {
    private var permission = LocalNetworkPermission()

    /** Handles [event] and returns whether discovery must scan again. */
    private fun handle(event: Event): Boolean {
        val handled = permission.handle(event)
        permission = handled.permission
        return handled.restartsScan
    }

    @Test
    fun startsUnknownAndAsksWhenAScanStarts() {
        assertEquals(Status.Unknown, permission.status)
        assertFalse(permission.isBlocking)
        assertFalse(handle(Event.ScanStarted))
        assertEquals(Status.Requested, permission.status)
    }

    @Test
    fun aTVThatAnswersMeansGranted() {
        permission = LocalNetworkPermission(Status.Requested)
        handle(Event.DevicesFound)
        assertEquals(Status.Granted, permission.status)
    }

    @Test
    fun anUndeterminedAnswerChangesNothing() {
        permission = LocalNetworkPermission(Status.Requested)
        handle(Event.AccessReported(LocalNetworkAccess.Undetermined))
        assertEquals(Status.Requested, permission.status)
    }

    @Test
    fun aRefusalShowsRecoveryAndSettingsLeadsToARecheck() {
        permission = LocalNetworkPermission(Status.Requested)
        handle(Event.AccessReported(LocalNetworkAccess.Denied))
        assertEquals(Status.Denied, permission.status)
        assertTrue(permission.isBlocking)

        handle(Event.OpenSettingsTapped)
        assertEquals(Status.InSettings, permission.status)
        handle(Event.AccessReported(LocalNetworkAccess.Denied))
        assertEquals(Status.InSettings, permission.status)

        assertTrue(handle(Event.AppBecameActive))
        assertEquals(Status.Rechecking, permission.status)
        assertTrue(permission.isBlocking)
    }

    @Test
    fun aRecheckEndsWithTheAnswer() {
        val granted = LocalNetworkPermission(Status.Rechecking).handle(Event.AccessReported(LocalNetworkAccess.Granted))
        assertEquals(Status.Granted, granted.permission.status)

        val denied = LocalNetworkPermission(Status.Rechecking).handle(Event.AccessReported(LocalNetworkAccess.Denied))
        assertEquals(Status.Denied, denied.permission.status)

        val quiet = LocalNetworkPermission(Status.Rechecking).handle(Event.RecheckGracePassed)
        assertEquals(Status.Requested, quiet.permission.status)
        assertFalse(quiet.permission.isBlocking)
    }

    @Test
    fun checkAgainRestartsOnlyFromRecovery() {
        permission = LocalNetworkPermission(Status.Denied)
        assertTrue(handle(Event.CheckAgainTapped))
        assertEquals(Status.Rechecking, permission.status)
        assertFalse(handle(Event.CheckAgainTapped))

        permission = LocalNetworkPermission(Status.Granted)
        assertFalse(handle(Event.CheckAgainTapped))
        assertFalse(handle(Event.AppBecameActive))
        assertEquals(Status.Granted, permission.status)
    }

    @Test
    fun aLaterRefusalRevokesAccess() {
        permission = LocalNetworkPermission(Status.Granted)
        handle(Event.AccessReported(LocalNetworkAccess.Denied))
        assertEquals(Status.Denied, permission.status)
    }

    @Test
    fun settingsAreOnlyRememberedFromRecovery() {
        permission = LocalNetworkPermission(Status.Requested)
        handle(Event.OpenSettingsTapped)
        assertEquals(Status.Requested, permission.status)
        handle(Event.RecheckGracePassed)
        assertEquals(Status.Requested, permission.status)
    }
}
