import Foundation

/// Red, green, blue and alpha in `0...1`, decoded from a `0xRRGGBBAA` token value.
public struct RGBA: Sendable, Hashable {
    public let red: Double
    public let green: Double
    public let blue: Double
    public let alpha: Double

    public init(_ value: UInt32) {
        red = Double((value >> 24) & 0xFF) / 255
        green = Double((value >> 16) & 0xFF) / 255
        blue = Double((value >> 8) & 0xFF) / 255
        alpha = Double(value & 0xFF) / 255
    }

    /// WCAG 2.1 relative luminance of the (opaque) color.
    public var relativeLuminance: Double {
        func linear(_ channel: Double) -> Double {
            channel <= 0.040_45 ? channel / 12.92 : pow((channel + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    }

    /// WCAG 2.1 contrast ratio between two opaque colors, from 1 (none) to 21 (black on white).
    public static func contrastRatio(_ first: RGBA, _ second: RGBA) -> Double {
        let lighter = max(first.relativeLuminance, second.relativeLuminance)
        let darker = min(first.relativeLuminance, second.relativeLuminance)
        return (lighter + 0.05) / (darker + 0.05)
    }
}

extension ColorToken {
    /// The light-appearance value as components.
    public var lightRGBA: RGBA { RGBA(light) }

    /// The dark-appearance value as components.
    public var darkRGBA: RGBA { RGBA(dark) }
}
