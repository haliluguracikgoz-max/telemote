#if canImport(SwiftUI)
import SwiftUI

#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

extension ColorToken {
    /// A SwiftUI color that follows the current light or dark appearance.
    public var color: Color {
        let light = lightRGBA
        let dark = darkRGBA
        #if canImport(UIKit) && !os(watchOS)
        return Color(
            uiColor: UIColor { traits in
                let value = traits.userInterfaceStyle == .dark ? dark : light
                return UIColor(red: value.red, green: value.green, blue: value.blue, alpha: value.alpha)
            })
        #elseif canImport(AppKit)
        return Color(
            nsColor: NSColor(name: nil) { appearance in
                let isDark = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
                let value = isDark ? dark : light
                return NSColor(srgbRed: value.red, green: value.green, blue: value.blue, alpha: value.alpha)
            })
        #else
        // watchOS always uses the dark appearance.
        _ = light
        return Color(.sRGB, red: dark.red, green: dark.green, blue: dark.blue, opacity: dark.alpha)
        #endif
    }
}
#endif
