#if canImport(SwiftUI)
import SwiftUI

extension TypographyToken {
    /// The Dynamic Type font for this token; it scales with the user's text size setting.
    public var font: Font {
        .system(style.fontTextStyle, weight: weight.fontWeight)
    }
}

extension TypographyToken.TextStyle {
    var fontTextStyle: Font.TextStyle {
        switch self {
        case .largeTitle: .largeTitle
        case .title: .title
        case .title2: .title2
        case .title3: .title3
        case .headline: .headline
        case .body: .body
        case .callout: .callout
        case .subheadline: .subheadline
        case .footnote: .footnote
        case .caption: .caption
        case .caption2: .caption2
        }
    }
}

extension TypographyToken.Weight {
    var fontWeight: Font.Weight {
        switch self {
        case .regular: .regular
        case .medium: .medium
        case .semibold: .semibold
        case .bold: .bold
        case .heavy: .heavy
        }
    }
}
#endif
