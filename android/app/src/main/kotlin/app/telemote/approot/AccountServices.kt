package app.telemote.approot

import android.app.Activity
import android.content.Context
import app.telemote.backend.BackendUser
import app.telemote.backend.ServerTimeObservation
import app.telemote.entitlements.AccessService
import app.telemote.entitlements.FileAccessCache
import app.telemote.entitlements.FreeWindow
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.RevenueCatStore
import app.telemote.entitlements.ServerTimeSample
import app.telemote.entitlements.StorePurchaseProvider
import app.telemote.entitlements.SystemAccessClock
import app.telemote.entitlements.UnavailablePurchases
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * The store and the signed-in account's access (ADR 0002), one pair per process. They are made once the
 * stored session is known, so RevenueCat is configured with the backend user id at launch, never
 * anonymously, and the access service starts from the account's cache.
 */
class AccountServices(val purchases: PurchaseProviding, val access: AccessService)

/** How the app builds its store and access service: a port of the iOS `PurchaseServices`. */
object PurchaseServices {
    /** The access service's cache, under `noBackupFilesDir`: the decision and the server clock, no personal data. */
    const val ACCESS_CACHE_FILE: String = "telemote/access-cache.json"

    /**
     * The purchase provider for this process:
     * - A usable RevenueCat key (`goog_`, or a Test Store key in debug builds): [StorePurchaseProvider]
     *   over RevenueCat, configured with [appUserId] now, or at the first sign-in when nobody is signed in
     *   (decision 4). While nobody is signed in, nothing reaches RevenueCat.
     * - No usable key (`TELEMOTE_REVENUECAT_ANDROID_KEY` unset): [UnavailablePurchases], so the paywall
     *   says purchases are unavailable and the app runs on.
     *
     * @param activity the activity on screen, for Google Play's purchase sheet.
     */
    fun make(
        context: Context,
        apiKey: String?,
        allowsTestStore: Boolean,
        appUserId: String?,
        activity: () -> Activity?,
    ): PurchaseProviding {
        val key = RevenueCatStore.usableApiKey(apiKey, allowsTestStore) ?: return UnavailablePurchases()
        return StorePurchaseProvider(sdk = RevenueCatStore(context, key, activity), signedInUserId = appUserId)
    }

    /** The app's access service, with its cache in [cacheFile] and the device's clocks. Call `start()` on it next. */
    fun makeAccessService(
        purchases: PurchaseProviding,
        cacheFile: File,
        signedInUserId: String?,
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
    ): AccessService = AccessService(
        purchases = purchases,
        cache = FileAccessCache(cacheFile),
        clock = SystemAccessClock(),
        signedInUserId = signedInUserId,
        scope = scope,
        dispatcher = dispatcher,
    )
}

/** The account's free window as the backend reports it (`firstLoginAt`, `trialEndsAt`); null before the backend sent it. */
val BackendUser.freeWindow: FreeWindow?
    get() = trialEndsAt?.let { FreeWindow(startsAt = firstLoginAt, endsAt = it) }

/** The server clock of one backend response. */
val ServerTimeObservation.sample: ServerTimeSample
    get() = ServerTimeSample(serverTime = serverTime, receivedAt = receivedAt)

/**
 * Starts the signed-in account's access after a sign-in: its free window, the server clock and the
 * purchases linked to its id.
 */
suspend fun AccessService.signIn(user: BackendUser, serverTime: ServerTimeObservation?) {
    signIn(user.id, user.freeWindow, serverTime?.sample)
}

/**
 * Takes the account's latest values: from a backend response (`SessionChange.Synced`), or at launch from
 * the stored session, so the free window is known offline. Values of another account are ignored.
 */
suspend fun AccessService.sync(user: BackendUser, serverTime: ServerTimeObservation?) {
    updateAccount(user.id, user.freeWindow, serverTime?.sample)
}
