import Foundation

/// A direction on the D-pad. Directions are physical: they never mirror in right-to-left languages.
public enum DPadDirection: String, CaseIterable, Hashable, Sendable {
    case up
    case right
    case down
    case left

    /// The angle of the segment's axis in radians, clockwise from the positive x axis in screen
    /// coordinates (y grows downward): right 0, down π/2, left π, up 3π/2.
    public var angle: Double {
        switch self {
        case .right: 0
        case .down: .pi / 2
        case .left: .pi
        case .up: 3 * .pi / 2
        }
    }

    /// The SF Symbol drawn on the segment.
    public var systemImage: String { "chevron.\(rawValue)" }
}

/// The geometry of a round D-pad: four ring segments around a center (OK) button. Pure math in
/// the D-pad's own square (origin top-left, y down, side = `diameter`), unit tested on Linux.
public struct DPadGeometry: Hashable, Sendable {
    /// The smallest diameter at which every segment stays at least 44 points deep.
    public static let minimumDiameter: Double = 160

    /// The diameter of the whole pad, in points.
    public let diameter: Double

    public init(diameter: Double) {
        self.diameter = max(diameter, 0)
    }

    /// Half the diameter.
    public var outerRadius: Double { diameter / 2 }

    /// The diameter of the center (OK) button.
    public var centerDiameter: Double { diameter * 0.4 }

    /// The gap around the center button and between neighboring segments.
    public var gap: Double { max(3, diameter * 0.016) }

    /// The radius where segments begin, just outside the center button.
    public var innerRadius: Double { centerDiameter / 2 + gap }

    /// How deep a segment is, from its inner to its outer edge: its touch depth.
    public var segmentDepth: Double { outerRadius - innerRadius }

    /// The outline of a segment as a closed polygon in the pad's square: the outer arc first, then
    /// the inner arc back. The gap between segments has the same width at every radius.
    public func outline(for direction: DPadDirection, arcSteps: Int = 24) -> [CGPoint] {
        let steps = max(arcSteps, 2)
        let quarter = Double.pi / 4
        let outerInset = (gap / 2) / max(outerRadius, 1)
        let innerInset = (gap / 2) / max(innerRadius, 1)
        var points: [CGPoint] = []
        points.reserveCapacity(2 * (steps + 1))
        for step in 0...steps {
            let fraction = Double(step) / Double(steps)
            let start = direction.angle - quarter + outerInset
            let end = direction.angle + quarter - outerInset
            points.append(point(radius: outerRadius, angle: start + (end - start) * fraction))
        }
        for step in 0...steps {
            let fraction = Double(step) / Double(steps)
            let start = direction.angle + quarter - innerInset
            let end = direction.angle - quarter + innerInset
            points.append(point(radius: innerRadius, angle: start + (end - start) * fraction))
        }
        return points
    }

    /// The bounding box of a segment in the pad's square.
    public func frame(for direction: DPadDirection) -> CGRect {
        let points = outline(for: direction)
        guard let first = points.first else { return .zero }
        var minX = first.x
        var maxX = first.x
        var minY = first.y
        var maxY = first.y
        for point in points {
            minX = min(minX, point.x)
            maxX = max(maxX, point.x)
            minY = min(minY, point.y)
            maxY = max(maxY, point.y)
        }
        return CGRect(x: minX, y: minY, width: maxX - minX, height: maxY - minY)
    }

    /// The outline relative to `frame(for:)`, scaled to 0...1 on both axes, ready to draw in any
    /// rectangle of the frame's size.
    public func normalizedOutline(for direction: DPadDirection) -> [CGPoint] {
        let frame = frame(for: direction)
        let width = max(frame.width, 1)
        let height = max(frame.height, 1)
        return outline(for: direction).map { point in
            CGPoint(x: (point.x - frame.minX) / width, y: (point.y - frame.minY) / height)
        }
    }

    /// Where a segment's arrow goes: halfway through the segment on its axis, in the pad's square.
    public func labelCenter(for direction: DPadDirection) -> CGPoint {
        point(radius: (innerRadius + outerRadius) / 2, angle: direction.angle)
    }

    /// The arrow position as an offset from the center of `frame(for:)`.
    public func labelOffset(for direction: DPadDirection) -> CGSize {
        let frame = frame(for: direction)
        let center = labelCenter(for: direction)
        return CGSize(width: center.x - frame.midX, height: center.y - frame.midY)
    }

    private func point(radius: Double, angle: Double) -> CGPoint {
        CGPoint(x: CGFloat(outerRadius + radius * cos(angle)), y: CGFloat(outerRadius + radius * sin(angle)))
    }
}
