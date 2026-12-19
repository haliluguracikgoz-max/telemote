package app.telemote.features.onboarding.discovery

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.telemote.core.TVProtocol
import app.telemote.designsystem.HapticPattern
import app.telemote.features.onboarding.Samples
import app.telemote.features.onboarding.TalkBack
import app.telemote.l10n.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A TV that is on the network but does not respond (#28, #48): the steps to restart it while no other TV
 * was found, its card below the TVs that were found, and the same advice for its typed address.
 */
@RunWith(RobolectricTestRunner::class)
class UnresponsiveTVScreenTest {
    @get:Rule(order = 0)
    val compose = createComposeRule()

    @get:Rule(order = 1)
    val screen = DiscoveryScreenRule(compose)

    private val samsung = Samples.unresponsiveSamsung
    private val den = Samples.unresponsiveDen

    @Test
    fun withoutAnotherTVTheScreenSaysHowToRestartIt() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))

        assertHeader(
            string(R.string.discovery_not_responding_title),
            string(R.string.discovery_not_responding_body_brand, "Samsung"),
        )
        assertSteps(inCard = "discovery.list.restartSteps", R.string.discovery_not_responding_step_wait)
        // The search goes on. The tips are for a TV that is not on the network.
        compose.onNodeWithTag("discovery.list.searching").assertExists()
        compose.onNodeWithTag("discovery.list.tips").assertDoesNotExist()
        compose.onNodeWithTag("discovery.list.tv").assertDoesNotExist()
        compose.onNodeWithTag("discovery.list.unresponsiveTV").assertDoesNotExist()
        for (tag in listOf("discovery.list.manualIP", "discovery.list.help", "discovery.list.demo")) {
            compose.onNodeWithTag(tag).assertExists()
        }
    }

    @Test
    fun aSavedTVIsCalledByItsName() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(den)))
        assertHeader(
            string(R.string.discovery_not_responding_title),
            string(R.string.discovery_not_responding_body_name, "Den"),
        )
    }

    @Test
    fun aBrandThatSaysTVIsNotFollowedByTVAgain() {
        screen.show()
        screen.send(
            DiscoveryUpdate.Unresponsive(listOf(UnresponsiveTV("uuid:android-1", TVProtocol.AndroidTvRemote, "192.168.1.50"))),
        )
        assertHeader(
            string(R.string.discovery_not_responding_title),
            string(R.string.discovery_not_responding_body_name, "Android TV"),
        )
    }

    @Test
    fun belowOtherTVsItHasACardOfItsOwn() {
        screen.show()
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        screen.send(DiscoveryUpdate.Unresponsive(listOf(den)))

        assertHeader(string(R.string.discovery_found_title), string(R.string.discovery_found_body))
        val card = compose.onNodeWithTag("discovery.list.unresponsiveTV")
        card.assertTextEquals("Den", "Samsung", string(R.string.discovery_not_responding_status))
        // Connecting to it would fail: it is no button like the TVs above it.
        card.assertHasNoClickAction()
        assertTrue(bounds("discovery.list.tv").bottom < bounds("discovery.list.unresponsiveTV").top)
        assertSteps(inCard = null, R.string.discovery_not_responding_step_wait)
        compose.onNodeWithTag("discovery.list.restartSteps").assertDoesNotExist()
    }

    @Test
    fun theCardOfATVThatWasNeverSavedNamesTheBrandOnce() {
        screen.show()
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        compose.onNodeWithTag("discovery.list.unresponsiveTV")
            .assertTextEquals("Samsung", string(R.string.discovery_not_responding_status))
    }

    @Test
    fun theCardAsksForHelpWithItsTVAndTheFooterWithTheMissingOne() {
        screen.show()
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        screen.send(DiscoveryUpdate.Unresponsive(listOf(den)))

        screen.tap("discovery.list.unresponsiveTV.help")
        screen.tap("discovery.list.help")

        assertEquals(
            listOf(helpWith(den), DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound)),
            screen.helpRequests,
        )
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.KeyPress), screen.haptics.played)
    }

    @Test
    fun aSecondTVHasItsCardBelowTheSteps() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung, den)))

        // The header and the steps below it are about the first one.
        assertHeader(
            string(R.string.discovery_not_responding_title),
            string(R.string.discovery_not_responding_body_brand, "Samsung"),
        )
        compose.onAllNodesWithTag("discovery.list.unresponsiveTV").assertCountEquals(1)
        compose.onNodeWithTag("discovery.list.unresponsiveTV")
            .assertTextEquals("Den", "Samsung", string(R.string.discovery_not_responding_status))
        assertTrue(bounds("discovery.list.restartSteps").bottom < bounds("discovery.list.unresponsiveTV").top)

        screen.tap("discovery.list.help")
        screen.tap("discovery.list.unresponsiveTV.help")
        assertEquals(listOf(helpWith(samsung), helpWith(den)), screen.helpRequests)
    }

    @Test
    fun theListReplacesTheStepsOnceTheTVAnswers() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        screen.send(DiscoveryUpdate.Unresponsive(emptyList()))
        // It restarts now: the steps stay.
        compose.onNodeWithTag("discovery.list.restartSteps").assertExists()

        screen.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertHeader(string(R.string.discovery_found_title), string(R.string.discovery_found_body))
        compose.onAllNodesWithTag("discovery.list.tv").assertCountEquals(1)
        for (tag in listOf("discovery.list.restartSteps", "discovery.list.unresponsiveTV")) {
            compose.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    @Test
    fun onceTheSearchIsOverItCanStartAgain() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        compose.onNodeWithTag("discovery.list.searchAgain").assertDoesNotExist()

        compose.runOnIdle { screen.discovery.finishScan() }
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.list.searching").assertDoesNotExist()
        compose.onNodeWithTag("discovery.list.restartSteps").assertExists()

        screen.tap("discovery.list.searchAgain")
        assertEquals(2, screen.discovery.scanCount)
        assertHeader(string(R.string.discovery_searching_title), string(R.string.discovery_searching_body))
    }

    // Manual entry

    @Test
    fun itsTypedAddressGetsTheSameStepsAndHelp() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        screen.check(samsung.host)

        assertTypedAddressNeedsARestart()
        assertEquals(listOf(HapticPattern.Error), screen.haptics.played.filter { it == HapticPattern.Error })

        screen.tap("toast.action")
        assertEquals(listOf(helpWith(samsung)), screen.helpRequests)
        compose.onNodeWithTag("discovery.manual.field").assertDoesNotExist()
    }

    /** Discovery needs a few seconds to tell that a TV does not respond. */
    @Test
    fun theStepsReplaceNoAnswerWithoutAnotherError() {
        screen.show()
        screen.check(samsung.host)
        compose.onNodeWithText(string(R.string.discovery_manual_not_found, samsung.host)).assertExists()

        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        compose.onNodeWithText(string(R.string.discovery_manual_not_found, samsung.host)).assertDoesNotExist()
        assertTypedAddressNeedsARestart()
        assertEquals(listOf(HapticPattern.Error), screen.haptics.played.filter { it == HapticPattern.Error })
    }

    // Helpers

    private fun string(id: Int, vararg args: Any): String =
        (RuntimeEnvironment.getApplication() as Context).getString(id, *args)

    private fun helpWith(tv: UnresponsiveTV) =
        DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotResponding, tv.tvProtocol, tv.device)

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun assertHeader(title: String, message: String) {
        compose.onNodeWithTag("discovery.list.header").assertTextEquals(title, message)
    }

    private fun assertTypedAddressNeedsARestart() {
        compose.onNodeWithText(string(R.string.discovery_manual_not_responding, samsung.host)).assertExists()
        assertSteps(inCard = "discovery.manual.restartSteps", R.string.discovery_manual_step_try_again)
    }

    /** Restart, then [waitStep], each read with its number. [inCard] is the tag of the card around them. */
    private fun assertSteps(inCard: String?, waitStep: Int) {
        for ((index, step) in listOf(R.string.discovery_not_responding_step_restart, waitStep).withIndex()) {
            val isStep = hasText("${index + 1}") and hasText(string(step))
            compose.onNode(if (inCard == null) isStep else isStep and hasAnyAncestor(hasTestTag(inCard))).assertExists()
        }
    }
}

