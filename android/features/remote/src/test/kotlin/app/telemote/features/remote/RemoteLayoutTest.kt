package app.telemote.features.remote

import app.telemote.core.RemoteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

class RemoteLayoutTest {
    private companion object {
        /** iOS's token sizes, so these cases match the iOS suite number for number. */
        val metrics = RemoteMetrics(
            keySize = 64.0,
            dpadDiameter = 248.0,
            spacing = 24.0,
            minimumKeySize = 44.0,
            minimumDPadDiameter = 160.0,
        )

        /** Android's: 48 dp touch targets and a larger smallest D-pad. */
        val androidMetrics = RemoteMetrics(
            keySize = 64.0,
            dpadDiameter = 248.0,
            spacing = 24.0,
            minimumKeySize = 48.0,
            minimumDPadDiameter = 170.0,
        )

        val controls = RemoteControls(Fixtures.typicalKeys)
    }

    private fun makeLayout(input: RemoteLayoutInput, controls: RemoteControls = RemoteLayoutTest.controls) =
        RemoteLayout(input, controls, metrics)

    private fun assertClose(expected: Double, value: Double) = assertEquals(expected, value, 0.001)

    @Test
    fun aTallPortraitPhoneStacksAtFullSize() {
        val layout = makeLayout(RemoteLayoutInput(width = 361.0, height = 800.0))
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertClose(64.0, layout.keySize)
        assertClose(248.0, layout.dpadDiameter)
        assertFalse(layout.scrolls)
        assertEquals(RemoteLayout.CompanionPlacement.Hidden, layout.companion)
        assertEquals(RemoteLayout.NumberPadPlacement.SwapsWithDPad, layout.numberPad)
        assertEquals(listOf(RemoteCenterKey.Mute, RemoteCenterKey.NumberPadToggle), layout.centerKeys)
        // The number pad fits in the D-pad's place: four rows of 53 dp.
        assertClose(53.0, layout.numberPadKeySize)
        assertClose(51.2, layout.secondaryKeySize)
    }

    @Test
    fun aShorterPortraitPhoneShrinksInsteadOfScrolling() {
        val layout = makeLayout(RemoteLayoutInput(width = 361.0, height = 700.0))
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertTrue(layout.keySize < 64)
        assertTrue(layout.keySize >= 44)
        assertFalse(layout.scrolls)
        // Keys, the D-pad and the gaps scale, the rockers' 26 dp caption does not: 758.4 x scale + 26 = 700.
        assertClose(64 * 674 / 758.4, layout.keySize)
    }

    @Test
    fun aLandscapePhoneUsesTwoColumns() {
        val layout = makeLayout(RemoteLayoutInput(width = 760.0, height = 330.0))
        assertEquals(RemoteLayout.Arrangement.TwoColumns, layout.arrangement)
        assertFalse(layout.scrolls)
        assertTrue(layout.keySize >= 44)
        assertTrue(layout.dpadDiameter >= 160)
    }

    @Test
    fun aTabletShowsTheNumberPadInlineAtALargerSize() {
        val tablet = RemoteLayoutInput(width = 800.0, height = 1050.0, isRegularWidth = true, isRegularHeight = true)
        val layout = makeLayout(tablet)
        assertEquals(RemoteLayout.Arrangement.TwoColumns, layout.arrangement)
        assertEquals(RemoteLayout.NumberPadPlacement.Inline, layout.numberPad)
        assertEquals(listOf(RemoteCenterKey.Mute), layout.centerKeys)
        assertClose(64 * RemoteLayout.LARGEST_SCALE, layout.keySize)
        assertClose(layout.keySize, layout.numberPadKeySize)
    }

    @Test
    fun largeFontsStackAndScroll() {
        val input = RemoteLayoutInput(
            width = 800.0,
            height = 1050.0,
            isRegularWidth = true,
            isRegularHeight = true,
            isAccessibilityTextSize = true,
        )
        val layout = makeLayout(input)
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertTrue(layout.scrolls)
        assertEquals(RemoteLayout.NumberPadPlacement.SwapsWithDPad, layout.numberPad)
    }

