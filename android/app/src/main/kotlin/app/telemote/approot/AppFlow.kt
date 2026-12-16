package app.telemote.approot

import app.telemote.core.TVDevice

/** A top-level screen. Each feature runs its own steps inside its screen. */
sealed interface AppRoute {
    /**
     * The first run, driven by onboarding: the value screen (ADR 0001), sign-in (auth's screen,
     * shown inside it), the local-network explainer and the discovery list.
     */
    data object Onboarding : AppRoute

    /** Sign-in after a sign-out, once onboarding is complete (auth). */
    data object SignIn : AppRoute

    /** The discovery list on its own, to add or switch a TV after onboarding. */
    data object Setup : AppRoute

    /** Pairing with the TV the user picked (pairing). */
    data class Pairing(val device: TVDevice) : AppRoute

    /** The remote of the active TV (remote). */
    data class Remote(val device: TVDevice) : AppRoute

    /** The hard paywall once the free window is over without a subscription (ADR 0002). */
    data object Paywall : AppRoute

    /** A short progress state while the account's access is not known yet. */
    data object CheckingAccess : AppRoute
}

/** Whether the signed-in account may use the app (ADR 0002), as the access service decides it. */
enum class AccessGate {
    /** In the free window, or subscribed. */
    Allowed,

    /** Not known yet: signed in, nothing cached and no answer yet. Rare and short. */
    Checking,

    /** The free window is over without a subscription: the hard paywall. */
    Locked,
}

/** Something a feature reports to the app, which decides where to go next. */
sealed interface AppEvent {
    /** A session started (auth). */
    data object SignedIn : AppEvent

    /** The user picked a TV to pair (discovery, inside onboarding or on its own). */
    data class DeviceChosen(val device: TVDevice) : AppEvent

    /** The user opened the Demo TV (discovery). */
    data class DemoChosen(val device: TVDevice) : AppEvent

    data class Paired(val device: TVDevice) : AppEvent

    data object PairingCancelled : AppEvent

    /** Pair the remote's TV again, from scratch (the remote's failure panel or troubleshooting). */
    data class PairAgain(val device: TVDevice) : AppEvent

    /** Switch the remote to another saved TV (the remote's TV menu). */
    data class TvSelected(val device: TVDevice) : AppEvent

    /** Add a TV, from the remote. */
    data object AddTv : AppEvent

    data object SetupCancelled : AppEvent

    data object SignedOut : AppEvent

    data object AccountDeleted : AppEvent
}

/**
 * The app's top-level navigation as a pure state machine, so every path is unit tested (a port of
 * the iOS `AppFlow`). An event that does not fit the current screen is ignored: a late callback (a
 * pairing that finishes after sign-out) can never navigate. Values are immutable: [handle] returns
 * the next flow.
 */
