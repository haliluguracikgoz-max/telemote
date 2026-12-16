package app.telemote.designsystem

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** A direction on the D-pad. Directions are physical: they never mirror in right-to-left languages. */
enum class DPadDirection {
    Up,
    Right,
    Down,
    Left,
    ;

    /**
     * The angle of the segment's axis in radians, clockwise from the positive x axis in screen
     * coordinates (y grows downward): right 0, down π/2, left π, up 3π/2.
     */
    val angle: Double
        get() = when (this) {
            Right -> 0.0
            Down -> PI / 2
            Left -> PI
            Up -> 3 * PI / 2
        }
}

/** A point in the D-pad's own square. */
data class PadPoint(val x: Double, val y: Double)

/** A rectangle in the D-pad's own square. */
data class PadRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2
    val centerY: Double get() = (top + bottom) / 2

    fun contains(point: PadPoint): Boolean = point.x in left..right && point.y in top..bottom
}

/** What a touch on the D-pad presses: a segment, or the OK button in the middle. */
sealed interface DPadTarget {
    data class Segment(val direction: DPadDirection) : DPadTarget

    data object Select : DPadTarget
}

/**
 * The geometry of a round D-pad: four ring segments around a center (OK) button. Pure math in the
 * D-pad's own square (origin top-left, y down, side = [diameter]), unit tested on the JVM.
 */
data class DPadGeometry(private val requestedDiameter: Double) {
    /** The diameter of the whole pad, in dp. */
    val diameter: Double = max(requestedDiameter, 0.0)

    /** Half the diameter. */
    val outerRadius: Double get() = diameter / 2

    /** The diameter of the center (OK) button. */
    val centerDiameter: Double get() = diameter * 0.4

    /** The gap around the center button and between neighboring segments. */
    val gap: Double get() = max(3.0, diameter * 0.016)

    /** The radius where segments begin, just outside the center button. */
    val innerRadius: Double get() = centerDiameter / 2 + gap

    /** How deep a segment is, from its inner to its outer edge: its touch depth. */
    val segmentDepth: Double get() = outerRadius - innerRadius

    /**
     * The outline of a segment as a closed polygon in the pad's square: the outer arc first, then
     * the inner arc back. The gap between segments has the same width at every radius.
     */
    fun outline(direction: DPadDirection, arcSteps: Int = 24): List<PadPoint> {
        val steps = max(arcSteps, 2)
        val quarter = PI / 4
        val outerInset = (gap / 2) / max(outerRadius, 1.0)
        val innerInset = (gap / 2) / max(innerRadius, 1.0)
        val points = ArrayList<PadPoint>(2 * (steps + 1))
        for (step in 0..steps) {
            val fraction = step.toDouble() / steps
            val start = direction.angle - quarter + outerInset
            val end = direction.angle + quarter - outerInset
            points += point(outerRadius, start + (end - start) * fraction)
        }
        for (step in 0..steps) {
            val fraction = step.toDouble() / steps
            val start = direction.angle + quarter - innerInset
            val end = direction.angle - quarter + innerInset
            points += point(innerRadius, start + (end - start) * fraction)
        }
        return points
    }

    /** The bounding box of a segment in the pad's square. */
    fun frame(direction: DPadDirection): PadRect {
        val points = outline(direction)
        return PadRect(
            left = points.minOf { it.x },
            top = points.minOf { it.y },
            right = points.maxOf { it.x },
            bottom = points.maxOf { it.y },
        )
    }

    /** The outline relative to [frame], scaled to 0..1 on both axes, ready to draw at any size. */
    fun normalizedOutline(direction: DPadDirection): List<PadPoint> {
        val frame = frame(direction)
        val width = max(frame.width, 1.0)
        val height = max(frame.height, 1.0)
        return outline(direction).map { PadPoint((it.x - frame.left) / width, (it.y - frame.top) / height) }
    }

    /** Where a segment's arrow goes: halfway through the segment on its axis, in the pad's square. */
    fun labelCenter(direction: DPadDirection): PadPoint = point((innerRadius + outerRadius) / 2, direction.angle)

    /** Where a segment's arrow sits relative to the center of the segment's [frame]. */
    fun labelOffset(direction: DPadDirection): PadPoint {
        val frame = frame(direction)
        val label = labelCenter(direction)
        return PadPoint(label.x - frame.centerX, label.y - frame.centerY)
    }

    /**
     * What a touch at [point] presses, or null outside the pad. The gaps belong to the nearest
     * part, so the pad has no dead spots: the ring between the OK button and the segments splits
     * at its middle, and the gaps between segments at their diagonals.
     */
    fun target(point: PadPoint): DPadTarget? {
        val dx = point.x - outerRadius
        val dy = point.y - outerRadius
        val radius = hypot(dx, dy)
        if (radius > outerRadius) return null
        if (radius <= selectBoundary) return DPadTarget.Select
        return DPadTarget.Segment(direction(dx, dy))
    }

    /**
     * Whether a finger that pressed [target] is still on it at [point], allowing [slop] beyond its
     * edges, so a small slide does not cancel the press.
     */
    fun isOn(target: DPadTarget, point: PadPoint, slop: Double): Boolean {
        val dx = point.x - outerRadius
        val dy = point.y - outerRadius
        val radius = hypot(dx, dy)
        return when (target) {
            DPadTarget.Select -> radius <= selectBoundary + slop
            is DPadTarget.Segment -> {
                if (radius > outerRadius + slop || radius < selectBoundary - slop) return false
                if (radius <= slop) return true
                val allowed = PI / 4 + slop / radius
                angularDistance(atan2(dy, dx), target.direction.angle) <= allowed
            }
        }
    }

    /** Where the OK button's touch area ends: the middle of the ring around it. */
    private val selectBoundary: Double get() = (centerDiameter / 2 + innerRadius) / 2

    private fun direction(dx: Double, dy: Double): DPadDirection =
        if (abs(dx) >= abs(dy)) {
            if (dx >= 0) DPadDirection.Right else DPadDirection.Left
        } else {
            if (dy >= 0) DPadDirection.Down else DPadDirection.Up
        }

    private fun point(radius: Double, angle: Double): PadPoint =
        PadPoint(outerRadius + radius * cos(angle), outerRadius + radius * sin(angle))

    companion object {
        /**
         * The smallest diameter at which every segment and the OK button stay at least as deep as
         * the touch target (48 dp on Android: depth = 0.3 d - gap).
         */
        const val MINIMUM_DIAMETER: Double = 170.0

        /** The angle between two directions, 0..π. */
        fun angularDistance(first: Double, second: Double): Double {
            var difference = (first - second) % (2 * PI)
            if (difference > PI) {
                difference -= 2 * PI
            } else if (difference < -PI) {
                difference += 2 * PI
            }
            return abs(difference)
        }
    }
}
