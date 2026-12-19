package app.telemote.features.onboarding.discovery

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.onboarding.FakeDiscovery
import app.telemote.features.onboarding.make
import app.telemote.features.onboarding.testDependencies
import kotlin.time.TimeSource
import org.junit.rules.ExternalResource

/** The discovery screen on a discovery service the test drives. Goes inside the Compose rule. */
class DiscoveryScreenRule(private val compose: ComposeContentTestRule) : ExternalResource() {
    val discovery = FakeDiscovery()
    val haptics = RecordingHaptics()
    val helpRequests = mutableListOf<DiscoveryHelpRequest>()
    private val store = ViewModelStore()

    override fun after() {
        store.clear()
    }

    /** [setContent] shows the screen: the Compose rule's, unless the test restores its state. */
    fun show(setContent: (@Composable () -> Unit) -> Unit = compose::setContent) {
        val model = store.make(DiscoveryListViewModel::class) {
            DiscoveryListViewModel(testDependencies(discovery, TimeSource.Monotonic))
        }
        setContent {
            TelemoteTheme(darkTheme = false, haptics = haptics) {
                DiscoveryListScreen(
                    viewModel = model,
                    onSelectTV = {},
                    onNeedHelp = { helpRequests += it },
                    onTryDemo = {},
                    openSettings = {},
                )
            }
        }
        compose.waitForIdle()
    }

    fun send(update: DiscoveryUpdate) {
        compose.runOnIdle { discovery.send(update) }
        compose.waitForIdle()
    }

    /** Scrolls to the element and taps it. */
    fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** Opens the manual entry sheet, types [address] and has it checked. */
    fun check(address: String) {
        tap("discovery.list.manualIP")
        compose.onNodeWithTag("discovery.manual.field").performTextInput(address)
        tap("discovery.manual.connect")
    }
}
