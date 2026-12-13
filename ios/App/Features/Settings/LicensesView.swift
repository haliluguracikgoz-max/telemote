import DesignSystem
import SettingsFeature
import SwiftUI

/// The open-source licenses screen: the third-party notices that ship with the app
/// (`THIRD_PARTY_NOTICES.md`, which CI keeps identical to the repository's file), with every word
/// unchanged. The notices are English legal text and are not translated, so they are laid out left
/// to right in every language; only the title and the error come from the string catalog.
struct LicensesView: View {
    /// What the screen shows.
    private enum Content {
        case loading
        case loaded(ThirdPartyNotices)
        case unavailable
    }

    /// The notices file in the app bundle.
    var fileURL: URL? = Bundle.main.url(forResource: "THIRD_PARTY_NOTICES", withExtension: "md")

    @State private var content = Content.loading

    var body: some View {
        Group {
            switch content {
            case .loading:
                LoadingStateView()
            case .loaded(let notices):
                NoticesDocument(notices: notices)
            case .unavailable:
                InlineToast(style: .error, message: L10n.Settings.Licenses.unavailable)
                    .padding(Tokens.Spacing.md)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    .accessibilityIdentifier("settings.licenses.error")
            }
        }
        .screenBackground()
        .navigationTitle(Text(L10n.Settings.Licenses.title))
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await load()
        }
    }

    private func load() async {
        guard case .loading = content else { return }
        let url = fileURL
        let notices = await Task.detached(priority: .userInitiated) {
            ThirdPartyNotices.load(from: url)
        }.value
        if let notices {
            content = .loaded(notices)
        } else {
            content = .unavailable
            HapticEngine.shared.play(.error)
        }
    }
}

/// The notices as a document: the title and introduction, then each component's heading, details
/// and license text.
private struct NoticesDocument: View {
    let notices: ThirdPartyNotices

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
                if let title = notices.title {
                    Text(verbatim: title)
                        .font(Tokens.Typography.title2.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                }
                blocks(notices.introduction)
                ForEach(Array(notices.sections.enumerated()), id: \.offset) { _, section in
                    Text(verbatim: section.title)
                        .font(Tokens.Typography.headline.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .padding(.top, Tokens.Spacing.md)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("settings.licenses.section")
                    blocks(section.blocks)
                }
            }
            .padding(Tokens.Spacing.md)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityIdentifier("settings.licenses.content")
    }

    private func blocks(_ blocks: [NoticeBlock]) -> some View {
        ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
            NoticeBlockView(block: block)
        }
    }
}

/// One block of the notices: a heading, a paragraph or list item (inline Markdown is rendered) or
/// a license text.
private struct NoticeBlockView: View {
    let block: NoticeBlock

    var body: some View {
        switch block {
        case .heading(let text):
            Text(verbatim: text)
                .font(Tokens.Typography.subheadline.font.weight(.semibold))
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
        case .paragraph(let text):
            Text(Self.styled(text))
                .font(Tokens.Typography.callout.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
        case .bullet(let text, let level):
            HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.xs) {
                Text(verbatim: level == 0 ? "•" : "◦")
                    .accessibilityHidden(true)
                Text(Self.styled(text))
            }
            .font(Tokens.Typography.callout.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .padding(.leading, Double(level) * Tokens.Spacing.md)
        case .preformatted(let text):
            LicenseTextView(text: text)
        }
    }

    /// Inline Markdown (code, emphasis, links) as styled text; the plain text if it doesn't parse.
    private static func styled(_ text: String) -> AttributedString {
        let options = AttributedString.MarkdownParsingOptions(
            interpretedSyntax: .inlineOnlyPreservingWhitespace,
            failurePolicy: .returnPartiallyParsedIfPossible
        )
        return (try? AttributedString(markdown: text, options: options)) ?? AttributedString(text)
    }
}

/// A license text in a monospaced font. Running text wraps to the screen width (lines the author
/// wrapped by hand are joined first); a layout such as an ASCII box keeps its spacing and scrolls
/// sideways. Each paragraph is its own text, so VoiceOver can move through it; the text can be
/// selected and copied.
private struct LicenseTextView: View {
    let text: String

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous)
        VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
            ForEach(Array(ThirdPartyNotices.paragraphs(in: text).enumerated()), id: \.offset) { _, paragraph in
                switch paragraph {
                case .prose(let prose):
                    Text(verbatim: prose)
                        .fixedSize(horizontal: false, vertical: true)
                case .verbatim(let layout):
                    ScrollView(.horizontal) {
                        Text(verbatim: layout)
                            .fixedSize()
                    }
                    .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
                }
            }
        }
        .font(Tokens.Typography.footnote.font.monospaced())
        .foregroundStyle(Tokens.Color.textPrimary.color)
        .textSelection(.enabled)
        .padding(Tokens.Spacing.md)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Tokens.Color.surface.color, in: shape)
    }
}
