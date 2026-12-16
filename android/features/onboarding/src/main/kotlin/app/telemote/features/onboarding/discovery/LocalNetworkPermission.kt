package app.telemote.features.onboarding.discovery

/**
 * The local network permission flow as the discovery list sees it (spec §5): the explainer asked
 * first, a scan reports whether access is allowed, a refusal shows the recovery screen, and coming
 * back from Settings (or "Check Again") scans again to check.
 */
data class LocalNetworkPermission(val status: Status = Status.Unknown) {
    enum class Status {
        /** No scan has run yet. */
        Unknown,

        /** A scan runs and access was not refused. */
        Requested,

        /** A device answered, or discovery reported access. */
        Granted,

        /** Access was refused: the recovery screen shows. */
        Denied,

        /** The user left for Settings from the recovery screen. */
        InSettings,

        /** Checking again after Settings or "Check Again". */
        Rechecking,
    }

    sealed interface Event {
        data object ScanStarted : Event

        data class AccessReported(val access: LocalNetworkAccess) : Event

        data object DevicesFound : Event

        data object OpenSettingsTapped : Event

        data object AppBecameActive : Event

        data object CheckAgainTapped : Event

        /** A re-check scan ran for [DiscoveryTimings.recheckGrace] without a refusal. */
        data object RecheckGracePassed : Event
    }

    /** The result of an event: the new state, and whether discovery must scan again to check. */
    data class Handled(val permission: LocalNetworkPermission, val restartsScan: Boolean = false)

    /** True while the recovery screen shows, including during a re-check. */
    val isBlocking: Boolean
        get() = when (status) {
            Status.Denied, Status.InSettings, Status.Rechecking -> true
            Status.Unknown, Status.Requested, Status.Granted -> false
        }

    fun handle(event: Event): Handled = when (event) {
        Event.ScanStarted -> Handled(if (status == Status.Unknown) copy(status = Status.Requested) else this)
        Event.DevicesFound -> Handled(copy(status = Status.Granted))
        is Event.AccessReported -> when (event.access) {
            LocalNetworkAccess.Granted -> Handled(copy(status = Status.Granted))
            // A late refusal while the user is in Settings must not hide that they went there.
            LocalNetworkAccess.Denied -> Handled(if (status == Status.InSettings) this else copy(status = Status.Denied))
            LocalNetworkAccess.Undetermined -> Handled(this)
        }
        Event.OpenSettingsTapped -> Handled(if (isBlocking) copy(status = Status.InSettings) else this)
        Event.AppBecameActive, Event.CheckAgainTapped ->
            if (status == Status.Denied || status == Status.InSettings) {
                Handled(copy(status = Status.Rechecking), restartsScan = true)
            } else {
                Handled(this)
            }
        Event.RecheckGracePassed -> Handled(if (status == Status.Rechecking) copy(status = Status.Requested) else this)
    }
}
