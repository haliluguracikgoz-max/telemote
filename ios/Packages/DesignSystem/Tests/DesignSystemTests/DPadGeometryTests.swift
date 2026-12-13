import Foundation
import Testing

@testable import DesignSystem

@Suite("D-pad geometry")
struct DPadGeometryTests {
    @Test(arguments: [DPadGeometry.minimumDiameter, 200, Tokens.Size.dpadDiameter, 300])
    func segmentsAreDeepEnoughToTouch(diameter: Double) {
        let geometry = DPadGeometry(diameter: diameter)
        #expect(geometry.segmentDepth >= Tokens.Size.minTouchTarget)
        #expect(geometry.centerDiameter >= Tokens.Size.minTouchTarget)
    }

    @Test(arguments: DPadDirection.allCases)
    func outlineStaysInsideTheRingAndItsQuarter(direction: DPadDirection) {
        let geometry = DPadGeometry(diameter: Tokens.Size.dpadDiameter)
        let center = geometry.outerRadius
        for point in geometry.outline(for: direction) {
            let dx = Double(point.x) - center
            let dy = Double(point.y) - center
            let radius = (dx * dx + dy * dy).squareRoot()
            #expect(radius >= geometry.innerRadius - 0.001)
            #expect(radius <= geometry.outerRadius + 0.001)
            #expect(angularDistance(atan2(dy, dx), direction.angle) < Double.pi / 4)
        }
    }

    @Test(arguments: DPadDirection.allCases)
    func framesFitInTheSquareAndNormalizedPointsInTheUnitSquare(direction: DPadDirection) {
        let geometry = DPadGeometry(diameter: Tokens.Size.dpadDiameter)
        let frame = geometry.frame(for: direction)
        #expect(frame.minX >= -0.001)
        #expect(frame.minY >= -0.001)
        #expect(Double(frame.maxX) <= geometry.diameter + 0.001)
        #expect(Double(frame.maxY) <= geometry.diameter + 0.001)
        for point in geometry.normalizedOutline(for: direction) {
            #expect((-0.001...1.001).contains(Double(point.x)))
            #expect((-0.001...1.001).contains(Double(point.y)))
        }
    }

    @Test func labelsSitOnTheirPhysicalSide() {
        let geometry = DPadGeometry(diameter: Tokens.Size.dpadDiameter)
        let center = geometry.outerRadius
        #expect(Double(geometry.labelCenter(for: .up).y) < center)
        #expect(Double(geometry.labelCenter(for: .down).y) > center)
        #expect(Double(geometry.labelCenter(for: .left).x) < center)
        #expect(Double(geometry.labelCenter(for: .right).x) > center)
    }

    @Test(arguments: DPadDirection.allCases)
    func labelOffsetPointsToTheLabelInsideItsSegment(direction: DPadDirection) {
        let geometry = DPadGeometry(diameter: Tokens.Size.dpadDiameter)
        let frame = geometry.frame(for: direction)
        let offset = geometry.labelOffset(for: direction)
        let label = geometry.labelCenter(for: direction)
        #expect(abs(Double(frame.midX + offset.width - label.x)) < 0.001)
        #expect(abs(Double(frame.midY + offset.height - label.y)) < 0.001)
        #expect(label.x >= frame.minX && label.x <= frame.maxX)
        #expect(label.y >= frame.minY && label.y <= frame.maxY)
    }

    @Test func symbolsPointInTheirDirection() {
        #expect(DPadDirection.up.systemImage == "chevron.up")
        #expect(DPadDirection.left.systemImage == "chevron.left")
    }

    private func angularDistance(_ first: Double, _ second: Double) -> Double {
        var difference = (first - second).truncatingRemainder(dividingBy: 2 * Double.pi)
        if difference > Double.pi {
            difference -= 2 * Double.pi
        } else if difference < -Double.pi {
            difference += 2 * Double.pi
        }
        return abs(difference)
    }
}
