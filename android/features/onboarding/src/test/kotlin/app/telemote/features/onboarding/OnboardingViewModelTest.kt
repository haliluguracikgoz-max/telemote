package app.telemote.features.onboarding

import app.cash.turbine.test
import app.telemote.core.TVProtocol
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether the user is signed in, as the app's session would answer. */
private class SignInFlag(var isSignedIn: Boolean)

/** Whether the app must still ask for local network access, as the device would answer. */
private class AccessFlag(var needsRequest: Boolean = true) {
    var reads = 0
        private set

    fun read(): Boolean {
        reads += 1
        return needsRequest
    }
}

private fun makeModel(
    store: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(),
    signedIn: SignInFlag,
    isDemoAvailable: Boolean = true,
    analyticsConsent: AnalyticsConsentPrompt = AnalyticsConsentPrompt.NotNeeded,
    access: AccessFlag = AccessFlag(),
): OnboardingViewModel = OnboardingViewModel(
    store = store,
    discovery = testDependencies(FakeDiscovery(), TimeSource.Monotonic, isDemoAvailable = isDemoAvailable),
    isSignedIn = { signedIn.isSignedIn },
    analyticsConsent = analyticsConsent,
    needsLocalNetworkRequest = access::read,
)

/** Port of the iOS suite "Onboarding flow". */
class OnboardingViewModelTest {
    @Test
    fun aFreshInstallStartsWithTheValueScreen() {
        val model = makeModel(signedIn = SignInFlag(false))
        assertEquals(OnboardingStep.Welcome, model.step.value)
        assertTrue(model.needsOnboarding.value)
    }

    @Test
    fun signedOutUsersSignInAfterTheValueScreen() {
        val store = InMemoryOnboardingProgressStore()
        val flag = SignInFlag(false)
        val model = makeModel(store, flag)
        model.continueFromWelcome()
        assertEquals(OnboardingStep.SignIn, model.step.value)
        assertTrue(store.progress.hasSeenWelcome)

        flag.isSignedIn = true
        model.signInCompleted()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)

