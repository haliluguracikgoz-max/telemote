import Foundation
import Testing

@testable import Entitlements

/// `SubscriptionOffer.inlinePrice`: a left-to-right mark keeps a trailing "$" with "US" inside Arabic
/// sentences; every other price stays as the App Store formatted it.
struct InlinePriceTests {
    static let leftToRightMark = "\u{200E}"
    /// "٣٫٩٩" in Arabic-Indic digits, as the Arabic locales format 3.99.
    static let arabicDigits = "\u{0663}\u{066B}\u{0669}\u{0669}"

    /// A currency sign after a Latin letter: Arabic formats of US, Canadian and Australian dollars (with
    /// and without CLDR's leading right-to-left mark), and an English one.
    static let signAfterALatinLetter = [
        "\(arabicDigits) US$",
        "\u{200F}\(arabicDigits)\u{00A0}US$",
        "\(arabicDigits) CA$",
        "\(arabicDigits) A$",
        "US$3.99",
    ]

    /// Prices without a sign after a Latin letter: no letters, a letter last, or an Arabic currency name
    /// (Saudi riyal, with its trailing right-to-left mark).
    static let otherPrices = [
        "$3.99",
        "3,99 $US",
        "3,99 €",
        "\(arabicDigits) €",
        "₺129,99",
        "3.99 USD",
        "\u{200F}\(arabicDigits)\u{00A0}\u{0631}.\u{0633}.\u{200F}",
        "",
    ]

    private func offer(_ price: String) -> SubscriptionOffer {
        SubscriptionOffer(id: "$rc_annual", productID: "app.telemote.premium.annual", localizedPrice: price, price: 3)
    }

    @Test(arguments: InlinePriceTests.signAfterALatinLetter)
    func marksASignAfterALatinLetter(price: String) {
        #expect(offer(price).inlinePrice == price + Self.leftToRightMark)
    }

    @Test(arguments: InlinePriceTests.otherPrices)
    func leavesOtherPricesAsTheyAre(price: String) {
        #expect(offer(price).inlinePrice == price)
    }

    @Test func addsTheMarkOnlyOnce() {
        let marked = offer("\(Self.arabicDigits) US$").inlinePrice
        #expect(offer(marked).inlinePrice == marked)
    }

    @Test func directionOfLettersAndMarks() {
        #expect(BidiStrength(of: "U") == .leftToRight)
        #expect(BidiStrength(of: "\u{0633}") == .rightToLeft)
        #expect(BidiStrength(of: "\u{200F}") == .rightToLeft)
        #expect(BidiStrength(of: "\u{200E}") == .leftToRight)
        #expect(BidiStrength(of: "$") == nil)
        #expect(BidiStrength(of: "\u{0663}") == nil, "Arabic-Indic digits set no direction")
        #expect(BidiStrength(of: " ") == nil)
    }
}
