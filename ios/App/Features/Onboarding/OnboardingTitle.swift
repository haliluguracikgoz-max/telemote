import DesignSystem
import SwiftUI

/// A screen title that never breaks a word in two. At accessibility text sizes one long word can be
/// wider than the screen ("Televizyonunuz" at AX3): the title then takes the largest text size, up
/// to the user's, at which its longest word still fits on one line. A title whose words fit keeps the
/// user's size, and no title goes below the default size.
struct OnboardingTitle: View {
    private let text: LocalizedStringResource
    private let typography: TypographyToken
    private let identifier: String

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    /// `identifier` is the title's accessibility identifier, for the UI and snapshot tests.
    init(_ text: LocalizedStringResource, typography: TypographyToken = Tokens.Typography.title, identifier: String) {
        self.text = text
        self.typography = typography
        self.identifier = identifier
    }

    var body: some View {
        let words = Self.wordsPerLine(String(localized: text))
        ViewThatFits(in: .horizontal) {
            ForEach(sizes, id: \.self) { size in
                LongestWordLayout {
                    Text(text)
                        .font(typography.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier(identifier)
                    // The same words, already localized, one per line: hidden, they only measure.
                    Text(verbatim: words)
                        .font(typography.font)
                        .hidden()
                        .accessibilityHidden(true)
                }
                .dynamicTypeSize(size)
            }
        }
    }

    /// The user's text size first, then each smaller one down to the default. `ViewThatFits` shows
    /// the first at which the longest word fits, or else the last.
    private var sizes: [DynamicTypeSize] {
        let smallest = min(dynamicTypeSize, .large)
        return DynamicTypeSize.allCases.filter { $0 >= smallest && $0 <= dynamicTypeSize }.reversed()
    }

    /// The words of `text`, one per line, split where a line may break. A no-break space, as before
    /// a French "?", keeps its neighbors together, so they are measured together.
    private static func wordsPerLine(_ text: String) -> String {
        text.split { $0.isWhitespace && $0 != "\u{00A0}" && $0 != "\u{202F}" }.joined(separator: "\n")
    }
}

/// Lays out its first subview, the title, as usual. Asked for its ideal width, it answers with the
/// ideal width of its second subview, the title's words one per line: so `ViewThatFits` compares the
/// longest word, not the whole title on one line, with the width it has.
private struct LongestWordLayout: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let title = subviews.first else { return .zero }
        if let width = proposal.width, width.isFinite {
            return title.sizeThatFits(proposal)
        }
        let longestWord = subviews.last?.sizeThatFits(.unspecified).width ?? 0
        let height = title.sizeThatFits(ProposedViewSize(width: longestWord, height: proposal.height)).height
        return CGSize(width: longestWord, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for subview in subviews {
            subview.place(at: bounds.origin, proposal: ProposedViewSize(bounds.size))
        }
    }
}