        model.continueFromLocalNetwork()
        assertEquals(OnboardingStep.Discovery, model.step.value)
        assertTrue(store.progress.hasSeenLocalNetworkExplainer)
        assertFalse(store.progress.isCompleted)
    }

    @Test
    fun publishesEachStep() = runTest {
        val flag = SignInFlag(false)
        val model = makeModel(signedIn = flag)
        model.step.test {
            assertEquals(OnboardingStep.Welcome, awaitItem())
            model.continueFromWelcome()
            assertEquals(OnboardingStep.SignIn, awaitItem())
            flag.isSignedIn = true
            model.signInCompleted()
            assertEquals(OnboardingStep.LocalNetwork, awaitItem())
            model.continueFromLocalNetwork()
            assertEquals(OnboardingStep.Discovery, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun signedInUsersGoStraightToTheExplainer() {
        val model = makeModel(signedIn = SignInFlag(true))
        model.continueFromWelcome()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
    }

    @Test
    fun signInIsCheckedWhenTheValueScreenEnds() {
        val flag = SignInFlag(false)
        val model = makeModel(signedIn = flag)
        flag.isSignedIn = true
        model.continueFromWelcome()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
    }

    @Test
    fun aRelaunchResumesWhereTheUserLeft() {
        val afterWelcome = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome = true))
        assertEquals(OnboardingStep.SignIn, makeModel(afterWelcome, SignInFlag(false)).step.value)
        assertEquals(OnboardingStep.LocalNetwork, makeModel(afterWelcome, SignInFlag(true)).step.value)

        val afterExplainer = InMemoryOnboardingProgressStore(
            OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true),
        )
        assertEquals(OnboardingStep.Discovery, makeModel(afterExplainer, SignInFlag(true)).step.value)
    }

    @Test
    fun theFirstStepFollowsTheSavedProgress() {
        for (isSignedIn in listOf(false, true)) {
            val welcomed = OnboardingProgress(hasSeenWelcome = true)
            val explained = OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true)
            val afterWelcome = if (isSignedIn) OnboardingStep.LocalNetwork else OnboardingStep.SignIn
            val afterExplainer = if (isSignedIn) OnboardingStep.Discovery else OnboardingStep.SignIn
            assertEquals(OnboardingStep.Welcome, OnboardingViewModel.firstStep(OnboardingProgress(), isSignedIn))
            assertEquals(afterWelcome, OnboardingViewModel.firstStep(welcomed, isSignedIn))
            assertEquals(afterExplainer, OnboardingViewModel.firstStep(explained, isSignedIn))
        }
    }

    @Test
    fun buttonsOnlyActOnTheirOwnStep() {
        val store = InMemoryOnboardingProgressStore()
        val model = makeModel(store, SignInFlag(true))
        model.continueFromLocalNetwork()
        model.signInCompleted()
        assertEquals(OnboardingStep.Welcome, model.step.value)
        assertFalse(store.progress.hasSeenLocalNetworkExplainer)

        model.continueFromWelcome()
        model.continueFromWelcome()
        model.signInCompleted()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
    }

    @Test
    fun completingSavesOnce() = runTest {
        val store = InMemoryOnboardingProgressStore(
            OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true),
        )
        val model = makeModel(store, SignInFlag(true))
        model.needsOnboarding.test {
            assertTrue(awaitItem())
            model.complete()
            assertFalse(awaitItem())
            model.complete()
            expectNoEvents()
        }
        assertTrue(store.progress.isCompleted)
        assertFalse(makeModel(store, SignInFlag(true)).needsOnboarding.value)
    }

    @Test
    fun theValueScreenNamesOnlyWhatWorks() {
        val full = WelcomeContent.of(Samples.phaseOneProtocols, isDemoAvailable = true)
        assertEquals(
            listOf(WelcomeHighlight.SupportedBrands, WelcomeHighlight.AutomaticDiscovery, WelcomeHighlight.DemoTv, WelcomeHighlight.Privacy),
            full.highlights,
        )
        assertEquals(listOf("Samsung", "LG", "Roku", "Android TV", "Google TV"), full.brandNames)

        val noDemo = WelcomeContent.of(setOf(TVProtocol.LgWebOs, TVProtocol.SamsungTizen), isDemoAvailable = false)
        assertEquals(
            listOf(WelcomeHighlight.SupportedBrands, WelcomeHighlight.AutomaticDiscovery, WelcomeHighlight.Privacy),
            noDemo.highlights,
        )
        assertEquals(listOf("Samsung", "LG"), noDemo.brandNames)

        val nothing = WelcomeContent.of(setOf(TVProtocol.Demo, TVProtocol.Dlna), isDemoAvailable = true)
        assertEquals(
            listOf(WelcomeHighlight.AutomaticDiscovery, WelcomeHighlight.DemoTv, WelcomeHighlight.Privacy),
            nothing.highlights,
        )
        assertTrue(nothing.brandNames.isEmpty())
    }

    @Test
    fun theModelOffersTheSameValueScreen() {
        val model = makeModel(signedIn = SignInFlag(true), isDemoAvailable = false)
        assertEquals(WelcomeContent.of(Samples.phaseOneProtocols, isDemoAvailable = false), model.welcome)
    }
}

/** The explainer only where Android asks for "Nearby devices" access (Android 17 and later). */
class OnboardingLocalNetworkStepTest {
    @Test
    fun skipsTheExplainerWhereNothingIsAsked() {
        val store = InMemoryOnboardingProgressStore()
        val model = makeModel(store, SignInFlag(true), access = AccessFlag(needsRequest = false))
        model.continueFromWelcome()
        assertEquals(OnboardingStep.Discovery, model.step.value)
        assertTrue(store.progress.hasSeenLocalNetworkExplainer)
    }

