import Foundation

extension SubscriptionOffer {
    /// `localizedPrice`, ready to go inside a sentence (a `{price}` placeholder) in every language.
    ///
    /// Arabic storefronts that price in US dollars format the price as "٣٫٩٩ US$": a weak "$" right after
    /// the Latin "US". Inside an Arabic sentence the bidi algorithm gives that "$" the sentence's
    /// right-to-left direction and draws it before "US" ("$US ٣٫٩٩"). A LEFT-TO-RIGHT MARK after the
    /// price keeps the sign with "US", and the number keeps its Arabic place.
    ///
    /// The mark is added only when the price's last letter is a left-to-right one with something after
    /// it. A price without letters ("$3.99") stays as it is, so the mark never becomes a sentence's first
    /// strong character, which would turn the whole line left-to-right.
    public var inlinePrice: String {
        let scalars = Array(localizedPrice.unicodeScalars)
        guard let last = scalars.lastIndex(where: { BidiStrength(of: $0) != nil }) else {
            return localizedPrice
        }
        guard BidiStrength(of: scalars[last]) == .leftToRight else { return localizedPrice }
        let trailing = scalars[scalars.index(after: last)...]
        guard trailing.contains(where: { !$0.properties.isWhitespace }) else { return localizedPrice }
        return localizedPrice + "\u{200E}"
    }
}

/// The direction a character sets in the Unicode bidi algorithm, as far as a price needs it: letters and
/// the directional marks. Digits, currency signs, punctuation and spaces set none.
enum BidiStrength: Equatable {
    case leftToRight
    case rightToLeft

    init?(of scalar: Unicode.Scalar) {
        switch scalar.value {
        case 0x200E:  // LEFT-TO-RIGHT MARK
            self = .leftToRight
        case 0x200F, 0x061C:  // RIGHT-TO-LEFT MARK, ARABIC LETTER MARK
            self = .rightToLeft
        default:
            guard scalar.properties.isAlphabetic else { return nil }
            self = Self.isRightToLeftScript(scalar.value) ? .rightToLeft : .leftToRight
        }
    }

    /// Hebrew, Arabic, Syriac, Thaana, NKo, Samaritan and Mandaic, with their presentation forms.
    private static func isRightToLeftScript(_ value: UInt32) -> Bool {
        switch value {
        case 0x0590...0x08FF, 0xFB1D...0xFDFF, 0xFE70...0xFEFF:
            return true
        default:
            return false
        }
    }
}