class AppFlow private constructor(
    /** Where the user is in the flow. */
    val route: AppRoute,
    val isSignedIn: Boolean,
    /** The TV the remote opens with, now and on the next launch. */
    val lastDevice: TVDevice?,
    /** True once a TV was paired: a signed-out user then goes straight to sign-in. */
    val isOnboardingComplete: Boolean,
    /** The account's access; only screens after sign-in depend on it. */
    val access: AccessGate,
    /** The screen a pairing started from, so cancelling it returns there. */
    private val pairingOrigin: AppRoute,
) {
    /**
     * The first screen, decided from local data only: a cold start must reach the remote in under
     * a second, so it never waits for the network.
     */
    constructor(isSignedIn: Boolean, lastDevice: TVDevice?, isOnboardingComplete: Boolean) : this(
        route = home(isSignedIn, lastDevice, isOnboardingComplete),
        isSignedIn = isSignedIn,
        lastDevice = lastDevice,
        isOnboardingComplete = isOnboardingComplete,
        access = AccessGate.Allowed,
        pairingOrigin = AppRoute.Setup,
    )

    /**
     * What to show: the route, or the paywall (or the access check) when a signed-in route needs
     * access the account does not have (yet). Signed out, nothing is gated.
     */
    val screen: AppRoute
        get() {
            if (!isSignedIn) return route
            return when (route) {
                AppRoute.SignIn, AppRoute.Paywall, AppRoute.CheckingAccess -> route
                AppRoute.Onboarding, AppRoute.Setup, is AppRoute.Pairing, is AppRoute.Remote -> when (access) {
                    AccessGate.Allowed -> route
                    AccessGate.Checking -> AppRoute.CheckingAccess
                    AccessGate.Locked -> AppRoute.Paywall
                }
            }
        }

    /** This flow with the account's [access]. */
    fun withAccess(access: AccessGate): AppFlow = copy(access = access)

    /** The flow after [event]; the same flow when the event does not fit the current screen. */
    fun handle(event: AppEvent): AppFlow {
        val route = route
        return when (event) {
            AppEvent.SignedIn -> when (route) {
                // Onboarding goes on with the explainer; the app tells onboarding.
                AppRoute.Onboarding -> copy(isSignedIn = true)
                AppRoute.SignIn -> copy(
                    isSignedIn = true,
                    route = home(isSignedIn = true, lastDevice, isOnboardingComplete),
                )
                else -> this
            }
            is AppEvent.DeviceChosen -> if (isSignedIn && (route == AppRoute.Onboarding || route == AppRoute.Setup)) {
                copy(pairingOrigin = route, route = AppRoute.Pairing(event.device))
            } else {
                this
            }
            is AppEvent.DemoChosen -> if (isSignedIn && (route == AppRoute.Onboarding || route == AppRoute.Setup)) {
                copy(lastDevice = event.device, route = AppRoute.Remote(event.device))
            } else {
                this
            }
            is AppEvent.Paired -> if (route is AppRoute.Pairing) {
                copy(lastDevice = event.device, isOnboardingComplete = true, route = AppRoute.Remote(event.device))
            } else {
                this
            }
            AppEvent.PairingCancelled -> if (route is AppRoute.Pairing) copy(route = pairingOrigin) else this
            is AppEvent.PairAgain -> if (route is AppRoute.Remote) {
                copy(pairingOrigin = route, route = AppRoute.Pairing(event.device))
            } else {
                this
            }
            is AppEvent.TvSelected -> if (route is AppRoute.Remote) {
                copy(lastDevice = event.device, route = AppRoute.Remote(event.device))
            } else {
                this
            }
            AppEvent.AddTv -> if (route is AppRoute.Remote) copy(route = AppRoute.Setup) else this
            AppEvent.SetupCancelled -> {
                val last = lastDevice
                if (route == AppRoute.Setup && last != null) copy(route = AppRoute.Remote(last)) else this
            }
            // Saved TVs belong to this phone, not to the account: they stay for the next sign-in.
            AppEvent.SignedOut -> copy(
                isSignedIn = false,
                route = if (isOnboardingComplete) AppRoute.SignIn else AppRoute.Onboarding,
            )
            // The app wipes everything it kept on the phone, onboarding progress included.
            AppEvent.AccountDeleted -> copy(
                isSignedIn = false,
                lastDevice = null,
                isOnboardingComplete = false,
                route = AppRoute.Onboarding,
            )
        }
    }

    private fun copy(
        route: AppRoute = this.route,
        isSignedIn: Boolean = this.isSignedIn,
        lastDevice: TVDevice? = this.lastDevice,
        isOnboardingComplete: Boolean = this.isOnboardingComplete,
        access: AccessGate = this.access,
        pairingOrigin: AppRoute = this.pairingOrigin,
    ): AppFlow = AppFlow(route, isSignedIn, lastDevice, isOnboardingComplete, access, pairingOrigin)

    override fun equals(other: Any?): Boolean =
        other is AppFlow &&
            other.route == route &&
            other.isSignedIn == isSignedIn &&
            other.lastDevice == lastDevice &&
            other.isOnboardingComplete == isOnboardingComplete &&
            other.access == access &&
            other.pairingOrigin == pairingOrigin

    override fun hashCode(): Int {
        var result = route.hashCode()
        result = 31 * result + isSignedIn.hashCode()
        result = 31 * result + (lastDevice?.hashCode() ?: 0)
        result = 31 * result + isOnboardingComplete.hashCode()
        result = 31 * result + access.hashCode()
        result = 31 * result + pairingOrigin.hashCode()
        return result
    }

    override fun toString(): String =
        "AppFlow(route: ${route.name}, signedIn: $isSignedIn, onboardingComplete: $isOnboardingComplete, access: $access)"

    private companion object {
        /** Where a launch or a sign-in lands. */
        fun home(isSignedIn: Boolean, lastDevice: TVDevice?, isOnboardingComplete: Boolean): AppRoute {
            if (!isSignedIn) return if (isOnboardingComplete) AppRoute.SignIn else AppRoute.Onboarding
            if (lastDevice != null) return AppRoute.Remote(lastDevice)
            return if (isOnboardingComplete) AppRoute.Setup else AppRoute.Onboarding
        }
    }
}

/** The route's name without the TV it carries: TV names and addresses never reach logs. */
val AppRoute.name: String
    get() = when (this) {
        AppRoute.Onboarding -> "onboarding"
        AppRoute.SignIn -> "signIn"
        AppRoute.Setup -> "setup"
        is AppRoute.Pairing -> "pairing"
        is AppRoute.Remote -> "remote"
        AppRoute.Paywall -> "paywall"
        AppRoute.CheckingAccess -> "checkingAccess"
    }

/**
 * The key of the route's screen state (its ViewModels in [RouteStores]): the route's [name], with
 * the TV's id for pairing and the remote, so another TV's screen starts afresh. Never logged.
 */
val AppRoute.stateKey: String
    get() = when (this) {
        is AppRoute.Pairing -> "$name:${device.id}"
        is AppRoute.Remote -> "$name:${device.id}"
        else -> name
    }