    @Test
    fun skipsTheExplainerAfterSignInWhereNothingIsAsked() {
        val flag = SignInFlag(false)
        val model = makeModel(signedIn = flag, access = AccessFlag(needsRequest = false))
        model.continueFromWelcome()
        assertEquals(OnboardingStep.SignIn, model.step.value)
        flag.isSignedIn = true
        model.signInCompleted()
        assertEquals(OnboardingStep.Discovery, model.step.value)
    }

    @Test
    fun aRelaunchSkipsTheExplainerOnceAccessWasGranted() {
        // The user allowed access from the system dialog, then the app was closed before the list.
        val store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome = true))
        val model = makeModel(store, SignInFlag(true), access = AccessFlag(needsRequest = false))
        assertEquals(OnboardingStep.Discovery, model.step.value)
        assertTrue(store.progress.hasSeenLocalNetworkExplainer)
    }

    @Test
    fun theConsentStepStillComesFirst() {
        val consent = FakeConsent(isNeeded = true)
        val model = makeModel(
            signedIn = SignInFlag(true),
            analyticsConsent = consent.prompt,
            access = AccessFlag(needsRequest = false),
        )
        model.continueFromWelcome()
        assertEquals(OnboardingStep.AnalyticsConsent, model.step.value)
        model.answerAnalyticsConsent(isAllowed = false)
        assertEquals(OnboardingStep.Discovery, model.step.value)
    }

    @Test
    fun accessIsReadOnlyWhenTheFlowReachesTheExplainer() {
        val access = AccessFlag(needsRequest = true)
        val model = makeModel(signedIn = SignInFlag(false), access = access)
        model.continueFromWelcome()
        assertEquals(OnboardingStep.SignIn, model.step.value)
        assertEquals(0, access.reads)
    }

    @Test
    fun theExplainerShowsWhileAccessIsNeeded() {
        val store = InMemoryOnboardingProgressStore()
        val model = makeModel(store, SignInFlag(true), access = AccessFlag(needsRequest = true))
        model.continueFromWelcome()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
        assertFalse(store.progress.hasSeenLocalNetworkExplainer)
    }
}

/**
 * A consent store as the consent step sees it: asked until an answer is stored, unless it is a store
 * that keeps saying it needs one.
 */
private class FakeConsent(var isNeeded: Boolean, private val keepsAsking: Boolean = false) {
    val answers = mutableListOf<Boolean>()
    var reads = 0
        private set

    val prompt = AnalyticsConsentPrompt(
        isNeeded = {
            reads += 1
            isNeeded
        },
        record = { isAllowed ->
            answers += isAllowed
            if (!keepsAsking) isNeeded = false
        },
    )
}

/** Port of the iOS suite "Onboarding: usage and diagnostics consent" (without Apple Ads measurement). */
class AnalyticsConsentTest {
    private fun model(
        store: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(),
        signedIn: SignInFlag,
        consent: FakeConsent,
    ) = makeModel(store, signedIn, analyticsConsent = consent.prompt)

    @Test
    fun everyStorefrontIsAskedRightAfterSignIn() {
        val session = SignInFlag(false)
        val consent = FakeConsent(isNeeded = true)
        val model = model(signedIn = session, consent = consent)
        model.continueFromWelcome()
        assertEquals(OnboardingStep.SignIn, model.step.value)
        assertEquals(0, consent.reads)

        session.isSignedIn = true
        model.signInCompleted()
        assertEquals(OnboardingStep.AnalyticsConsent, model.step.value)
        assertTrue(consent.answers.isEmpty())

        model.answerAnalyticsConsent(isAllowed = true)
        assertEquals(listOf(true), consent.answers)
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
    }

    @Test
    fun bothAnswersAreStoredAndGoOnTheSameWay() {
        for (isAllowed in listOf(true, false)) {
            val consent = FakeConsent(isNeeded = true)
            val model = model(signedIn = SignInFlag(true), consent = consent)
            model.continueFromWelcome()
            model.answerAnalyticsConsent(isAllowed)
            assertEquals(listOf(isAllowed), consent.answers)
            assertEquals(OnboardingStep.LocalNetwork, model.step.value)
        }
    }