    @Test
    fun theDemoTvGoesAboveInPortraitAndBesideInLandscape() {
        val portrait = makeLayout(RemoteLayoutInput(width = 393.0, height = 759.0, hasCompanion = true))
        assertEquals(RemoteLayout.CompanionPlacement.Above, portrait.companion)
        assertClose(0.36, portrait.companionFraction)
        assertFalse(portrait.scrolls)
        val landscape = makeLayout(RemoteLayoutInput(width = 844.0, height = 360.0, hasCompanion = true))
        assertEquals(RemoteLayout.CompanionPlacement.Leading, landscape.companion)
        assertClose(0.5, landscape.companionFraction)
        assertEquals(RemoteLayout.Arrangement.TwoColumns, landscape.arrangement)
        assertFalse(landscape.scrolls)
    }

    @Test
    fun aTinySpaceScrollsAtTheSmallestSizes() {
        val layout = makeLayout(RemoteLayoutInput(width = 300.0, height = 300.0))
        assertTrue(layout.scrolls)
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertClose(44.0, layout.keySize)
        assertClose(44.0, layout.secondaryKeySize)
        assertClose(170.5, layout.dpadDiameter)
        assertClose(44.0, layout.numberPadKeySize)
    }

    /**
     * A small phone that leaves about 343 x 517 for the remote: both transport rows do not fit there
     * with 44 dp keys, and two columns of them are 357.5 dp wide.
     */
    @Test
    fun aSmallPhoneScrollsInOneColumn() {
        for (hasCompanion in listOf(false, true)) {
            val layout = makeLayout(RemoteLayoutInput(width = 343.0, height = 517.0, hasCompanion = hasCompanion))
            assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
            assertTrue(layout.scrolls)
            assertClose(44.0, layout.keySize)
            assertClose(44.0, layout.secondaryKeySize)
        }
    }

    @Test
    fun oneTransportRowFitsASmallPhone() {
        val oneRow = Fixtures.typicalKeys - setOf(RemoteKey.SkipBackward, RemoteKey.Stop, RemoteKey.SkipForward)
        val layout = makeLayout(RemoteLayoutInput(width = 343.0, height = 517.0), RemoteControls(oneRow))
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertFalse(layout.scrolls)
        assertTrue(layout.keySize >= 44)
    }

    @Test
    fun twoColumnsThatFitTheWidthScrollTogether() {
        val layout = makeLayout(RemoteLayoutInput(width = 400.0, height = 250.0))
        assertEquals(RemoteLayout.Arrangement.TwoColumns, layout.arrangement)
        assertTrue(layout.scrolls)
        assertClose(44.0, layout.keySize)
    }

    /**
     * The number pad's keys stop at the touch target, so at the smallest sizes its four rows are taller
     * than the D-pad whose place it takes.
     */
    @Test
    fun theNumberPadGetsItsFullHeightWhereTheRemoteScrolls() {
        val scrolling = makeLayout(RemoteLayoutInput(width = 343.0, height = 517.0))
        assertTrue(scrolling.scrolls)
        assertClose(170.5, scrolling.dpadDiameter)
        // 4 x 44 + 3 x 8.25: scrolling to its frame shows the first row whole.
        assertClose(200.75, scrolling.numberPadFrameHeight)

        // Where the remote fits, the frame stays the D-pad's: opening the number pad moves no key.
        val fitting = makeLayout(RemoteLayoutInput(width = 361.0, height = 580.0))
        assertFalse(fitting.scrolls)
        assertTrue(4 * fitting.numberPadKeySize + 3 * fitting.numberPadSpacing > fitting.dpadDiameter)
        assertClose(fitting.dpadDiameter, fitting.numberPadFrameHeight)

        // Where its keys fit in the D-pad's place, it fills that place exactly, scrolling or not.
        val tabletWithLargeFonts = RemoteLayoutInput(
            width = 800.0,
            height = 1050.0,
            isRegularWidth = true,
            isRegularHeight = true,
            isAccessibilityTextSize = true,
        )
        val roomy = makeLayout(tabletWithLargeFonts)
        assertTrue(roomy.scrolls)
        assertTrue(roomy.numberPadKeySize > 44)
        assertClose(roomy.dpadDiameter, roomy.numberPadFrameHeight)
    }

