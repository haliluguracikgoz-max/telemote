// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteLayout.swift.
package app.telemote.features.remote

import kotlin.math.max
import kotlin.math.min

/**
 * Base sizes the layout scales from, in dp. The remote screen passes the design tokens: the remote
 * key and D-pad sizes, the xl spacing, the touch target and the D-pad's minimum diameter.
 */
data class RemoteMetrics(
    val keySize: Double,
    val dpadDiameter: Double,
    val spacing: Double,
    val minimumKeySize: Double,
    val minimumDPadDiameter: Double,
)

/** What the remote's layout depends on. */
data class RemoteLayoutInput(
    /** The space for the remote, and for the Demo TV screen when it is shown, inside the margins (dp). */
    val width: Double,
    val height: Double,
    /** A tablet-sized window width (600 dp and up). */
    val isRegularWidth: Boolean = false,
    /** A tablet-sized window height (480 dp and up). */
    val isRegularHeight: Boolean = false,
    /** One of the largest font sizes is selected: the remote stacks in one column and scrolls. */
    val isAccessibilityTextSize: Boolean = false,
    /** The Demo TV screen shares the space. */
    val hasCompanion: Boolean = false,
)

/** A key in the column between the volume and channel rockers. */
enum class RemoteCenterKey {
    Mute,

    /** Shows the number pad in place of the D-pad. */
    NumberPadToggle,

    /** Only when there is no number pad; otherwise it sits next to 0. */
    PreviousChannel,
}

/**
 * How the remote screen arranges and sizes its controls for portrait and landscape phones and for
 * tablets, with or without the Demo TV screen. Sizes scale together, never below the touch target
 * (keys) and the D-pad's minimum. The remote scrolls when even that does not fit, in an arrangement no
 * wider than the space.
 */
class RemoteLayout(input: RemoteLayoutInput, controls: RemoteControls, metrics: RemoteMetrics) {
    enum class Arrangement {
        /** One column: the header, D-pad, navigation keys, rockers, then transport (phones in portrait, large fonts). */
        Column,

        /** The header above two columns: D-pad and navigation keys | rockers, number pad and transport (landscape, tablets). */
        TwoColumns,
    }

    /** Where the Demo TV screen goes. */
    enum class CompanionPlacement { Hidden, Above, Leading }

    enum class NumberPadPlacement {
        /** Always shown with the other controls (tablets). */
        Inline,

        /** Behind a key between the rockers; while shown it takes the D-pad's place. */
        SwapsWithDPad,
    }

    val arrangement: Arrangement
    val companion: CompanionPlacement

    /** The companion's share of the width (leading) or of the height (above). */
    val companionFraction: Double
    val numberPad: NumberPadPlacement

    /** The keys between the rockers, top to bottom. */
    val centerKeys: List<RemoteCenterKey>
    val keySize: Double

    /** The second transport row's keys: smaller than the others, never below the touch target. */
    val secondaryKeySize: Double
    val dpadDiameter: Double
    val spacing: Double

    /** Number pad key size: smaller when it takes the D-pad's place. */
    val numberPadKeySize: Double

    /**
     * The gap between number pad keys: half the spacing, or less where the pad reaches beyond the
     * D-pad's place ([numberPadFrameHeight]).
     */
    val numberPadSpacing: Double

    /** The controls do not fit even at their smallest: put them in a scroll container. */
    val scrolls: Boolean

    /**
     * The height of the number pad's frame in the D-pad's place. Its keys stop at the touch target, so
     * at the smallest sizes its four rows are taller than the D-pad. Where the remote scrolls, the frame
     * holds all four rows: scrolling to it shows the whole pad, and the keys below keep their gap. Where
     * the remote fits the screen, the frame keeps the D-pad's height so that no key moves when the
     * number pad opens; the pad then reaches into the gaps above and below it, with its rows closer
     * together ([numberPadSpacing]) so that it stays as far from the keys around it as its rows are from
     * each other.
     */
    val numberPadFrameHeight: Double
        get() {
            val rows = 4 * numberPadKeySize + 3 * numberPadSpacing
            return if (scrolls) max(dpadDiameter, rows) else dpadDiameter
        }