/**
 * What TalkBack says by itself about a TV that does not respond: once, where the TV first shows. On a wide
 * screen the header keeps its size from phase to phase, so the size gives no sign that its text changed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w600dp-h1600dp-port-xhdpi")
class UnresponsiveTVTalkBackTest {
    @get:Rule(order = 0)
    val compose = createComposeRule()

    @get:Rule(order = 1)
    val screen = DiscoveryScreenRule(compose)

    private val samsung = Samples.unresponsiveSamsung
    private val den = Samples.unresponsiveDen
    private val talkBack by lazy { TalkBack(compose) }

    private val status get() = string(R.string.discovery_not_responding_status)
    private val samsungInHeader
        get() = header(R.string.discovery_not_responding_title, string(R.string.discovery_not_responding_body_brand, "Samsung"))
    private val found get() = header(R.string.discovery_found_title, string(R.string.discovery_found_body))

    @Test
    fun theHeaderSpeaksAboutItOnce() {
        show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        assertSaid(samsungInHeader)

        // It restarts, and is back without responding.
        screen.send(DiscoveryUpdate.Unresponsive(emptyList()))
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        assertSaid()

        // From the header to a card and back.
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertSaid(found)
        screen.send(DiscoveryUpdate.Devices(emptyList()))
        assertSaid()
    }

    @Test
    fun itsCardSpeaksAboutItOnce() {
        show()
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertSaid(found)

        screen.send(DiscoveryUpdate.Unresponsive(listOf(den)))
        assertSaid("Den, Samsung, $status")
        // Only the new one is news.
        screen.send(DiscoveryUpdate.Unresponsive(listOf(den, samsung)))
        assertSaid("Samsung, $status")
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg, Samples.roku)))
        assertSaid()
    }

    @Test
    fun behindTheManualEntrySheetItIsSilent() {
        show()
        screen.check(samsung.host)
        val help = string(R.string.discovery_action_help)
        assertSaid("${string(R.string.discovery_manual_not_found, samsung.host)}, $help")

        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung, den)))
        assertSaid("${string(R.string.discovery_manual_not_responding, samsung.host)}, $help")
        screen.tap("discovery.manual.cancel")
        assertSaid()
    }

    @Test
    fun aRotationRepeatsNothing() {
        val restoration = StateRestorationTester(compose)
        show(restoration::setContent)
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung, den)))
        assertEquals(setOf(samsungInHeader, "Den, Samsung, $status"), talkBack.announcements().toSet())

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("discovery.list.restartSteps").assertExists()
        assertSaid()
    }

    @Test
    fun theHeaderSpeaksAboutEveryOtherPhase() {
        show()
        screen.send(DiscoveryUpdate.Network(isAvailable = false))
        assertSaid(header(R.string.discovery_no_network_title, string(R.string.discovery_no_network_body)))
        screen.send(DiscoveryUpdate.Network(isAvailable = true))
        assertSaid(header(R.string.discovery_searching_title, string(R.string.discovery_searching_body)))
        compose.runOnIdle { screen.discovery.finishScan() }
        assertSaid(header(R.string.discovery_empty_title, string(R.string.discovery_empty_body)))
    }

    private fun string(id: Int, vararg args: Any): String =
        (RuntimeEnvironment.getApplication() as Context).getString(id, *args)

    private fun header(title: Int, message: String): String = "${string(title)}, $message"

    private fun show(setContent: ((@Composable () -> Unit) -> Unit)? = null) {
        talkBack
        if (setContent != null) screen.show(setContent) else screen.show()
        assertSaid(header(R.string.discovery_searching_title, string(R.string.discovery_searching_body)))
    }

    private fun assertSaid(vararg texts: String) {
        assertEquals(texts.toList(), talkBack.announcements())
    }
}
