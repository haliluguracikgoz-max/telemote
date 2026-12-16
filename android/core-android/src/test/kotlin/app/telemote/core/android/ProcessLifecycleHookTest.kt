package app.telemote.core.android

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.telemote.core.ConnectionState
import app.telemote.core.SessionManager
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakeTVController
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The process lifecycle hook, on a lifecycle the test moves (the test thread is the main thread). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProcessLifecycleHookTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun eventsArriveOneAtATimeInOrder() = runTest {
        val events = mutableListOf<String>()
        val hook = ProcessLifecycleHook(
            backgroundScope,
            onForeground = { events += "foreground" },
            onBackground = { events += "background" },
        )
        val owner = Owner()
        owner.registry.addObserver(hook)
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.CREATED
        owner.registry.currentState = Lifecycle.State.RESUMED
        owner.registry.currentState = Lifecycle.State.CREATED
        runCurrent()
        assertEquals(listOf("foreground", "background", "foreground", "background"), events)
    }

    @Test
    fun aFailedEventNeverStopsTheNext() = runTest {
        val events = mutableListOf<String>()
        var fails = true
        val hook = ProcessLifecycleHook(
            backgroundScope,
            onForeground = {
                if (fails) {
                    fails = false
                    error("The first foreground fails")
                }
                events += "foreground"
            },
            onBackground = { events += "background" },
        )
        val owner = Owner()
        owner.registry.addObserver(hook)
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.CREATED
        owner.registry.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertEquals(listOf("background", "foreground"), events)
    }

    /** What :app wires: the background closes the session after its timeout, the foreground reconnects. */
    @Test
    fun theHookDrivesTheSessionManager() = runTest {
        val factory = FakeFactory()
        val fake = FakeTVController(sampleDevice())
        factory.register(fake)
        val manager = SessionManager(
            factory = factory,
            killSwitches = FakeKillSwitches(),
            scope = backgroundScope,
            timeSource = testScheduler.timeSource,
        )
        val owner = Owner()
        ProcessLifecycleHook.attach(manager, backgroundScope, owner.lifecycle)
        owner.registry.currentState = Lifecycle.State.RESUMED
        manager.connect(fake.device)

        owner.registry.currentState = Lifecycle.State.CREATED
        runCurrent()
        advanceTimeBy(SessionManager.Configuration().backgroundTimeout + 1.seconds)
        manager.state.first { it.connection == ConnectionState.Disconnected }

        owner.registry.currentState = Lifecycle.State.STARTED
        manager.state.first { it.isConnected }
        assertEquals(2, fake.connects.value)
    }
}
