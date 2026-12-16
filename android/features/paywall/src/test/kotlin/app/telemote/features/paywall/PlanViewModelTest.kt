@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.paywall

import app.cash.turbine.test
import app.telemote.entitlements.AccessState
import app.telemote.entitlements.AccessStatus
import app.telemote.entitlements.FreeTimeLeft
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.PurchaseException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The plan section's logic: a port of the iOS `SettingsPlanTests`. */
class PlanViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val source = MutableStateFlow(AccessStatus())
    private val store = StoreRecorder()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun makeModel(hasPlan: Boolean = true, hasStore: Boolean = true): PlanViewModel =
        PlanViewModel(access = if (hasPlan) source else null, actions = if (hasStore) store.actions() else null)

    private fun setSource(state: AccessState, premium: PremiumStatus? = null, remaining: Duration? = null) {
        source.value = AccessStatus(state = state, freeTimeRemaining = remaining, premium = premium)
    }

    @Test
    fun withoutAPlanSourceTheSectionIsHidden() = runTest(dispatcher) {
        val model = makeModel(hasPlan = false)
        runCurrent()
        val state = model.state.value
        assertNull(state.plan)
        assertFalse(state.canSubscribe)
        assertFalse(state.showsRestore)
        assertFalse(state.canManageSubscription)
    }

    @Test
    fun theAccessStateBecomesThePlanShown() = runTest(dispatcher) {
        for (planCase in PLAN_CASES) {
            setSource(planCase.state, planCase.premium, planCase.remaining)
            val model = makeModel()
            runCurrent()
            assertEquals("${planCase.state} -> ${planCase.expected}", planCase.expected, model.state.value.plan)
        }
    }

    @Test
    fun thePlanFollowsTheAccessService() = runTest(dispatcher) {
        val model = makeModel()
        model.state.test {
            assertEquals(PlanStatus.Checking, awaitItem().plan)
            setSource(AccessState.InFreeWindow(WINDOW_END), remaining = 600.seconds)
            assertEquals(PlanStatus.FreeWindow(FreeTimeLeft.Minutes(10)), awaitItem().plan)
            setSource(AccessState.Subscribed, premium = PremiumStatus(true, PERIOD_END, willRenew = true))
            assertEquals(
                PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true)),
                awaitItem().plan,
            )
        }
    }

    @Test
    fun eachStateOffersItsStoreActions() = runTest(dispatcher) {
        for (actionCase in ACTION_CASES) {
            setSource(actionCase.state)
            val model = makeModel()
            runCurrent()
            val state = model.state.value
            val name = actionCase.state.toString()
            assertEquals(name, actionCase.canSubscribe, state.canSubscribe)
            assertEquals(name, actionCase.showsRestore, state.showsRestore)
            assertEquals(name, actionCase.showsRestore, state.canRestore)
            assertEquals(name, actionCase.canManage, state.canManageSubscription)
        }
    }

    @Test
    fun withoutStoreActionsOnlyTheStatusShows() = runTest(dispatcher) {
        setSource(AccessState.Locked(LockReason.FreeWindowEnded))
        val model = makeModel(hasStore = false)
        runCurrent()
        val state = model.state.value
        assertEquals(PlanStatus.Locked(LockReason.FreeWindowEnded), state.plan)
        assertFalse(state.canSubscribe)
        assertFalse(state.showsRestore)
        assertFalse(state.canManageSubscription)
    }

    @Test
    fun subscribeOpensThePaywall() = runTest(dispatcher) {
        setSource(AccessState.InFreeWindow(WINDOW_END))
        val model = makeModel()
        model.subscribe()
        assertEquals(1, store.paywallOpens)
        setSource(AccessState.Subscribed)
        model.subscribe()
        assertEquals(1, store.paywallOpens)
    }

    @Test
    fun aRestoreReportsWhatItFound() = runTest(dispatcher) {
        for (foundSubscription in listOf(true, false)) {
            val recorder = StoreRecorder()
            val expected = if (foundSubscription) PlanMessage.Restored else PlanMessage.NothingToRestore
            setSource(AccessState.Locked(LockReason.FreeWindowEnded))
            recorder.restoreStatus = if (foundSubscription) ACTIVE else PremiumStatus.inactive()
            val model = PlanViewModel(source, recorder.actions())
            model.restorePurchases()
            runCurrent()
            assertEquals("found: $foundSubscription", 1, recorder.restoreCalls)
            assertEquals("found: $foundSubscription", expected, model.state.value.message)
            assertFalse("found: $foundSubscription", model.state.value.isRestoring)
        }
    }

    @Test
    fun aFailedRestoreIsExplained() = runTest(dispatcher) {
        for (error in listOf(PurchaseError.Network, PurchaseError.OwnedByAnotherAccount, PurchaseError.Unavailable)) {
            setSource(AccessState.Locked(LockReason.FreeWindowEnded))
            store.restoreError = PurchaseException(error)
            val model = makeModel()
            model.restorePurchases()
            runCurrent()
            assertEquals(error.name, PlanMessage.Failed(error), model.state.value.message)
        }
    }

    @Test
    fun otherErrorsAreUnknownAndCancellationIsQuiet() = runTest(dispatcher) {
        setSource(AccessState.InFreeWindow(WINDOW_END))
        val model = makeModel()
        store.restoreError = IllegalStateException("unrelated")
        model.restorePurchases()
        runCurrent()
        assertEquals(PlanMessage.Failed(PurchaseError.Unknown), model.state.value.message)
        store.restoreError = CancellationException("cancelled")
        model.restorePurchases()
        runCurrent()
        assertNull(model.state.value.message)
        assertFalse(model.state.value.isRestoring)
    }

    @Test
    fun oneRestoreRunsAtATime() = runTest(dispatcher) {
        setSource(AccessState.Locked(LockReason.FreeWindowEnded))
        store.restoreStatus = ACTIVE
        val gate = CompletableDeferred<Unit>()
        store.restoreGate = gate
        val model = makeModel()
        model.restorePurchases()
        runCurrent()
        assertTrue(model.state.value.isRestoring)
        assertFalse(model.state.value.canRestore)
        model.restorePurchases()
        runCurrent()
        assertEquals(1, store.restoreCalls)
        gate.complete(Unit)
        runCurrent()
        assertFalse(model.state.value.isRestoring)
        assertEquals(PlanMessage.Restored, model.state.value.message)
    }

    @Test
    fun manageSubscriptionOpensGooglePlay() = runTest(dispatcher) {
        setSource(AccessState.Subscribed)
        val model = makeModel()
        model.manageSubscription()
        runCurrent()
        assertEquals(1, store.manageCalls)
        assertNull(model.state.value.message)
        store.manageError = PurchaseException(PurchaseError.Unavailable)
        model.manageSubscription()
        runCurrent()
        assertEquals(2, store.manageCalls)
        assertEquals(PlanMessage.Failed(PurchaseError.Unavailable), model.state.value.message)
        model.dismissMessage()
        runCurrent()
        assertNull(model.state.value.message)
    }

    @Test
    fun manageSubscriptionNeedsAnActiveSubscription() = runTest(dispatcher) {
        setSource(AccessState.Locked(LockReason.SubscriptionEnded))
        val model = makeModel()
        model.manageSubscription()
        runCurrent()
        assertEquals(0, store.manageCalls)
    }

    @Test
    fun aNewActionClearsTheLastMessage() = runTest(dispatcher) {
        setSource(AccessState.Locked(LockReason.FreeWindowEnded))
        store.restoreError = PurchaseException(PurchaseError.Network)
        val model = makeModel()
        model.restorePurchases()
        runCurrent()
        assertEquals(PlanMessage.Failed(PurchaseError.Network), model.state.value.message)
        model.subscribe()
        runCurrent()
        assertNull(model.state.value.message)
        assertEquals(1, store.paywallOpens)
    }

    /** The store actions, recording each call. */
    private class StoreRecorder {
        var paywallOpens = 0
        var restoreCalls = 0
        var manageCalls = 0
        var restoreStatus: PremiumStatus = PremiumStatus.inactive()
        var restoreError: Exception? = null
        var restoreGate: CompletableDeferred<Unit>? = null
        var manageError: Exception? = null

        fun actions(): SubscriptionActions = SubscriptionActions(
            openPaywall = { paywallOpens += 1 },
            restorePurchases = {
                restoreCalls += 1
                restoreGate?.await()
                restoreError?.let { throw it }
                restoreStatus
            },
            manageSubscription = {
                manageCalls += 1
                manageError?.let { throw it }
            },
        )
    }

    /** One access state and what the plan section shows for it. */
    private data class PlanCase(
        val state: AccessState,
        val premium: PremiumStatus?,
        val remaining: Duration?,
        val expected: PlanStatus,
    )

    /** One access state and the store actions the plan section offers for it. */
    private data class ActionCase(
        val state: AccessState,
        val canSubscribe: Boolean,
        val showsRestore: Boolean,
        val canManage: Boolean,
    )

    private companion object {
        val PERIOD_END: Instant = Instant.ofEpochSecond(1_830_000_000)
        val WINDOW_END: Instant = Instant.ofEpochSecond(1_800_086_400)
        val ACTIVE = PremiumStatus(isActive = true, expiresAt = PERIOD_END, willRenew = true)

        val PLAN_CASES = listOf(
            PlanCase(AccessState.Unknown, null, null, PlanStatus.Checking),
            PlanCase(
                AccessState.InFreeWindow(WINDOW_END),
                null,
                5.hours + 2.minutes,
                PlanStatus.FreeWindow(FreeTimeLeft.Hours(5)),
            ),
            PlanCase(
                AccessState.InFreeWindow(WINDOW_END),
                null,
                90.seconds,
                PlanStatus.FreeWindow(FreeTimeLeft.Minutes(2)),
            ),
            PlanCase(AccessState.InFreeWindow(WINDOW_END), null, null, PlanStatus.FreeWindow(null)),
            PlanCase(
                AccessState.Subscribed,
                PremiumStatus(isActive = true, expiresAt = PERIOD_END, willRenew = true),
                null,
                PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true)),
            ),
            PlanCase(
                AccessState.Subscribed,
                PremiumStatus(isActive = true, expiresAt = PERIOD_END, willRenew = true, hasBillingIssue = true),
                null,
                PlanStatus.Subscribed(
                    SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true, hasBillingIssue = true),
                ),
            ),
            PlanCase(
                AccessState.Subscribed,
                PremiumStatus(isActive = true, expiresAt = PERIOD_END, willRenew = false),
                null,
                PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = false)),
            ),
            PlanCase(AccessState.Subscribed, null, null, PlanStatus.Subscribed(SubscriptionDetails())),
            PlanCase(
                AccessState.Locked(LockReason.FreeWindowEnded),
                null,
                null,
                PlanStatus.Locked(LockReason.FreeWindowEnded),
            ),
            PlanCase(
                AccessState.Locked(LockReason.SubscriptionEnded),
                PremiumStatus.inactive(),
                null,
                PlanStatus.Locked(LockReason.SubscriptionEnded),
            ),
        )

        val ACTION_CASES = listOf(
            ActionCase(AccessState.Unknown, canSubscribe = false, showsRestore = true, canManage = false),
            ActionCase(
                AccessState.InFreeWindow(WINDOW_END),
                canSubscribe = true,
                showsRestore = true,
                canManage = false,
            ),
            ActionCase(AccessState.Subscribed, canSubscribe = false, showsRestore = false, canManage = true),
            ActionCase(
                AccessState.Locked(LockReason.FreeWindowEnded),
                canSubscribe = true,
                showsRestore = true,
                canManage = false,
            ),
        )
    }
}