    @Test
    fun nothingIsRecordedBeforeTheAnswer() {
        val store = InMemoryOnboardingProgressStore()
        val consent = FakeConsent(isNeeded = true)
        val model = model(store, SignInFlag(true), consent)
        model.continueFromWelcome()
        assertEquals(OnboardingStep.AnalyticsConsent, model.step.value)

        // The app is closed on the step without an answer, then opened again.
        val relaunched = model(store, SignInFlag(true), consent)
        assertEquals(OnboardingStep.AnalyticsConsent, relaunched.step.value)
        assertTrue(consent.answers.isEmpty())
        assertTrue(consent.isNeeded)
    }

    @Test
    fun noStepOnceTheUserAnswered() {
        val consent = FakeConsent(isNeeded = false)
        val model = model(signedIn = SignInFlag(true), consent = consent)
        model.continueFromWelcome()
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
        assertTrue(consent.answers.isEmpty())
    }

    @Test
    fun anAnswerCountsOnlyOnItsOwnStep() {
        val consent = FakeConsent(isNeeded = true)
        val model = model(signedIn = SignInFlag(true), consent = consent)
        model.answerAnalyticsConsent(isAllowed = true)
        assertEquals(OnboardingStep.Welcome, model.step.value)
        model.continueFromWelcome()
        model.answerAnalyticsConsent(isAllowed = false)
        model.answerAnalyticsConsent(isAllowed = true)
        assertEquals(listOf(false), consent.answers)
    }

    @Test
    fun storesThatKeepAskingDoNotHoldTheFlow() {
        val consent = FakeConsent(isNeeded = true, keepsAsking = true)
        val model = model(signedIn = SignInFlag(true), consent = consent)
        model.continueFromWelcome()
        model.answerAnalyticsConsent(isAllowed = false)
        assertEquals(OnboardingStep.LocalNetwork, model.step.value)
    }

    @Test
    fun aRelaunchBeforeAnsweringAsksAgain() {
        val store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome = true))
        val consent = FakeConsent(isNeeded = true)
        assertEquals(OnboardingStep.AnalyticsConsent, model(store, SignInFlag(true), consent).step.value)
        val second = model(store, SignInFlag(true), consent)
        assertEquals(OnboardingStep.AnalyticsConsent, second.step.value)
        second.answerAnalyticsConsent(isAllowed = true)
        assertEquals(OnboardingStep.LocalNetwork, model(store, SignInFlag(true), consent).step.value)
    }

    @Test
    fun aRelaunchPastTheExplainerNeverAsks() {
        val store = InMemoryOnboardingProgressStore(
            OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true),
        )
        val consent = FakeConsent(isNeeded = true)
        assertEquals(OnboardingStep.Discovery, model(store, SignInFlag(true), consent).step.value)
        assertEquals(0, consent.reads)
    }

    @Test
    fun signedOutLaunchesDoNotAskYet() {
        val store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome = true))
        val consent = FakeConsent(isNeeded = true)
        assertEquals(OnboardingStep.SignIn, model(store, SignInFlag(false), consent).step.value)
        assertEquals(0, consent.reads)
    }

    @Test
    fun theStepComesAfterSignInAndBeforeTheExplainer() {
        val welcomed = OnboardingProgress(hasSeenWelcome = true)
        val pastExplainer = OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true)
        assertEquals(
            OnboardingStep.AnalyticsConsent,
            OnboardingViewModel.firstStep(welcomed, isSignedIn = true, needsAnalyticsConsent = true),
        )
        assertEquals(OnboardingStep.SignIn, OnboardingViewModel.firstStep(welcomed, isSignedIn = false, needsAnalyticsConsent = true))
        assertEquals(
            OnboardingStep.Discovery,
            OnboardingViewModel.firstStep(pastExplainer, isSignedIn = true, needsAnalyticsConsent = true),
        )
    }
}
