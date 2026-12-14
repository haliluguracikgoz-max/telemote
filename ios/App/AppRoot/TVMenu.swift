import DesignSystem
import RemoteCore
import SwiftUI

/// The remote's title: the active TV's name, which opens a menu with the saved TVs to switch to
/// and Add a TV. TV names are the user's or the TV's own, shown as they are.
struct TVMenu: View {
    let current: TVDevice
    let savedTVs: [TVDevice]
    let select: @MainActor (TVDevice) -> Void
    let addTV: @MainActor () -> Void

    var body: some View {
        Menu {
            Section {
                ForEach(savedTVs, id: \.id) { tv in
                    Button {
                        HapticEngine.shared.play(.selection)
                        select(tv)
                    } label: {
                        if tv.id == current.id {
                            Label {
                                Text(verbatim: tv.displayName)
                            } icon: {
                                Image(systemName: "checkmark")
                                    .accessibilityHidden(true)
                            }
                        } else {
                            Text(verbatim: tv.displayName)
                        }
                    }
                }
            } header: {
                Text(L10n.App.TvMenu.title)
            }
            // Add a TV: a titled button with a system image, in a section of its own. On iOS 27.2 a
            // row built from a Label at the menu's root was drawn but had no accessibility label or
            // content, whatever its title's type (runs 49154760755, 49165052078 and 49179218389), so
            // VoiceOver could not read it (#14). A section of its own, `Button(_:systemImage:)`, both,
            // and a title-only button each made it readable (runs 49185907058, 49185910446,
            // 49185913827 and 49185917067); this one keeps the icon and the separator above it. UI
            // tests find the row by its title.
            Section {
                Button(String(localized: L10n.App.TvMenu.add), systemImage: "plus") {
                    HapticEngine.shared.play(.keyPress)
                    addTV()
                }
            }
        } label: {
            HStack(spacing: Tokens.Spacing.xs) {
                Text(verbatim: current.displayName)
                    .font(Tokens.Typography.headline.font)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(Tokens.Typography.caption.font.weight(.semibold))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(Tokens.Color.textPrimary.color)
        }
        .accessibilityHint(Text(L10n.App.TvMenu.hint))
        .accessibilityIdentifier("remote.tvMenu")
    }
}
