package app.telemote.features.pairing.troubleshooting

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.designsystem.NoHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.pairing.Recorder
import app.telemote.features.pairing.TVBrandFamily
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext.EntryPoint
import app.telemote.l10n.R
import java.text.BreakIterator
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "Restart the TV" on the screen (#28): a TV that is known gets its brand's steps and a check that asks
 * it; without one, every brand's way is listed and nothing is tested. On a small phone in the five
 * languages, at the normal and at the largest text size, every text of the list is whole and the steps
 * follow the language's direction.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TroubleshootingRestartTvTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val locale: Locale get() = context.resources.configuration.locales[0]

    /** The center on screen. A test can show one after the other. */
    private var center by mutableStateOf<TroubleshootingModel?>(null)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun aTvThatDoesNotRespondLeadsWithItsRestartAndTheCheckAsksThatTv() {
        val checks = Recorder<TroubleshootingTopic>()
        show(notResponding(TVProtocol.SamsungTizen)) { topic ->
            checks.append(topic)
            TroubleshootingTestResult.Passed
        }
        // The likely fix stands first and is open.
        compose.onNodeWithTag(RESTART_ITEM)
            .assert(hasText(string(R.string.troubleshooting_suggested)))
            .assert(hasText(string(R.string.troubleshooting_restart_tv_title)))
        assertTrue(tagged(RESTART_ITEM).bottom < tagged("troubleshooting.item.tvPower").top)
        compose.onNodeWithText(string(R.string.troubleshooting_restart_tv_body)).assertExists()
        assertStepsInOrder(R.string.troubleshooting_restart_tv_samsung)

        compose.onNodeWithTag(RESTART_TEST).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("troubleshooting.resolved").assertExists()
        assertEquals(listOf<TroubleshootingTopic>(TroubleshootingTopic.RestartTv(TVBrandFamily.Samsung)), checks.values)
    }

    @Test
    fun everyBrandRestartsItsOwnWay() {
        for ((tvProtocol, way) in WAYS) {
            show(notResponding(tvProtocol))
            assertStepsInOrder(way)
            for (other in WAYS.values.toSet() - way) compose.onNodeWithText(string(other)).assertDoesNotExist()
        }
    }

    @Test
    fun withoutATvEveryBrandsWayIsListedAndNothingIsTested() {
        show(TroubleshootingContext(EntryPoint.Discovery))
        compose.onNodeWithText(string(R.string.troubleshooting_restart_tv_body)).assertDoesNotExist()
        openRestart()

        // What happens after the restart stands above the brands: nobody reads past their own.
        val next = compose.onNodeWithText(string(R.string.troubleshooting_restart_tv_after_restart)).getUnclippedBoundsInRoot()
        for (brand in TVBrandFamily.entries) {
            assertTrue("$brand", next.bottom < compose.onNodeWithText(string(brand.heading)).getUnclippedBoundsInRoot().top)
        }
        for (way in WAYS.values.toSet() - R.string.troubleshooting_restart_tv_unplug) compose.onNodeWithText(string(way)).assertExists()
        // LG and the other brands: the power plug.
        compose.onAllNodesWithText(string(R.string.troubleshooting_restart_tv_unplug)).assertCountEquals(2)
        compose.onNodeWithText(string(R.string.troubleshooting_restart_tv_step_test)).assertDoesNotExist()
        compose.onNodeWithTag(RESTART_TEST).assertDoesNotExist()
        compose.onNodeWithTag("troubleshooting.action.restartTV").assertDoesNotExist()
    }

    // The five languages

    @Test
    @Config(qualifiers = "en-$SMALL_PHONE")
    fun englishIsWhole() = checkLanguage("en")

    @Test
    @Config(qualifiers = "en-$SMALL_PHONE", fontScale = LARGEST_TEXT)
    fun englishIsWholeAtTheLargestText() = checkLanguage("en")

    @Test
    @Config(qualifiers = "fr-$SMALL_PHONE")
    fun frenchIsWhole() = checkLanguage("fr")

    @Test
    @Config(qualifiers = "fr-$SMALL_PHONE", fontScale = LARGEST_TEXT)
    fun frenchIsWholeAtTheLargestText() = checkLanguage("fr")

    @Test
    @Config(qualifiers = "es-$SMALL_PHONE")
    fun spanishIsWhole() = checkLanguage("es")

    @Test
    @Config(qualifiers = "es-$SMALL_PHONE", fontScale = LARGEST_TEXT)
    fun spanishIsWholeAtTheLargestText() = checkLanguage("es")

    @Test
    @Config(qualifiers = "tr-$SMALL_PHONE")
    fun turkishIsWhole() = checkLanguage("tr")

    @Test
    @Config(qualifiers = "tr-$SMALL_PHONE", fontScale = LARGEST_TEXT)
    fun turkishIsWholeAtTheLargestText() = checkLanguage("tr")

    @Test
    @Config(qualifiers = "ar-$SMALL_PHONE")
    fun arabicIsWholeAndRightToLeft() = checkLanguage("ar")

    @Test
    @Config(qualifiers = "ar-$SMALL_PHONE", fontScale = LARGEST_TEXT)
    fun arabicIsWholeAndRightToLeftAtTheLargestText() = checkLanguage("ar")

    /** Every brand's steps, then the list for a TV that is not known. */
    private fun checkLanguage(language: String) {
        assertEquals(language, locale.language)
        for ((tvProtocol, way) in WAYS) {
            show(notResponding(tvProtocol))
            assertStepsInOrder(way)
            assertTextsAreWhole("$tvProtocol")
            compose.onNodeWithTag(RESTART_TEST).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        show(TroubleshootingContext(EntryPoint.Discovery))
        openRestart()
        assertTextsAreWhole("no TV")
    }

    // Helpers

    /** Help about a TV that is on the network but does not respond. */
    private fun notResponding(tvProtocol: TVProtocol) = TroubleshootingContext(EntryPoint.Remote, tvProtocol, TVError.Unreachable)

    private fun show(
        about: TroubleshootingContext,
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult = { TroubleshootingTestResult.Passed },
    ) {
        val isFirst = center == null
        center = TroubleshootingModel(about, test, scope)
        if (isFirst) {
            compose.setContent {
                TelemoteTheme(haptics = NoHaptics) {
                    center?.let { shown -> key(shown) { TroubleshootingScreen(model = shown, openSettings = {}, onDone = {}) } }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun openRestart() {
        compose.onNodeWithTag(RESTART_ITEM).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun string(id: Int): String = context.getString(id)

    private fun tagged(tag: String): DpRect = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    /**
     * Why, then how ([way], step 1), then "test again" (step 2), then the button, from top to bottom.
     * Each number stands before its step: on its left, in Arabic on its right.
     */
    private fun assertStepsInOrder(way: Int) {
        val why = compose.onNodeWithText(string(R.string.troubleshooting_restart_tv_body)).getUnclippedBoundsInRoot()
        val steps = listOf(way, R.string.troubleshooting_restart_tv_step_test).mapIndexed { index, text ->
            val number = NumberFormat.getIntegerInstance(locale).format(index + 1)
            // TalkBack reads the number with its step.
            compose.onNode(hasText(number) and hasText(string(text))).assertExists()
            val numberBounds = compose.onNodeWithText(number, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val textBounds = compose.onNodeWithText(string(text), useUnmergedTree = true).getUnclippedBoundsInRoot()
            val isBefore = if (locale.language == "ar") numberBounds.left >= textBounds.right else numberBounds.right <= textBounds.left
            assertTrue("$number stands before its step", isBefore)
            textBounds
        }
        assertTrue(why.bottom < steps[0].top && steps[0].bottom < steps[1].top && steps[1].bottom < tagged(RESTART_TEST).top)
    }

    /** No text of the list is cut, leaves the screen or breaks a line inside a word. */
    private fun assertTextsAreWhole(what: String) {
        val isText = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val texts = compose.onAllNodes(isText and hasAnyAncestor(hasScrollAction()), useUnmergedTree = true).fetchSemanticsNodes()
        // Every item has a title, and the open one its steps.
        assertTrue("$what: ${texts.size} texts", texts.size > center?.items.orEmpty().size)
        val screenWidth = compose.onRoot().fetchSemanticsNode().size.width
        for (node in texts) {
            val layout = textLayout(node)
            val text = layout.layoutInput.text.text
            val left = node.positionInRoot.x
            assertTrue("$what: \"$text\" leaves the screen", left > 0 && left + node.size.width < screenWidth)
            assertFalse("$what: \"$text\" is cut", isCut(layout))
            val breaks = BreakIterator.getLineInstance(locale).apply { setText(text) }
            for (line in 0 until layout.lineCount - 1) {
                assertTrue("$what: \"$text\" breaks inside a word", breaks.isBoundary(layout.getLineEnd(line)))
            }
        }
    }

    private fun textLayout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val hasLayout = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        assertEquals(true, hasLayout)
        return results.single()
    }

    /**
     * Whether a line is wider, or the lines are taller, than the text's place. `hasVisualOverflow` does not
     * tell: it compares with the room the text could have had, so it is true for every text narrower than that.
     */
    private fun isCut(layout: TextLayoutResult): Boolean {
        val widestLine = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
        val lines = layout.multiParagraph
        return lines.didExceedMaxLines || widestLine > layout.size.width + 1 || lines.height > layout.size.height + 1
    }

    private companion object {
        const val RESTART_ITEM = "troubleshooting.item.restartTV"
        const val RESTART_TEST = "troubleshooting.testAgain.restartTV"
        const val SMALL_PHONE = "w360dp-h640dp-port-xhdpi"

        /** Android's largest font size. */
        const val LARGEST_TEXT = 2.0f

        /** How a TV of each brand family restarts. */
        val WAYS = mapOf(
            TVProtocol.SamsungTizen to R.string.troubleshooting_restart_tv_samsung,
            TVProtocol.LgWebOs to R.string.troubleshooting_restart_tv_unplug,
            TVProtocol.RokuEcp to R.string.troubleshooting_restart_tv_roku,
            TVProtocol.AndroidTvRemote to R.string.troubleshooting_restart_tv_android_tv,
            TVProtocol.FireTv to R.string.troubleshooting_restart_tv_unplug,
        )
    }
}
