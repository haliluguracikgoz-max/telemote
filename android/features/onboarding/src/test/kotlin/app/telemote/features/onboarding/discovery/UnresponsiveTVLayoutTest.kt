package app.telemote.features.onboarding.discovery

import android.content.Context
import android.icu.text.BreakIterator
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.TelemoteSizes
import app.telemote.features.onboarding.Samples
import app.telemote.l10n.R
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * What the app says about a TV that does not respond, on a small phone in the five languages. Text at
 * 130 % stands beside its symbol, which leaves the least room for long words; at 200 %, the largest size,
 * it stands below it. No text is cut, leaves the screen or breaks inside a word, every button can be
 * reached, and Arabic runs from right to left.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnresponsiveTVLayoutTest(private val language: String, private val fontScale: Float) {
    /** Takes effect before [compose] opens the screen. */
    @get:Rule(order = 0)
    val configuration = object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("$language-w360dp-h640dp-port-xhdpi")
            RuntimeEnvironment.setFontScale(fontScale)
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @get:Rule(order = 2)
    val screen = DiscoveryScreenRule(compose)

    private val samsung = Samples.unresponsiveSamsung
    private val restart = R.string.discovery_not_responding_step_restart
    private val locale: Locale = Locale.forLanguageTag(language)

    @Test
    fun theStepsWhileNoOtherTVWasFound() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        assertTextsAreWhole(
            string(R.string.discovery_not_responding_title),
            string(R.string.discovery_not_responding_body_brand, "Samsung"),
            string(R.string.discovery_found_searching),
        )
        assertStepsFollowTheLanguage(restart, R.string.discovery_not_responding_step_wait)
        assertCanBeReached("discovery.list.manualIP", "discovery.list.help", "discovery.list.demo")
    }

    @Test
    fun theCardBelowTheTVsThatWereFound() {
        screen.show()
        screen.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        screen.send(DiscoveryUpdate.Unresponsive(listOf(Samples.unresponsiveDen)))
        assertTextsAreWhole("Den", string(R.string.discovery_not_responding_status))
        assertStepsFollowTheLanguage(restart, R.string.discovery_not_responding_step_wait)
        assertCanBeReached(
            "discovery.list.tv",
            "discovery.list.unresponsiveTV.help",
            "discovery.list.manualIP",
            "discovery.list.help",
            "discovery.list.demo",
        )
    }

    @Test
    fun theAnswerToItsTypedAddress() {
        screen.show()
        screen.send(DiscoveryUpdate.Unresponsive(listOf(samsung)))
        screen.check(samsung.host)
        assertTextsAreWhole(string(R.string.discovery_manual_not_responding, samsung.host))
        assertStepsFollowTheLanguage(
            restart,
            R.string.discovery_manual_step_try_again,
            around = hasTestTag("discovery.manual.restartSteps"),
        )
        assertCanBeReached("discovery.manual.cancel", "toast.action", "discovery.manual.connect")
    }

    // Helpers

    private fun string(id: Int, vararg args: Any): String =
        (RuntimeEnvironment.getApplication() as Context).getString(id, *args)

    /**
     * No text is cut, leaves the screen or breaks a line inside a word (a line may end after the slash of
     * "Marche/Arrêt"). [expected] are among them.
     */
    private fun assertTextsAreWhole(vararg expected: String) {
        val isText = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val nodes = compose.onAllNodes(isText, useUnmergedTree = true).fetchSemanticsNodes()
        val screenWidth = with(compose.density) { SCREEN_WIDTH.roundToPx() }
        val texts = nodes.map { node ->
            val layout = textLayout(node)
            val text = layout.layoutInput.text.text
            val left = node.positionInRoot.x
            assertTrue("\"$text\" leaves the screen", left > 0 && left + node.size.width < screenWidth)
            assertFalse("\"$text\" is cut", isCut(layout))
            val breaks = BreakIterator.getLineInstance(locale).apply { setText(text) }
            for (line in 0 until layout.lineCount - 1) {
                assertTrue("\"$text\" breaks inside a word", breaks.isBoundary(layout.getLineEnd(line)))
            }
            text
        }
        assertEquals(emptySet<String>(), expected.toSet() - texts.toSet())
    }

    private fun textLayout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        assertEquals(true, node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results))
        return results.single()
    }

    /**
     * Whether a line is wider, or the lines are taller, than the text's place. `hasVisualOverflow` does not
     * tell: it is true for every text narrower than the room it could have had.
     */
    private fun isCut(layout: TextLayoutResult): Boolean {
        val widestLine = (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
        val lines = layout.multiParagraph
        return lines.didExceedMaxLines || widestLine > layout.size.width + 1 || lines.height > layout.size.height + 1
    }

    /**
     * The steps from top to bottom, in the element [around] them if there are others. Each has its number,
     * in the language's digits, on the side where the language starts, and reads in the language's direction.
     */
    private fun assertStepsFollowTheLanguage(vararg steps: Int, around: SemanticsMatcher? = null) {
        val isRightToLeft = language == "ar"
        var above = 0.dp
        for ((index, step) in steps.withIndex()) {
            val number = stepPart(NumberFormat.getIntegerInstance(locale).format(index + 1), around)
            val text = stepPart(string(step), around)
            val numberBounds = number.getUnclippedBoundsInRoot()
            val textBounds = text.getUnclippedBoundsInRoot()
            val isNumberOnTheRight = numberBounds.left + numberBounds.right > SCREEN_WIDTH
            assertEquals("the number of step ${index + 1} is on the right", isRightToLeft, isNumberOnTheRight)
            val direction = if (isRightToLeft) ResolvedTextDirection.Rtl else ResolvedTextDirection.Ltr
            assertEquals(direction, textLayout(text.fetchSemanticsNode()).getParagraphDirection(0))
            assertTrue("step ${index + 1} is below the one before", minOf(numberBounds.top, textBounds.top) > above)
            above = textBounds.bottom
        }
    }

    private fun stepPart(text: String, around: SemanticsMatcher?): SemanticsNodeInteraction {
        val isPart = if (around == null) hasText(text) else hasText(text) and hasAnyAncestor(around)
        return compose.onNode(isPart, useUnmergedTree = true)
    }

    /** Each button, scrolled to, shows whole and is tall enough for a finger. */
    private fun assertCanBeReached(vararg tags: String) {
        for (tag in tags) {
            val button = compose.onNodeWithTag(tag).performScrollTo()
            compose.waitForIdle()
            val all = button.getUnclippedBoundsInRoot()
            val visible = button.getBoundsInRoot()
            val hiddenAbove = (visible.top - all.top).value
            val hiddenBelow = (all.bottom - visible.bottom).value
            assertTrue("$tag: only $visible of $all shows", hiddenAbove <= TOLERANCE && hiddenBelow <= TOLERANCE)
            button.assertHeightIsAtLeast(TelemoteSizes.minTouchTarget)
        }
    }

    companion object {
        private val SCREEN_WIDTH = 360.dp
        private const val TOLERANCE = 0.5f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, text at {1}")
        fun cases(): List<Array<Any>> = listOf("en", "fr", "es", "tr", "ar").flatMap { language ->
            listOf(arrayOf<Any>(language, 1.3f), arrayOf<Any>(language, 2f))
        }
    }
}