    /**
     * Where the remote fits the screen but the number pad's rows (keys at the touch target) are taller
     * than the D-pad, the pad reaches into the gaps above and below the D-pad's place. Its rows close up
     * so that it stays as far from the keys around it as its rows are from each other.
     */
    @Test
    fun aNumberPadTallerThanTheDPadStaysClearOfTheKeysAroundIt() {
        // The Play screenshot phone with the Demo TV above the remote: two columns at 0.77 scale.
        val screenshot = RemoteLayout(RemoteLayoutInput(width = 400.0, height = 744.0, hasCompanion = true), controls, androidMetrics)
        assertFalse(screenshot.scrolls)
        assertEquals(RemoteLayout.Arrangement.TwoColumns, screenshot.arrangement)
        assertClose(48.0, screenshot.numberPadKeySize)
        assertTrue(screenshot.numberPadSpacing < screenshot.spacing / 2)
        assertClose(screenshot.numberPadSpacing, screenshot.spacing - reach(screenshot))

        var reaching = 0
        for ((sizes, minimumKey) in listOf(metrics to 44.0, androidMetrics to 48.0)) {
            for (width in 300..480 step 12) {
                for (height in 400..1000 step 15) {
                    for (hasCompanion in listOf(false, true)) {
                        val input = RemoteLayoutInput(width.toDouble(), height.toDouble(), hasCompanion = hasCompanion)
                        val layout = RemoteLayout(input, controls, sizes)
                        assertTrue("$input", layout.numberPadKeySize >= minimumKey)
                        if (layout.scrolls) {
                            // The frame holds the whole pad at half the spacing.
                            assertClose(layout.spacing / 2, layout.numberPadSpacing)
                            assertClose(layout.dpadDiameter + 2 * reach(layout), layout.numberPadFrameHeight)
                        } else {
                            assertClose(layout.dpadDiameter, layout.numberPadFrameHeight)
                            if (reach(layout) > 0) reaching += 1
                            assertTrue("$input", layout.numberPadSpacing > 0)
                            assertTrue("$input", layout.spacing - reach(layout) >= layout.numberPadSpacing - 1e-9)
                        }
                    }
                }
            }
        }
        assertTrue(reaching > 0)
    }

    /** How far the number pad's rows reach beyond the D-pad's place, above and below. */
    private fun reach(layout: RemoteLayout): Double =
        max(0.0, (4 * layout.numberPadKeySize + 3 * layout.numberPadSpacing - layout.dpadDiameter) / 2)

    @Test
    fun aRemoteWithoutControlsStillLaysOut() {
        val layout = makeLayout(RemoteLayoutInput(width = 361.0, height = 800.0), RemoteControls.EMPTY)
        assertEquals(RemoteLayout.Arrangement.Column, layout.arrangement)
        assertFalse(layout.scrolls)
        assertTrue(layout.centerKeys.isEmpty())
    }

    @Test
    fun keysNeverShrinkBelowTheTouchTarget() {
        val inputs = listOf(
            RemoteLayoutInput(width = 0.0, height = 0.0),
            RemoteLayoutInput(width = 200.0, height = 200.0),
            RemoteLayoutInput(width = 320.0, height = 480.0),
            RemoteLayoutInput(width = 568.0, height = 320.0, hasCompanion = true),
            RemoteLayoutInput(width = 1366.0, height = 1024.0, isRegularWidth = true, isRegularHeight = true),
        )
        for ((sizes, minimumKey, minimumDPad) in listOf(Triple(metrics, 44.0, 160.0), Triple(androidMetrics, 48.0, 170.0))) {
            for (input in inputs) {
                val layout = RemoteLayout(input, controls, sizes)
                assertTrue("$input", layout.keySize >= minimumKey)
                assertTrue("$input", layout.numberPadKeySize >= minimumKey)
                assertTrue("$input", layout.secondaryKeySize >= minimumKey)
                assertTrue("$input", layout.dpadDiameter >= minimumDPad)
            }
        }
    }
}