    init {
        val isLandscape = input.width > input.height
        val isTablet = input.isRegularWidth && input.isRegularHeight
        when {
            !input.hasCompanion -> {
                companion = CompanionPlacement.Hidden
                companionFraction = 0.0
            }
            isLandscape -> {
                companion = CompanionPlacement.Leading
                companionFraction = 0.5
            }
            else -> {
                companion = CompanionPlacement.Above
                companionFraction = if (isTablet) 0.42 else 0.36
            }
        }
        val width = if (companion == CompanionPlacement.Leading) input.width * (1 - companionFraction) else input.width
        val height = if (companion == CompanionPlacement.Above) input.height * (1 - companionFraction) else input.height
        val inline = isTablet && controls.hasNumberPad && !input.isAccessibilityTextSize
        numberPad = if (inline) NumberPadPlacement.Inline else NumberPadPlacement.SwapsWithDPad
        centerKeys = centerKeys(controls, numberPad)

        val plan = LayoutPlan(controls, metrics, centerKeyCount = centerKeys.size, inlineNumberPad = inline)
        val largest = if (isTablet) LARGEST_SCALE else 1.0
        val smallest = max(
            ratio(metrics.minimumKeySize, metrics.keySize),
            ratio(metrics.minimumDPadDiameter, metrics.dpadDiameter),
        )
        val columnFit = plan.scale(width, height, Arrangement.Column, largest)
        val splitFit = plan.scale(width, height, Arrangement.TwoColumns, largest)
        // Below the smallest sizes the remote scrolls, which only helps with the height: two columns
        // then still have to fit the width at the smallest sizes (a small phone is too narrow for
        // them), or one column it is.
        val splitFitsScrolling = plan.fits(Arrangement.TwoColumns, smallest, width, Double.POSITIVE_INFINITY)
        val prefersSplit = splitFit > columnFit && (splitFit >= smallest || splitFitsScrolling)
        arrangement = if (!input.isAccessibilityTextSize && prefersSplit) Arrangement.TwoColumns else Arrangement.Column
        val fit = if (arrangement == Arrangement.Column) columnFit else splitFit
        scrolls = input.isAccessibilityTextSize || fit < smallest
        val scale = max(smallest, fit)
        keySize = metrics.keySize * scale
        secondaryKeySize = secondaryKey(keySize, metrics)
        dpadDiameter = metrics.dpadDiameter * scale
        spacing = metrics.spacing * scale
        val halfSpacing = spacing / 2
        numberPadKeySize = if (inline) {
            keySize
        } else {
            val fitsInDPad = (dpadDiameter - 3 * halfSpacing) / 4
            max(metrics.minimumKeySize, min(keySize, fitsInDPad))
        }
        numberPadSpacing = if (inline || scrolls) {
            halfSpacing
        } else {
            evenNumberPadGap(numberPadKeySize, halfSpacing, spacing, dpadDiameter)
        }
    }

    companion object {
        /** Rocker height in keys: two segments of 1.15 keys (the design system's `RemoteRocker`). */
        const val ROCKER_HEIGHT_IN_KEYS: Double = 2.3

        /** The rocker's caption between its segments, in dp (it does not scale with the keys). */
        const val ROCKER_CAPTION_HEIGHT: Double = 26.0

        /** The second transport row's keys (skip, stop, record) are this much smaller, down to the touch target. */
        const val SECONDARY_KEY_SCALE: Double = 0.8

        /** The largest scale, on tablets (phones stay at the token sizes). */
        const val LARGEST_SCALE: Double = 1.2

        internal fun centerKeys(controls: RemoteControls, numberPad: NumberPadPlacement): List<RemoteCenterKey> =
            buildList {
                if (controls.hasMute) add(RemoteCenterKey.Mute)
                if (controls.hasNumberPad && numberPad == NumberPadPlacement.SwapsWithDPad) {
                    add(RemoteCenterKey.NumberPadToggle)
                }
                if (controls.hasPreviousChannel && !controls.hasNumberPad) add(RemoteCenterKey.PreviousChannel)
            }

        /** The second transport row's key size next to keys of [keySize]. */
        internal fun secondaryKey(keySize: Double, metrics: RemoteMetrics): Double =
            max(keySize * SECONDARY_KEY_SCALE, metrics.minimumKeySize)

        private fun ratio(value: Double, base: Double): Double = if (base > 0) value / base else 1.0

        /**
         * The number pad's gap in the D-pad's place of a remote that fits the screen. Keys at the touch
         * target can make its four rows taller than the D-pad; centered on the D-pad's place, the pad then
         * reaches (4 keys + 3 gaps - D-pad) / 2 into the gap of [spacing] above and below it. That leaves
         * as much as its own gap when 5 gaps = 2 x spacing + D-pad - 4 keys.
         */
        private fun evenNumberPadGap(key: Double, halfSpacing: Double, spacing: Double, dpad: Double): Double {
            if (4 * key + 3 * halfSpacing <= dpad) return halfSpacing
            return min(halfSpacing, max(0.0, (2 * spacing + dpad - 4 * key) / 5))
        }
    }
}

/**
 * The remote's sections at a scale, to find the largest scale at which they fit. Keys, the D-pad and
 * the gaps scale; the rocker's caption keeps its height, and the second transport row's keys stop at
 * the touch target.
 */
