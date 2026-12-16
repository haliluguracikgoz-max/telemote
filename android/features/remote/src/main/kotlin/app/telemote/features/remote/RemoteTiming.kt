// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteScheduler.swift (RemoteTiming). The
// scheduler itself has no Kotlin twin: timers run in the view model's scope, on virtual time in tests.
package app.telemote.features.remote

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Delays and limits of the remote screen. */
data class RemoteTiming(
    /** How long a key the TV holds natively must stay pressed to become a long press. */
    val longPressDelay: Duration = 450.milliseconds,
    /** After the finger lifts, how long the button's own activation may still arrive. */
    val activationGrace: Duration = 400.milliseconds,
    /** How long a toast without a button stays. */
    val toastDuration: Duration = 4.seconds,
    /** How long a toast with a button ("Get Help") stays. */
    val actionableToastDuration: Duration = 7.seconds,
    /**
     * Presses waiting beyond this many are dropped (a slow or unreachable TV). Releases are always
     * kept, so no key stays held.
     */
    val maximumBacklog: Int = 8,
)
