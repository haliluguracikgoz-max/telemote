package app.telemote.designsystem

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import app.telemote.designsystem.generated.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class DPadGeometryTest {
    private val geometry = DPadGeometry(Tokens.Size.dpadDiameter)
    private val center = geometry.outerRadius

    @Test
    fun segmentsAreDeepEnoughToTouch() {
        for (diameter in listOf(DPadGeometry.MINIMUM_DIAMETER, 200.0, Tokens.Size.dpadDiameter, 300.0)) {
            val pad = DPadGeometry(diameter)
            assertTrue("segment depth at $diameter", pad.segmentDepth >= TelemoteSizes.minTouchTargetValue - 1e-9)
            assertTrue("OK diameter at $diameter", pad.centerDiameter >= TelemoteSizes.minTouchTargetValue)
        }
    }

    @Test
    fun minimumDiameterIsTheSmallestThatKeepsSegmentsTouchable() {
        val smaller = DPadGeometry(DPadGeometry.MINIMUM_DIAMETER - 1)
        assertTrue(smaller.segmentDepth < TelemoteSizes.minTouchTargetValue)
    }

    @Test
    fun negativeDiametersAreEmptyPads() {
        val empty = DPadGeometry(-10.0)
        assertEquals(0.0, empty.diameter, 0.0)
        assertNull(empty.target(PadPoint(1.0, 1.0)))
    }

    @Test
    fun outlineStaysInsideTheRingAndItsQuarter() {
        for (direction in DPadDirection.entries) {
            for (point in geometry.outline(direction)) {
                val dx = point.x - center
                val dy = point.y - center
                val radius = hypot(dx, dy)
                assertTrue("$direction inner", radius >= geometry.innerRadius - 0.001)
                assertTrue("$direction outer", radius <= geometry.outerRadius + 0.001)
                assertTrue("$direction quarter", DPadGeometry.angularDistance(atan2(dy, dx), direction.angle) < PI / 4)
            }
        }
    }

    @Test
    fun framesFitInTheSquareAndNormalizedPointsInTheUnitSquare() {
        for (direction in DPadDirection.entries) {
            val frame = geometry.frame(direction)
            assertTrue(frame.left >= -0.001)
            assertTrue(frame.top >= -0.001)
            assertTrue(frame.right <= geometry.diameter + 0.001)
            assertTrue(frame.bottom <= geometry.diameter + 0.001)
            for (point in geometry.normalizedOutline(direction)) {
                assertTrue("$direction x ${point.x}", point.x in -0.001..1.001)
                assertTrue("$direction y ${point.y}", point.y in -0.001..1.001)
            }
        }
    }

    @Test
    fun labelsSitOnTheirPhysicalSide() {
        assertTrue(geometry.labelCenter(DPadDirection.Up).y < center)
        assertTrue(geometry.labelCenter(DPadDirection.Down).y > center)
        assertTrue(geometry.labelCenter(DPadDirection.Left).x < center)
        assertTrue(geometry.labelCenter(DPadDirection.Right).x > center)
    }

    @Test
    fun labelOffsetPointsToTheLabelInsideItsSegment() {
        for (direction in DPadDirection.entries) {
            val frame = geometry.frame(direction)
            val offset = geometry.labelOffset(direction)
            val label = geometry.labelCenter(direction)
            assertEquals(label.x, frame.centerX + offset.x, 0.001)
            assertEquals(label.y, frame.centerY + offset.y, 0.001)
            assertTrue(frame.contains(label))
        }
    }

    @Test
    fun symbolsPointInTheirDirection() {
        assertEquals(Icons.Rounded.KeyboardArrowUp, DPadDirection.Up.icon)
        assertEquals(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, DPadDirection.Left.icon)
    }

    // Hit testing (Android): the whole pad answers touches, so there are no dead spots.

    @Test
    fun theMiddleIsOK() {
        assertEquals(DPadTarget.Select, geometry.target(PadPoint(center, center)))
        assertEquals(DPadTarget.Select, geometry.target(at(radius = geometry.centerDiameter / 2 - 1, angle = 1.0)))
    }

    @Test
    fun eachSideIsItsSegment() {
        val middle = (geometry.innerRadius + geometry.outerRadius) / 2
        for (direction in DPadDirection.entries) {
            assertEquals(DPadTarget.Segment(direction), geometry.target(at(middle, direction.angle)))
            assertEquals(DPadTarget.Segment(direction), geometry.target(geometry.labelCenter(direction)))
        }
    }

    @Test
    fun theRingAroundOKSplitsAtItsMiddle() {
        val okEdge = geometry.centerDiameter / 2
        val split = (okEdge + geometry.innerRadius) / 2
        val up = DPadDirection.Up.angle
        assertEquals(DPadTarget.Select, geometry.target(at(okEdge + 0.1, up)))
        assertEquals(DPadTarget.Select, geometry.target(at(split - 0.1, up)))
        assertEquals(DPadTarget.Segment(DPadDirection.Up), geometry.target(at(split + 0.1, up)))
        assertEquals(DPadTarget.Segment(DPadDirection.Up), geometry.target(at(geometry.innerRadius - 0.1, up)))
    }

    @Test
    fun gapsBetweenSegmentsBelongToTheNearestSegment() {
        val radius = (geometry.innerRadius + geometry.outerRadius) / 2
        val diagonal = 7 * PI / 4 // up-right, in screen coordinates
        assertEquals(DPadTarget.Segment(DPadDirection.Right), geometry.target(at(radius, diagonal + 0.02)))
        assertEquals(DPadTarget.Segment(DPadDirection.Up), geometry.target(at(radius, diagonal - 0.02)))
    }

    @Test
    fun cornersOutsideTheCircleAreNotThePad() {
        assertNull(geometry.target(PadPoint(1.0, 1.0)))
        assertNull(geometry.target(PadPoint(geometry.diameter - 1, geometry.diameter - 1)))
        assertNull(geometry.target(at(geometry.outerRadius + 0.5, 0.3)))
    }

    @Test
    fun aSmallSlideStaysOnThePressedPart() {
        val slop = 8.0
        val up = DPadTarget.Segment(DPadDirection.Up)
        val label = geometry.labelCenter(DPadDirection.Up)
        assertTrue(geometry.isOn(up, label, slop))
        assertTrue(geometry.isOn(up, PadPoint(label.x, label.y - 20), slop))
        // Just past the diagonal, within the slop.
        val radius = (geometry.innerRadius + geometry.outerRadius) / 2
        assertTrue(geometry.isOn(up, at(radius, 7 * PI / 4 + 4 / radius), slop))
        // Just past the outer edge, within the slop.
        assertTrue(geometry.isOn(up, at(geometry.outerRadius + slop / 2, up.direction.angle), slop))
        assertTrue(geometry.isOn(DPadTarget.Select, at(geometry.centerDiameter / 2 + slop, 0.0), slop))
    }

    @Test
    fun slidingToAnotherPartLeavesThePressedOne() {
        val slop = 8.0
        val up = DPadTarget.Segment(DPadDirection.Up)
        assertTrue(!geometry.isOn(up, geometry.labelCenter(DPadDirection.Down), slop))
        assertTrue(!geometry.isOn(up, geometry.labelCenter(DPadDirection.Right), slop))
        assertTrue(!geometry.isOn(up, PadPoint(center, center), slop))
        assertTrue(!geometry.isOn(up, at(geometry.outerRadius + slop + 1, up.direction.angle), slop))
        assertTrue(!geometry.isOn(DPadTarget.Select, geometry.labelCenter(DPadDirection.Left), slop))
    }

    @Test
    fun angularDistanceWrapsAroundTheCircle() {
        assertEquals(0.0, DPadGeometry.angularDistance(-PI / 2, 3 * PI / 2), 1e-9)
        assertEquals(PI / 2, DPadGeometry.angularDistance(0.0, 3 * PI / 2), 1e-9)
        assertEquals(PI, abs(DPadGeometry.angularDistance(PI, 0.0)), 1e-9)
    }

    private fun at(radius: Double, angle: Double): PadPoint =
        PadPoint(center + radius * cos(angle), center + radius * sin(angle))
}