private class LayoutPlan(
    private val controls: RemoteControls,
    private val metrics: RemoteMetrics,
    private val centerKeyCount: Int,
    private val inlineNumberPad: Boolean,
) {
    private data class Extent(val width: Double, val height: Double)

    /** The sizes at one scale. */
    private class Sizes(metrics: RemoteMetrics, scale: Double) {
        val key: Double = metrics.keySize * scale
        val secondaryKey: Double = RemoteLayout.secondaryKey(key, metrics)
        val dpad: Double = metrics.dpadDiameter * scale
        val gap: Double = metrics.spacing * scale
    }

    /** The largest scale (up to [largest]) at which [arrangement] fits; 0 when it does not apply. */
    fun scale(width: Double, height: Double, arrangement: RemoteLayout.Arrangement, largest: Double): Double {
        if (extent(arrangement, largest) == null) return 0.0
        if (fits(arrangement, largest, width, height)) return largest
        // Every section grows with the scale: halve the interval around the largest scale that fits.
        var fitting = 0.0
        var tooLarge = largest
        repeat(32) {
            val middle = (fitting + tooLarge) / 2
            if (fits(arrangement, middle, width, height)) fitting = middle else tooLarge = middle
        }
        return fitting
    }

    /** Whether [arrangement] at [scale] takes no more than [width] by [height]. */
    fun fits(arrangement: RemoteLayout.Arrangement, scale: Double, width: Double, height: Double): Boolean {
        val extent = extent(arrangement, scale) ?: return false
        return extent.width <= width && extent.height <= height
    }

    private fun extent(arrangement: RemoteLayout.Arrangement, scale: Double): Extent? {
        val sizes = Sizes(metrics, scale)
        // The header: the connection chip, the Source key and the power key, one key high.
        val header = Extent(sizes.key, sizes.key)
        return when (arrangement) {
            RemoteLayout.Arrangement.Column -> stack(listOf(header) + navigation(sizes) + playback(sizes), sizes.gap)
            RemoteLayout.Arrangement.TwoColumns -> {
                val left = stack(navigation(sizes), sizes.gap)
                val right = stack(playback(sizes), sizes.gap)
                if (left.height <= 0 || right.height <= 0) return null
                val columnWidth = max(left.width, right.width)
                Extent(
                    width = columnWidth * 2 + sizes.gap,
                    height = header.height + sizes.gap + max(left.height, right.height),
                )
            }
        }
    }

    /** The D-pad (or OK alone) and the Back, Home and Menu row. */
    private fun navigation(sizes: Sizes): List<Extent> = buildList {
        if (controls.hasDPad) {
            add(Extent(sizes.dpad, sizes.dpad))
        } else if (controls.hasSelect) {
            add(Extent(sizes.key, sizes.key))
        }
        if (controls.navigationKeys.isNotEmpty()) add(row(controls.navigationKeys.size, sizes.key, sizes.gap))
    }

    /**
     * The rockers with the center keys between them, the inline number pad, and the transport rows
     * (the second one with smaller keys).
     */
    private fun playback(sizes: Sizes): List<Extent> = buildList {
        val rockers = (if (controls.hasVolume) 1 else 0) + (if (controls.hasChannel) 1 else 0)
        if (rockers > 0) {
            val rockerHeight = sizes.key * RemoteLayout.ROCKER_HEIGHT_IN_KEYS + RemoteLayout.ROCKER_CAPTION_HEIGHT
            val centerHeight = centerKeyCount * sizes.key + sizes.gap * max(centerKeyCount - 1, 0)
            val width = row(rockers + (if (centerKeyCount > 0) 1 else 0), sizes.key, sizes.gap).width
            add(Extent(width, max(rockerHeight, centerHeight)))
        } else if (centerKeyCount > 0) {
            add(row(centerKeyCount, sizes.key, sizes.gap))
        }
        if (inlineNumberPad) {
            val padGap = sizes.gap / 2
            add(Extent(3 * sizes.key + 2 * padGap, 4 * sizes.key + 3 * padGap))
        }
        if (controls.transportKeys.isNotEmpty()) add(row(controls.transportKeys.size, sizes.key, sizes.gap))
        if (controls.secondaryTransportKeys.isNotEmpty()) {
            add(row(controls.secondaryTransportKeys.size, sizes.secondaryKey, sizes.gap))
        }
    }

    private fun stack(sections: List<Extent>, gap: Double): Extent {
        val gaps = gap * max(sections.size - 1, 0)
        return Extent(
            width = sections.maxOfOrNull { it.width } ?: 0.0,
            height = sections.sumOf { it.height } + gaps,
        )
    }

    private fun row(count: Int, keySize: Double, gap: Double): Extent =
        Extent(count * keySize + gap * max(count - 1, 0), keySize)
}
